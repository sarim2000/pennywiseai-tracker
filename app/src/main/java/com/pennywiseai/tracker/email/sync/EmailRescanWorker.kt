package com.pennywiseai.tracker.email.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.worker.OptimizedSmsReaderWorker
import com.pennywiseai.tracker.worker.ScanNotificationHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * One-shot worker invoked from Home's Sync action to rescan emails within the
 * configured Email Scan Period while publishing WorkInfo progress compatible with
 * [com.pennywiseai.tracker.ui.components.SmsParsingProgressDialog].
 */
@HiltWorker
class EmailRescanWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val emailSyncManager: EmailSyncManager
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val mode = inputData.getString(KEY_MODE) ?: MODE_RESCAN
        val startMs = System.currentTimeMillis()
        val notificationTitle = applicationContext.getString(R.string.email_scan_title)
        runCatching {
            setForeground(
                ScanNotificationHelper.createForegroundInfo(
                    context = applicationContext,
                    workId = id,
                    notificationId = ScanNotificationHelper.EMAIL_NOTIFICATION_ID,
                    title = notificationTitle,
                    processed = 0,
                    total = 0,
                    estimatedRemainingMs = 0L
                )
            )
        }
        setProgress(
            workDataOf(
                OptimizedSmsReaderWorker.PROGRESS_TOTAL to 0,
                OptimizedSmsReaderWorker.PROGRESS_PROCESSED to 0,
                OptimizedSmsReaderWorker.PROGRESS_TIME_ELAPSED to 0L
            )
        )

        var lastForegroundUpdateMs = 0L
        val progressCallback: suspend (Int, Int, Int, Int) -> Unit = { processed, total, parsed, saved ->
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val remaining = if (processed > 0 && total > processed) {
                (elapsed.toDouble() / processed * (total - processed)).toLong()
            } else {
                0L
            }
            setProgress(
                workDataOf(
                    OptimizedSmsReaderWorker.PROGRESS_TOTAL to total,
                    OptimizedSmsReaderWorker.PROGRESS_PROCESSED to processed,
                    OptimizedSmsReaderWorker.PROGRESS_PARSED to parsed,
                    OptimizedSmsReaderWorker.PROGRESS_SAVED to saved,
                    OptimizedSmsReaderWorker.PROGRESS_TIME_ELAPSED to elapsed,
                    OptimizedSmsReaderWorker.PROGRESS_ESTIMATED_TIME_REMAINING to remaining
                )
            )
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastForegroundUpdateMs >= 750L || processed == total) {
                lastForegroundUpdateMs = nowMs
                runCatching {
                    setForeground(
                        ScanNotificationHelper.createForegroundInfo(
                            context = applicationContext,
                            workId = id,
                            notificationId = ScanNotificationHelper.EMAIL_NOTIFICATION_ID,
                            title = notificationTitle,
                            processed = processed,
                            total = total,
                            estimatedRemainingMs = remaining
                        )
                    )
                }
            }
        }

        val outcome = when (mode) {
            MODE_INCREMENTAL_SYNC -> emailSyncManager.syncNow("manual", onProgress = progressCallback)
            MODE_FORCE_RESYNC -> emailSyncManager.rescanWithinPeriod(
                forceResync = true,
                includeAllSenders = false,
                onProgress = progressCallback
            )
            MODE_RESCAN_ALL_SENDERS -> emailSyncManager.rescanWithinPeriod(
                forceResync = false,
                includeAllSenders = true,
                onProgress = progressCallback
            )
            else -> emailSyncManager.rescanWithinPeriod(
                forceResync = false,
                includeAllSenders = false,
                onProgress = progressCallback
            )
        }

        return if (outcome.success) {
            Result.success(
                workDataOf(
                    OptimizedSmsReaderWorker.PROGRESS_SAVED to outcome.fetchedCount,
                    KEY_SAVED to outcome.counts.saved,
                    KEY_EXAMINED to outcome.fetchedCount,
                    KEY_UNRECOGNIZED to outcome.counts.unrecognised
                )
            )
        } else {
            Result.failure(
                workDataOf(KEY_ERROR to (outcome.errorMessage ?: "Email rescan failed"))
            )
        }
    }

    companion object {
        const val WORK_NAME = "pennywise_email_rescan_work"
        const val KEY_ERROR = "email_rescan_error"
        const val KEY_SAVED = "email_rescan_saved"
        const val KEY_EXAMINED = "email_rescan_examined"
        const val KEY_UNRECOGNIZED = "email_rescan_unrecognized"
        const val KEY_MODE = "email_rescan_mode"
        const val MODE_RESCAN = "rescan"
        const val MODE_INCREMENTAL_SYNC = "incremental_sync"
        const val MODE_FORCE_RESYNC = "force_resync"
        const val MODE_RESCAN_ALL_SENDERS = "rescan_all_senders"
    }
}
