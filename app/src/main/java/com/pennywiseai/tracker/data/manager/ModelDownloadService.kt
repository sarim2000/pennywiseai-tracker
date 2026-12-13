package com.pennywiseai.tracker.data.manager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.notification.AppNotificationChannels
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service keeping on-device AI model downloads alive in the background
 * with an ongoing progress notification, Cancel action, and tap-to-open AI Features.
 */
@AndroidEntryPoint
class ModelDownloadService : Service() {

    @Inject
    lateinit var modelDownloader: ModelDownloader

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
            if (modelId != null) {
                modelDownloader.cancel(modelId)
            } else {
                modelDownloader.activeModelIds.value.forEach { modelDownloader.cancel(it) }
            }
            if (modelDownloader.activeModelIds.value.isEmpty() && !modelDownloader.isRunning) {
                stopServiceAndRemoveNotification()
                return START_NOT_STICKY
            }
        }

        val initial = buildCurrentActiveList(
            activeIds = modelDownloader.activeModelIds.value,
            downloads = modelDownloader.downloads.value
        )
        val notification = buildNotification(initial.firstOrNull(), initial.size)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )

        if (initial.isEmpty() && !modelDownloader.isRunning) {
            stopServiceAndRemoveNotification()
            return START_NOT_STICKY
        }

        if (watchJob == null) {
            watchJob = scope.launch {
                combine(
                    modelDownloader.activeModelIds,
                    modelDownloader.downloads
                ) { activeIds, downloads ->
                    buildCurrentActiveList(activeIds, downloads)
                }.collect { active ->
                    if (active.isEmpty()) {
                        stopServiceAndRemoveNotification()
                    } else {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm?.notify(NOTIFICATION_ID, buildNotification(active.first(), active.size))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        watchJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopServiceAndRemoveNotification() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun buildCurrentActiveList(
        activeIds: Set<String>,
        downloads: Map<String, ModelDownloader.Progress>
    ): List<ModelDownloader.Progress> {
        return activeIds.mapNotNull { id ->
            val prog = downloads[id]
            if (prog != null && prog.failure != null) return@mapNotNull null
            prog ?: ModelDownloader.Progress(
                modelId = id,
                totalBytes = Constants.ModelDownload.findById(id).sizeBytes
            )
        }
    }

    private fun buildNotification(
        primary: ModelDownloader.Progress?,
        activeCount: Int
    ): android.app.Notification {
        ensureChannel()
        val spec = primary?.let { Constants.ModelDownload.findById(it.modelId) }
            ?: Constants.ModelDownload.DEFAULT_MODEL
        val totalBytes = (primary?.totalBytes ?: spec.sizeBytes).coerceAtLeast(1L)
        val downloadedBytes = (primary?.downloadedBytes ?: 0L).coerceIn(0L, totalBytes)
        val downloadedMb = downloadedBytes / BYTES_PER_MB
        val totalMb = (totalBytes / BYTES_PER_MB).coerceAtLeast(spec.sizeMb)
        val percent = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)

        val title = if (activeCount > 1) {
            getString(R.string.chat_download_notification_multi_title, spec.displayName, activeCount - 1)
        } else {
            getString(R.string.chat_download_notification_named_title, spec.displayName)
        }
        val text = getString(R.string.chat_download_notification_progress, downloadedMb, totalMb, percent)

        val openAiFeaturesIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_AI_FEATURES
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_AI_FEATURES,
            openAiFeaturesIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, ModelDownloadService::class.java).apply {
            action = ACTION_CANCEL
            putExtra(EXTRA_MODEL_ID, spec.id)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            REQUEST_CANCEL_DOWNLOAD,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, AppNotificationChannels.CHANNEL_MODEL_DOWNLOAD)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent, totalBytes <= 0L)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openPendingIntent)
            .addAction(0, getString(R.string.chat_cancel), cancelPendingIntent)
            .build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(AppNotificationChannels.CHANNEL_MODEL_DOWNLOAD) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    AppNotificationChannels.CHANNEL_MODEL_DOWNLOAD,
                    getString(R.string.chat_download_notification_title),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.chat_download_notification_description)
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 4320
        private const val REQUEST_OPEN_AI_FEATURES = 4321
        private const val REQUEST_CANCEL_DOWNLOAD = 4322
        private const val BYTES_PER_MB = 1024L * 1024L
        private const val ACTION_CANCEL = "com.pennywiseai.tracker.action.CANCEL_MODEL_DOWNLOAD"
        private const val EXTRA_MODEL_ID = "model_id"

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ModelDownloadService::class.java)
                )
            }
        }
    }
}
