package com.pennywiseai.tracker.email.sync

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class EmailSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val emailSyncManager: EmailSyncManager
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val reason = inputData.getString(KEY_REASON) ?: "periodic"
        val outcome = emailSyncManager.syncNow(reason)
        if (!outcome.success) {
            Log.w(TAG, "Email sync failed ($reason): ${outcome.errorMessage}")
        }
        // Return success so WorkManager keeps the periodic schedule steady without
        // piling up exponential retries on transient auth/config states.
        return Result.success()
    }

    companion object {
        private const val TAG = "EmailSyncWorker"
        const val KEY_REASON = "sync_reason"
    }
}
