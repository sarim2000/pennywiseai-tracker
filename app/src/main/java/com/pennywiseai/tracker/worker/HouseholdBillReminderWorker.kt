package com.pennywiseai.tracker.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.household.HouseholdSync
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/** Checks local household bills at the household's morning, without requiring a network. */
@HiltWorker
class HouseholdBillReminderWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val sync: HouseholdSync
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        sync.remindBills()
        return Result.success()
    }

    companion object {
        private const val TAG = "household_bill_reminder"

        fun schedule(context: Context, at: Long?) {
            val work = WorkManager.getInstance(context)
            if (at == null) {
                work.cancelAllWorkByTag(TAG)
                return
            }
            val request = OneTimeWorkRequestBuilder<HouseholdBillReminderWorker>()
                .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .addTag(TAG)
                .build()
            work.enqueueUniqueWork("$TAG/$at", ExistingWorkPolicy.KEEP, request)
        }
    }
}
