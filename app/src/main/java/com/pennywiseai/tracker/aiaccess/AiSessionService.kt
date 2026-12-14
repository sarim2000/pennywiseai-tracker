package com.pennywiseai.tracker.aiaccess

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import dagger.hilt.android.AndroidEntryPoint
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * A user-started, timed AI session: keeps the phone's line to the relay open, answers live read
 * calls, and either stages reviewed proposals for user approval ([AiWriteMode.REVIEW_PROPOSALS]) or
 * executes writes directly ([AiWriteMode.DIRECT_AUTO_APPLY]). Never restarts on its own.
 */
@AndroidEntryPoint
class AiSessionService : Service() {

    @Inject lateinit var relay: AiRelayClient
    @Inject lateinit var tools: AiTools
    @Inject lateinit var state: AiSessionState
    @Inject lateinit var writeAccess: AiWriteAccess
    @Inject lateinit var proposalStore: AiProposalStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lineJob: Job? = null
    private var timerJob: Job? = null
    private var endsAt = 0L
    private var lastNetwork: Network? = null
    @Volatile private var activeReviewedSessionId: String? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (lastNetwork != null && lastNetwork != network) reconnectNow()
            lastNetwork = network
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_RECONNECT -> {
                if (lineJob == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                reconnectNow()
                publish(lineUp = state.session.value?.lineUp == true)
                return START_NOT_STICKY
            }
            ACTION_EXTEND -> endsAt = maxOf(endsAt, System.currentTimeMillis()) + EXTEND_MS
            else -> endsAt = System.currentTimeMillis() + (intent?.getIntExtra(EXTRA_MINUTES, 30) ?: 30) * 60_000L
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        )
        publish(lineUp = state.session.value?.lineUp == true)
        restartTimer()
        if (lineJob == null) {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
            lineJob = scope.launch { lineLoop() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        runBlocking { proposalStore.endSession() }
        cancelProposalNotification()
        scope.cancel()
        state.set(null)
        super.onDestroy()
    }

    private fun restartTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            delay((endsAt - System.currentTimeMillis()).coerceAtLeast(0))
            stopSelf()
        }
    }

    private suspend fun lineLoop() {
        var backoff = 1_000L
        while (scope.isActive) {
            val reviewedVer = if (writeAccess.mode.value == AiWriteMode.REVIEW_PROPOSALS) {
                AiRelayClient.REVIEWED_PROTOCOL_VERSION
            } else {
                null
            }
            try {
                relay.openLine(reviewedVersion = reviewedVer) {
                    publish(lineUp = true)
                    backoff = 1_000L
                    val pinger = launch { while (isActive) { delay(PING_MS); send(Frame.Text("ping")) } }
                    for (frame in incoming) {
                        val text = (frame as? Frame.Text)?.readText() ?: continue
                        if (text == "pong") continue
                        val msg = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                        when (msg["type"]?.jsonPrimitive?.contentOrNull) {
                            "reviewed_ready" -> {
                                val ver = msg["version"]?.jsonPrimitive?.intOrNull
                                val sid = msg["sessionId"]?.jsonPrimitive?.contentOrNull
                                if (reviewedVer != null && ver == reviewedVer && !sid.isNullOrBlank()) {
                                    activeReviewedSessionId = sid
                                    proposalStore.startSession(sid)
                                }
                            }
                            "reviewed_propose" -> {
                                val ver = msg["version"]?.jsonPrimitive?.intOrNull
                                val sid = msg["sessionId"]?.jsonPrimitive?.contentOrNull
                                val id = msg["id"]?.jsonPrimitive?.contentOrNull
                                val grantId = msg["grantId"]?.jsonPrimitive?.contentOrNull
                                val key = msg["idempotencyKey"]?.jsonPrimitive?.contentOrNull
                                val toolName = msg["name"]?.jsonPrimitive?.contentOrNull
                                val arguments = msg["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                                if (reviewedVer != null && ver == reviewedVer && !sid.isNullOrBlank() && sid == activeReviewedSessionId &&
                                    !id.isNullOrBlank() && !grantId.isNullOrBlank() && !key.isNullOrBlank() && !toolName.isNullOrBlank()
                                ) {
                                    launch {
                                        val (opId, status) = proposalStore.stageProposal(grantId, key, toolName, arguments)
                                        send(Frame.Text(buildJsonObject {
                                            put("type", "reviewed_staged")
                                            put("version", ver)
                                            put("sessionId", sid)
                                            put("id", id)
                                            put("operationId", opId)
                                            put("status", status)
                                        }.toString()))
                                        if (status == AiProposalStore.STATUS_PENDING) {
                                            notifyPendingProposal(proposalStore.pendingCount())
                                        }
                                    }
                                }
                            }
                            "reviewed_status" -> {
                                val ver = msg["version"]?.jsonPrimitive?.intOrNull
                                val sid = msg["sessionId"]?.jsonPrimitive?.contentOrNull
                                val id = msg["id"]?.jsonPrimitive?.contentOrNull
                                val opId = msg["operationId"]?.jsonPrimitive?.contentOrNull
                                if (reviewedVer != null && ver == reviewedVer && !sid.isNullOrBlank() && sid == activeReviewedSessionId &&
                                    !id.isNullOrBlank() && !opId.isNullOrBlank()
                                ) {
                                    val status = proposalStore.statusOf(opId) ?: AiProposalStore.STATUS_CANCELLED
                                    launch {
                                        send(Frame.Text(buildJsonObject {
                                            put("type", "reviewed_status_result")
                                            put("version", ver)
                                            put("sessionId", sid)
                                            put("id", id)
                                            put("operationId", opId)
                                            put("status", status)
                                        }.toString()))
                                    }
                                }
                            }
                            "reviewed_ack" -> Unit
                            "call" -> launch {
                                val result = tools.call(
                                    msg["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                    msg["arguments"] as? JsonObject ?: JsonObject(emptyMap()),
                                )
                                send(Frame.Text(buildJsonObject {
                                    put("type", "result")
                                    put("id", msg["id"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                    put("result", result)
                                }.toString()))
                            }
                        }
                    }
                    pinger.cancel()
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) currentCoroutineContext().ensureActive()
                Log.w(TAG, "AI line dropped: ${e.javaClass.simpleName}")
            } finally {
                activeReviewedSessionId = null
                proposalStore.endSession()
                cancelProposalNotification()
            }
            publish(lineUp = false)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    private fun reconnectNow() {
        lineJob?.cancel()
        lineJob = scope.launch { lineLoop() }
    }

    private fun publish(lineUp: Boolean) {
        state.set(AiSessionState.Session(endsAt, lineUp))
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notifyPendingProposal(count: Int) {
        if (count <= 0) {
            cancelProposalNotification()
            return
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                PROPOSAL_CHANNEL_ID,
                getString(R.string.ai_proposal_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.ai_proposal_channel_description)
            }
        )
        val openAiAccess = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_AI_ACCESS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, PROPOSAL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_session)
            .setContentTitle(getString(R.string.ai_proposal_notification_title))
            .setContentText(resources.getQuantityString(R.plurals.ai_proposal_notification_body, count, count))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAiAccess)
            .build()
        nm.notify(PROPOSAL_NOTIFICATION_ID, n)
    }

    private fun cancelProposalNotification() {
        runCatching { getSystemService(NotificationManager::class.java).cancel(PROPOSAL_NOTIFICATION_ID) }
    }

    private fun notification() = run {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.ai_session_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.ai_session_channel_description)
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_AI_ACCESS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val connectedSub = when (writeAccess.mode.value) {
            AiWriteMode.READ_ONLY -> R.string.ai_session_notification_connected
            AiWriteMode.REVIEW_PROPOSALS -> R.string.ai_session_notification_connected_review
            AiWriteMode.DIRECT_AUTO_APPLY -> R.string.ai_session_notification_connected_direct
        }
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_session)
            .setContentTitle(getString(R.string.ai_session_notification_title))
            .setContentText(getString(if (state.session.value?.lineUp == true) connectedSub else R.string.ai_session_notification_connecting))
            .setWhen(endsAt)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.ai_access_extend), serviceIntent(ACTION_EXTEND, 1))
            .addAction(0, getString(R.string.ai_access_stop), serviceIntent(ACTION_STOP, 2))
            .build()
    }

    private fun serviceIntent(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, AiSessionService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        private const val TAG = "AiSession"
        private const val CHANNEL_ID = "ai_session"
        private const val PROPOSAL_CHANNEL_ID = "ai_proposals"
        private const val NOTIFICATION_ID = 4310
        private const val PROPOSAL_NOTIFICATION_ID = 4311
        private const val ACTION_STOP = "com.pennywiseai.tracker.aiaccess.STOP"
        private const val ACTION_EXTEND = "com.pennywiseai.tracker.aiaccess.EXTEND"
        private const val ACTION_RECONNECT = "com.pennywiseai.tracker.aiaccess.RECONNECT"
        private const val EXTRA_MINUTES = "minutes"
        private const val EXTEND_MS = 15 * 60_000L
        private const val PING_MS = 25_000L

        fun start(context: Context, minutes: Int) = ContextCompat.startForegroundService(
            context, Intent(context, AiSessionService::class.java).putExtra(EXTRA_MINUTES, minutes)
        )

        fun extend(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, AiSessionService::class.java).setAction(ACTION_EXTEND)
        )

        fun reconnect(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, AiSessionService::class.java).setAction(ACTION_RECONNECT)
        )

        fun stop(context: Context) = context.stopService(Intent(context, AiSessionService::class.java))
    }
}
