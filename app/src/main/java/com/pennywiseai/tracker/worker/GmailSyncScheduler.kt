package com.pennywiseai.tracker.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.email.GmailSync
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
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
        work.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<GmailSyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build()
        )
        syncSoon()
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
        gmailSync.sync()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("GmailSyncWorker", "Sync failed", e)
        if (runAttemptCount < 3) Result.retry() else Result.success()
    }
}
