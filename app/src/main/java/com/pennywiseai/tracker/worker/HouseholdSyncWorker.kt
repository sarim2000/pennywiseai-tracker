package com.pennywiseai.tracker.worker

import android.content.Context
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.household.HouseholdSync
import com.pennywiseai.tracker.data.household.HouseholdWork
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * One household sync: fetch and apply, then upload what's due. Runs right away
 * (expedited) when something is due or the app opens, at a delayed share's due
 * time (which hands off to the expedited run), and every 15 minutes as the fallback.
 */
@HiltWorker
class HouseholdSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val sync: HouseholdSync
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Delayed work can't be expedited; at the due time it starts the expedited run instead.
        if (DELAYED in tags) return Result.success().also { syncNow(applicationContext) }
        return if (sync.sync() && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    companion object {
        private const val NOW = "household_sync"
        private const val DELAYED = "household_sync_delayed"
        private const val PERIODIC = "household_sync_periodic"
        private const val MAX_RETRIES = 6

        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        private fun request(delayMillis: Long = 0): OneTimeWorkRequest = OneTimeWorkRequestBuilder<HouseholdSyncWorker>()
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .apply {
                if (delayMillis > 0) {
                    setInitialDelay(delayMillis, TimeUnit.MILLISECONDS).addTag(DELAYED)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Below API 31 expedited work runs as a foreground service with a notification; plain work is enough there.
                    setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }
            }
            .build()

        /**
         * A sync as soon as there's a network: after one that is running (never cutting its upload
         * short), otherwise in place of one waiting out a retry backoff. Blocks briefly; call off the main thread.
         */
        fun syncNow(context: Context) {
            val work = WorkManager.getInstance(context)
            val running = work.getWorkInfosForUniqueWork(NOW).get().any { it.state == WorkInfo.State.RUNNING }
            work.enqueueUniqueWork(NOW, if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request())
        }

        /** A sync at [at] (epoch millis), for the earliest delayed share; replaces the one scheduled before. */
        fun syncAt(context: Context, at: Long) {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(DELAYED, ExistingWorkPolicy.REPLACE, request((at - System.currentTimeMillis()).coerceAtLeast(1)))
        }

        fun ensurePeriodic(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                periodic()
            )
        }

        private fun periodic() = PeriodicWorkRequestBuilder<HouseholdSyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).build()

        /** Leave: cancels whatever is queued or running (its upload is abandoned) and starts the run that sends the LEAVE. */
        fun restart(context: Context) {
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork(DELAYED)
            work.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request())
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, periodic())
        }

        fun cancelAll(context: Context) {
            val work = WorkManager.getInstance(context)
            listOf(NOW, DELAYED, PERIODIC).forEach(work::cancelUniqueWork)
        }
    }
}

/** [HouseholdWork] backed by [HouseholdSyncWorker]. */
class WorkManagerHouseholdWork @Inject constructor(@ApplicationContext private val context: Context) : HouseholdWork {
    override fun syncNow() = HouseholdSyncWorker.syncNow(context)
    override fun syncAt(at: Long) = HouseholdSyncWorker.syncAt(context, at)
    override fun ensurePeriodic() = HouseholdSyncWorker.ensurePeriodic(context)
    override fun restart() = HouseholdSyncWorker.restart(context)
    override fun cancelAll() = HouseholdSyncWorker.cancelAll(context)
    override fun askToShare(waiting: Int, alert: Boolean) = HouseholdAskNotification.show(context, waiting, alert)
    override fun billsDue(due: Int, alert: Boolean) = HouseholdBillNotification.show(context, due, alert)
    override fun checkBillsAt(at: Long?) = HouseholdBillReminderWorker.schedule(context, at)
}
