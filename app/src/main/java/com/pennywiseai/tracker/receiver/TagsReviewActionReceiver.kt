package com.pennywiseai.tracker.receiver

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.worker.TagsReviewWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles actions on the persistent Tags Review notification:
 * - [ACTION_MARK_ALL_REVIEWED]: marks all unreviewed EXPENSE/CREDIT transactions in the notified window as reviewed.
 * - [ACTION_DISMISS]: cancels the notification while keeping transactions unreviewed for on-demand Settings review.
 */
class TagsReviewActionReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TagsReviewActionEntryPoint {
        fun transactionRepository(): TransactionRepository
    }

    companion object {
        private const val TAG = "TagsReviewAction"
        const val ACTION_MARK_ALL_REVIEWED = "com.pennywiseai.tracker.ACTION_TAGS_REVIEW_MARK_ALL"
        const val ACTION_DISMISS = "com.pennywiseai.tracker.ACTION_TAGS_REVIEW_DISMISS"
        private const val EXTRA_WINDOW_START_MILLIS = "window_start_millis"
        private const val EXTRA_WINDOW_END_MILLIS = "window_end_millis"
        private const val EXTRA_NOTIFICATION_ID = "notification_id"

        fun markAllIntent(
            context: Context,
            windowStartMillis: Long,
            windowEndMillis: Long,
            notificationId: Int
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId * 2,
            Intent(context, TagsReviewActionReceiver::class.java).apply {
                action = ACTION_MARK_ALL_REVIEWED
                putExtra(EXTRA_WINDOW_START_MILLIS, windowStartMillis)
                putExtra(EXTRA_WINDOW_END_MILLIS, windowEndMillis)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun dismissIntent(
            context: Context,
            notificationId: Int
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId * 2 + 1,
            Intent(context, TagsReviewActionReceiver::class.java).apply {
                action = ACTION_DISMISS
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, TagsReviewWorker.NOTIFICATION_ID)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        when (intent.action) {
            ACTION_DISMISS -> {
                nm?.cancel(notificationId)
            }
            ACTION_MARK_ALL_REVIEWED -> {
                val startMillis = intent.getLongExtra(EXTRA_WINDOW_START_MILLIS, -1L)
                val endMillis = intent.getLongExtra(EXTRA_WINDOW_END_MILLIS, -1L)
                if (startMillis < 0L || endMillis <= startMillis) {
                    nm?.cancel(notificationId)
                    return
                }
                val entryPoint = EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    TagsReviewActionEntryPoint::class.java
                )
                val pendingResult = goAsync()
                receiverScope.launch {
                    try {
                        entryPoint.transactionRepository().markTagsReviewedBetween(
                            start = TagsReviewWorker.toLocalDateTime(startMillis),
                            endExclusive = TagsReviewWorker.toLocalDateTime(endMillis),
                            bypassDemo = true
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to mark tags reviewed for window", e)
                    } finally {
                        nm?.cancel(notificationId)
                        pendingResult.finish()
                    }
                }
            }
            else -> Log.w(TAG, "Unknown action: ${intent.action}")
        }
    }
}
