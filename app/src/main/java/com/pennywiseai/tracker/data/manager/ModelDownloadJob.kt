package com.pennywiseai.tracker.data.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps [ModelDownloader] going while the app is in the background (Android 14+): a
 * user-initiated transfer job, with a progress notification, that needs no foreground
 * service type. The downloader does the work; Android starts this job again after a lost
 * network or a killed process, and the download continues from its `.part` file.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@AndroidEntryPoint
class ModelDownloadJob : JobService() {
    @Inject lateinit var downloader: ModelDownloader

    private val scope = MainScope()
    private var watch: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!downloader.continueInJob()) return false
        show(params, percent(downloader.progress.value))
        watch = scope.launch {
            val shown = launch {
                downloader.progress.distinctUntilChangedBy(::percent).collect {
                    show(params, percent(it))
                    updateTransferredNetworkBytes(params, it.downloadedBytes, 0)
                }
            }
            downloader.awaitEnd()
            shown.cancel()
            // Out of retries, say on Wi-Fi without internet: Android tries again later.
            jobFinished(params, downloader.progress.value.failure == ModelDownloader.Failure.NETWORK)
        }
        return true
    }

    /** True asks Android to start the job again once it can, unless the download is done or was cancelled. */
    override fun onStopJob(params: JobParameters): Boolean {
        watch?.cancel()
        return downloader.pause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(params: JobParameters, percent: Int) =
        setNotification(params, NOTIFICATION_ID, notification(percent), JOB_END_NOTIFICATION_POLICY_REMOVE)

    private fun notification(percent: Int): Notification {
        val title = getString(R.string.chat_download_notification_title)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, title, NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(getString(R.string.chat_download_notification_description))
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                packageManager.getLaunchIntentForPackage(packageName)
                    ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
            )
            .build()
    }

    companion object {
        private const val TAG = "ModelDownloadJob"
        private const val CHANNEL_ID = "model_download"
        private const val NOTIFICATION_ID = 4311
        private const val JOB_ID = 4311

        private fun percent(progress: ModelDownloader.Progress) =
            (progress.downloadedBytes * 100 / progress.totalBytes.coerceAtLeast(1)).toInt()

        /** Only works while the app is on screen; if refused, the download still runs as long as the app does. */
        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, ModelDownloadJob::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NOT_ROAMING)
                .setEstimatedNetworkBytes(Constants.ModelDownload.MODEL_SIZE_BYTES, 0)
                .build()
            val result = context.getSystemService(JobScheduler::class.java).schedule(job)
            if (result != JobScheduler.RESULT_SUCCESS) Log.w(TAG, "Model download won't continue in the background")
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
    }
}
