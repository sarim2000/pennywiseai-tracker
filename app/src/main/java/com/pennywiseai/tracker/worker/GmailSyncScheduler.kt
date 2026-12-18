package com.pennywiseai.tracker.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.email.GmailSync
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** When Gmail alerts are read: on app open, plus every 15 minutes as the safety net. */
@Singleton
class GmailSyncScheduler @Inject constructor(
    @ApplicationContext context: Context,
    private val gmailSync: GmailSync,
) {
    private val work = WorkManager.getInstance(context)
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    suspend fun connect(backDays: Int) {
        gmailSync.start(backDays)
        // A new periodic job runs its first check right away; a one-shot as well would be a second run.
        work.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            PeriodicWorkRequestBuilder<GmailSyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
        )
    }

    suspend fun disconnect() {
        work.cancelUniqueWork(PERIODIC)
        work.cancelUniqueWork(ONE_SHOT)
        gmailSync.disconnect()
    }

    suspend fun syncSoon() {
        if (!gmailSync.enabled.first()) return
        work.enqueueUniqueWork(
            ONE_SHOT, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<GmailSyncWorker>().setConstraints(online).build()
        )
    }

    private companion object {
        const val PERIODIC = "pennywise_gmail_periodic_sync"
        const val ONE_SHOT = "pennywise_gmail_sync_now"
    }
}

@HiltWorker
class GmailSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val gmailSync: GmailSync,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        coroutineScope {
            // A long read (the first one, or a new sender's 90 days) goes foreground with its progress,
            // or Android freezes the app the moment it's closed and the read stalls until it's reopened.
            val shown = launch {
                gmailSync.progress.filterNotNull().filter { it.total >= FOREGROUND_FROM }.collect { p ->
                    runCatching { setForeground(foregroundInfo(p.done, p.total)) }
                        .onFailure { Log.w("GmailSyncWorker", "Not allowed to go foreground", it) } // started in the background on Android 12+
                }
            }
            gmailSync.sync()
            shown.cancel()
        }
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("GmailSyncWorker", "Sync failed", e)
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }

    private fun foregroundInfo(done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, applicationContext.getString(R.string.notif_gmail_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(applicationContext.getString(R.string.gmail_status_reading, done, total))
            .setContentIntent(
                applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName)?.let {
                    PendingIntent.getActivity(applicationContext, NOTIFICATION_ID, it, PendingIntent.FLAG_IMMUTABLE)
                }
            )
            .setProgress(total, done, false)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val CHANNEL = "gmail_sync"
        const val NOTIFICATION_ID = 9002
        const val FOREGROUND_FROM = 30
    }
}
