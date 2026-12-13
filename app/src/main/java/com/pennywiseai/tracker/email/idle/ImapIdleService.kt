package com.pennywiseai.tracker.email.idle

import android.app.Notification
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
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.email.client.ImapClient
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.sync.EmailSyncManager
import com.pennywiseai.tracker.notification.AppNotificationChannels
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service maintaining a persistent RFC 2177 IMAP IDLE connection
 * when [ConnectionMode.IMAP_APP_PASSWORD] and [EmailSyncStrategy.IMAP_IDLE] are active.
 */
@AndroidEntryPoint
class ImapIdleService : Service() {

    @Inject lateinit var emailPreferencesStore: EmailPreferencesStore
    @Inject lateinit var imapClient: ImapClient
    @Inject lateinit var emailSyncManager: EmailSyncManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var activeSession: ImapClient.ImapSession? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        registerNetworkWatcher()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            serviceScope.launch {
                if (emailPreferencesStore.getSyncStrategy() == EmailSyncStrategy.IMAP_IDLE) {
                    emailPreferencesStore.setSyncStrategy(EmailSyncStrategy.DIRECT_POLLING)
                }
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val notification = buildNotification(getString(R.string.email_idle_notification_connecting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (idleJob?.isActive != true) {
            idleJob = serviceScope.launch { runIdleLoop() }
        }
        return START_STICKY
    }

    private suspend fun runIdleLoop() {
        var backoffMs = INITIAL_BACKOFF_MS
        while (serviceScope.isActive) {
            val trackingEnabled = emailPreferencesStore.isEmailTrackingEnabled()
            val config = emailPreferencesStore.getImapConfig()
            val strategy = emailPreferencesStore.getSyncStrategy()
            if (!trackingEnabled || !config.hasPassword || config.email.isBlank() || strategy != EmailSyncStrategy.IMAP_IDLE) {
                stopSelf()
                return
            }

            val password = emailPreferencesStore.readImapPassword()
            if (config.email.isBlank() || password.isNullOrBlank()) {
                stopSelf()
                return
            }

            try {
                // Initial sync before entering IDLE so nothing arriving during offline gaps is missed.
                emailSyncManager.syncNow("imap_idle_connect")
                updateNotification(getString(R.string.email_idle_notification_active, config.email))

                imapClient.openSession(config.host, config.port, config.email, password).use { session ->
                    activeSession = session
                    session.examineInbox()
                    backoffMs = INITIAL_BACKOFF_MS

                    while (serviceScope.isActive &&
                        emailPreferencesStore.isEmailTrackingEnabled() &&
                        emailPreferencesStore.getImapConfig().hasPassword &&
                        emailPreferencesStore.getSyncStrategy() == EmailSyncStrategy.IMAP_IDLE
                    ) {
                        val arrived = session.awaitIdleEvent(shouldStop = { !serviceScope.isActive })
                        if (arrived) {
                            emailSyncManager.syncNow("imap_idle_push")
                        } else {
                            session.noop()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "IMAP IDLE session interrupted, retrying in ${backoffMs}ms: ${e.message}")
                updateNotification(getString(R.string.email_idle_notification_reconnecting))
            } finally {
                activeSession = null
            }

            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun registerNetworkWatcher() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Close any stale socket cleanly when a new network becomes available so the loop reconnects promptly.
                runCatching { activeSession?.close() }
            }
        }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_EMAIL_SYNC
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ImapIdleService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, AppNotificationChannels.CHANNEL_EMAIL_SYNC)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.email_idle_notification_title))
            .setContentText(contentText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.email_idle_action_stop), stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        _isRunning.value = false
        networkCallback?.let { cb ->
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        runCatching { activeSession?.close() }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "ImapIdleService"
        private const val NOTIFICATION_ID = 4102
        private const val INITIAL_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 300_000L

        const val ACTION_STOP = "com.pennywiseai.tracker.ACTION_STOP_IMAP_IDLE"
        const val ACTION_OPEN_EMAIL_SYNC = "com.pennywiseai.tracker.ACTION_OPEN_EMAIL_SYNC"

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, ImapIdleService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ImapIdleService::class.java))
        }
    }
}
