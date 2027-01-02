package com.pennywiseai.tracker.aiaccess

import android.app.AlarmManager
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
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject

/**
 * A user-started AI session (ADR 0002): keeps the phone's line to the relay open and answers
 * tool calls from Room. It runs for a set time, or until the user stops it; only that kind comes
 * back when the system kills the app, and neither survives a phone restart.
 */
@AndroidEntryPoint
class AiSessionService : Service() {

    @Inject lateinit var relay: AiRelayClient
    @Inject lateinit var tools: AiTools
    @Inject lateinit var state: AiSessionState
    @Inject lateinit var writeAccess: AiWriteAccess

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy { getSharedPreferences("ai_session", MODE_PRIVATE) }
    private var lineJob: Job? = null
    private var timerJob: Job? = null
    /** Null: until the user stops it. */
    private var endsAt: Long? = null
    /** Asks for a check of the line now, ahead of the next ping. */
    private val checkLine = Channel<Unit>(Channel.CONFLATED)
    private var lastNetwork: Network? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Wi-Fi ↔ mobile data: drop the old line at once instead of waiting for it to time out.
            if (lastNetwork != null && lastNetwork != network) reconnectNow()
            lastNetwork = network
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // The notification says whether AI apps may change data; keep it true when the switch flips.
        scope.launch { writeAccess.allowed.drop(1).collect { state.session.value?.let { publish(it.lineUp) } } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_CHECK -> if (lineJob != null) {
                checkAfterSleep()
                // Swiped away: show it again, as it's how the user sees and stops the session.
                publish(lineUp = state.session.value?.lineUp == true)
                return stickiness()
            } else {
                // The app was killed since. Only an endless session the user hasn't stopped comes back.
                if (!prefs.getBoolean(KEY_UNTIL_STOPPED, false)) { stopSelf(); return START_NOT_STICKY }
                endsAt = null
            }
            // A tap that lands after the session ended starts a new one of that length, never an endless one.
            ACTION_EXTEND -> if (lineJob == null || endsAt != null) endsAt = maxOf(endsAt ?: 0, System.currentTimeMillis()) + EXTEND_MS
            // No intent: the system brought back a session that has no end.
            else -> endsAt = intent?.getIntExtra(EXTRA_MINUTES, 30)?.takeIf { it != UNTIL_STOPPED }?.let { System.currentTimeMillis() + it * 60_000L }
        }
        prefs.edit { putBoolean(KEY_UNTIL_STOPPED, endsAt == null) }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            )
        } catch (e: IllegalStateException) {
            // Android may refuse a session it brought back itself while the app is in the background.
            if (intent != null && intent.action != ACTION_CHECK) throw e
            stopSelf()
            return START_NOT_STICKY
        }
        publish(lineUp = state.session.value?.lineUp == true)
        restartTimer()
        if (lineJob == null) {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
            lineJob = scope.launch { lineLoop() }
            scheduleCheck()
        }
        return stickiness()
    }

    private fun stickiness() = if (endsAt == null) START_STICKY else START_NOT_STICKY

    override fun onDestroy() {
        // Runs when the session is stopped, not when the system kills the app.
        prefs.edit { remove(KEY_UNTIL_STOPPED) }
        getSystemService(AlarmManager::class.java).cancel(serviceIntent(ACTION_CHECK, 3))
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        scope.cancel()
        state.set(null)
        super.onDestroy()
    }

    private fun restartTimer() {
        timerJob?.cancel()
        val end = endsAt ?: return
        timerJob = scope.launch {
            delay((end - System.currentTimeMillis()).coerceAtLeast(0))
            stopSelf()
        }
    }

    private suspend fun lineLoop() {
        var backoff = 1_000L
        while (scope.isActive) {
            try {
                relay.openLine {
                    publish(lineUp = true)
                    backoff = 1_000L
                    val pong = Channel<Unit>(Channel.CONFLATED)
                    val watcher = launch {
                        awaitDeadLine(checkLine, pong) { send(Frame.Text("ping")) }
                        Log.w(TAG, "AI line went quiet")
                        publish(lineUp = false)
                        reconnectNow()
                    }
                    for (frame in incoming) {
                        val text = (frame as? Frame.Text)?.readText() ?: continue
                        if (text == "pong") { pong.trySend(Unit); continue }
                        val call = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                        if (call["type"]?.jsonPrimitive?.contentOrNull != "call") continue
                        launch {
                            val result = tools.call(
                                call["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                call["arguments"] as? JsonObject ?: JsonObject(emptyMap()),
                            )
                            send(Frame.Text(buildJsonObject {
                                put("type", "result")
                                put("id", call["id"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                put("result", result)
                            }.toString()))
                        }
                    }
                    watcher.cancel()
                }
            } catch (e: Exception) {
                // Our own job cancelled (reconnect or stop): leave without publishing a dropped line.
                // A CancellationException from the socket itself is just a drop.
                if (e is kotlinx.coroutines.CancellationException) currentCoroutineContext().ensureActive()
                Log.w(TAG, "AI line dropped: ${e.javaClass.simpleName}")
            }
            publish(lineUp = false)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    /**
     * With the screen off the phone sleeps and no ping goes out, so the network can forget the
     * line without either end noticing. Waking now and then keeps it open, or replaces it.
     */
    private fun scheduleCheck() = getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
        AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CHECK_MS, serviceIntent(ACTION_CHECK, 3)
    )

    private fun checkAfterSleep() {
        scheduleCheck()
        // Long enough for a ping to go unanswered and a new line to open.
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pennywise:ai-session").acquire(CHECK_WAKE_MS)
        checkLine.trySend(Unit)
    }

    @Synchronized
    private fun reconnectNow() {
        lineJob?.cancel()
        lineJob = scope.launch { lineLoop() }
    }

    private fun publish(lineUp: Boolean) {
        state.set(AiSessionState.Session(endsAt, lineUp))
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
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
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_session)
            .setContentTitle(getString(R.string.ai_session_notification_title))
            .setContentText(getString(
                when {
                    state.session.value?.lineUp != true -> R.string.ai_session_notification_connecting
                    writeAccess.allowed.value -> R.string.ai_session_notification_connected_changes
                    else -> R.string.ai_session_notification_connected
                }
            ))
            .apply {
                val end = endsAt
                if (end == null) {
                    setShowWhen(false)
                } else {
                    setWhen(end).setUsesChronometer(true).setChronometerCountDown(true)
                    addAction(0, getString(R.string.ai_access_extend), serviceIntent(ACTION_EXTEND, 1))
                }
            }
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .setDeleteIntent(serviceIntent(ACTION_CHECK, 3))
            .addAction(0, getString(R.string.ai_access_stop), serviceIntent(ACTION_STOP, 2))
            .build()
    }

    private fun serviceIntent(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, AiSessionService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
    )

    companion object {
        private const val TAG = "AiSession"
        private const val CHANNEL_ID = "ai_session"
        private const val NOTIFICATION_ID = 4310
        private const val ACTION_STOP = "com.pennywiseai.tracker.aiaccess.STOP"
        private const val ACTION_EXTEND = "com.pennywiseai.tracker.aiaccess.EXTEND"
        private const val ACTION_CHECK = "com.pennywiseai.tracker.aiaccess.CHECK"
        private const val KEY_UNTIL_STOPPED = "until_stopped"
        private const val EXTRA_MINUTES = "minutes"
        private const val EXTEND_MS = 15 * 60_000L
        private const val PING_MS = 25_000L
        private const val PONG_MS = 10_000L
        private const val CHECK_MS = 10 * 60_000L
        private const val CHECK_WAKE_MS = 20_000L

        /** Instead of minutes: the session runs until the user stops it. */
        const val UNTIL_STOPPED = -1

        /** Pings every [PING_MS], or at once when asked through [check]. Returns when one goes unanswered. */
        internal suspend fun awaitDeadLine(check: ReceiveChannel<Unit>, pong: ReceiveChannel<Unit>, ping: suspend () -> Unit) {
            do {
                withTimeoutOrNull(PING_MS) { check.receive() }
                pong.tryReceive() // a late answer to the last ping says nothing about this one
                ping()
            } while (withTimeoutOrNull(PONG_MS) { pong.receive() } != null)
        }

        fun start(context: Context, minutes: Int) = ContextCompat.startForegroundService(
            context, Intent(context, AiSessionService::class.java).putExtra(EXTRA_MINUTES, minutes)
        )

        fun extend(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, AiSessionService::class.java).setAction(ACTION_EXTEND)
        )

        fun stop(context: Context) = context.stopService(Intent(context, AiSessionService::class.java))
    }
}
