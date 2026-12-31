package com.pennywiseai.tracker.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.data.repository.BankNotificationRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Processes bank notifications that were logged but never settled: the save failed, or the
 * app was killed first. Enqueued as a one-shot delayed job, and again when the listener connects.
 */
@HiltWorker
class BankNotificationRetryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val processor: SmsTransactionProcessor,
    private val notificationRepository: BankNotificationRepository
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "BankNotifRetryWorker"
        private const val WORK_NAME = "bank_notification_retry"
        private const val MAX_ATTEMPTS = 5

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<BankNotificationRetryWorker>()
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }

    override suspend fun doWork(): Result {
        val unprocessed = notificationRepository.getUnprocessed()
        if (unprocessed.isEmpty()) return Result.success()

        Log.d(TAG, "Retrying ${unprocessed.size} unprocessed notifications")

        var anyFailed = false
        for (notification in unprocessed) {
            try {
                val postedAt = notification.postedAt
                    .atZone(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
                if (processor.isNotificationBooked(notification.senderAlias, notification.messageBody, postedAt)) {
                    notificationRepository.markProcessed(notification.id, null)
                    continue
                }
                val result = processor.processAndSaveTransaction(
                    sender = notification.senderAlias,
                    body = notification.messageBody,
                    timestamp = postedAt
                )
                anyFailed = anyFailed || result.failed
                if (result.settled) {
                    // Clear intentional drops too, so an ignored account's
                    // notifications don't pile up and get retried forever (#826).
                    notificationRepository.markProcessed(notification.id, result.transactionId)
                    Log.d(TAG, "Retry settled notification ${notification.id}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                anyFailed = true
                Log.e(TAG, "Retry failed for notification ${notification.id}", e)
            }
        }

        // One that failed after the list was read couldn't queue a run of its own: this one was running.
        val read = unprocessed.mapTo(HashSet()) { it.id }
        val more = anyFailed || notificationRepository.getUnprocessed().any { it.id !in read }
        // Given up on here, it's tried again when the listener next connects.
        return if (more && runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.success()
    }
}
