package com.pennywiseai.tracker.worker

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TagsReviewPeriod
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.notification.AppNotificationChannels
import com.pennywiseai.tracker.receiver.TagsReviewActionReceiver
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

@HiltWorker
class TagsReviewWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val transactionRepository: TransactionRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        var enabled = false
        var period = TagsReviewPeriod.PAST_DAY
        try {
            enabled = userPreferencesRepository.tagsReviewEnabled.first()
            if (!enabled) return Result.success()

            period = userPreferencesRepository.tagsReviewPeriod.first()
            val now = ZonedDateTime.now()
            val (windowStart, windowEnd) = completedWindow(now, period)
            val windowEndMillis = windowEnd.toInstant().toEpochMilli()
            val lastNotifiedEnd = userPreferencesRepository.getTagsReviewLastNotifiedWindowEnd()

            if (lastNotifiedEnd != null && windowEndMillis <= lastNotifiedEnd) {
                return Result.success()
            }

            // Seal this notification window immediately so we never re-notify for the same period.
            userPreferencesRepository.setTagsReviewLastNotifiedWindowEnd(windowEndMillis)

            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                return Result.success()
            }

            val ignored = ignoredAccountsStore.keys()
            val unreviewed = transactionRepository.getUnreviewedTagTransactionsBetween(
                start = windowStart.toLocalDateTime(),
                endExclusive = windowEnd.toLocalDateTime()
            ).filterNot { IgnoredAccountsStore.isIgnored(ignored, it.bankName, it.accountNumber) }

            if (unreviewed.isEmpty()) {
                return Result.success()
            }

            val windowStartMillis = windowStart.toInstant().toEpochMilli()
            val count = unreviewed.size
            val bodyRes = when (period) {
                TagsReviewPeriod.PAST_DAY -> R.plurals.notif_tags_review_body_day
                TagsReviewPeriod.PAST_WEEK -> R.plurals.notif_tags_review_body_week
                TagsReviewPeriod.PAST_MONTH -> R.plurals.notif_tags_review_body_month
            }
            val body = context.resources.getQuantityString(bodyRes, count, count)

            val contentIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_TAGS_REVIEW
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_TAGS_REVIEW, true)
                putExtra(EXTRA_WINDOW_START_MILLIS, windowStartMillis)
                putExtra(EXTRA_WINDOW_END_MILLIS, windowEndMillis)
            }
            val contentPendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                contentIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, AppNotificationChannels.CHANNEL_TAGS_REVIEW)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(context.getString(R.string.notif_tags_review_title))
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(contentPendingIntent)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .addAction(
                    0,
                    context.getString(R.string.notif_tags_review_action_mark_all),
                    TagsReviewActionReceiver.markAllIntent(
                        context = context,
                        windowStartMillis = windowStartMillis,
                        windowEndMillis = windowEndMillis,
                        notificationId = NOTIFICATION_ID
                    )
                )
                .addAction(
                    0,
                    context.getString(R.string.notif_tags_review_action_dismiss),
                    TagsReviewActionReceiver.dismissIntent(
                        context = context,
                        notificationId = NOTIFICATION_ID
                    )
                )
                .build()

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null) {
                try {
                    nm.notify(NOTIFICATION_ID, notification)
                } catch (_: SecurityException) {
                    // Permission revoked concurrently
                }
            }
        } finally {
            if (enabled) {
                scheduleNext(context, period)
            }
        }
        return Result.success()
    }

    companion object {
        const val WORK_NAME = "tags_review_worker"
        const val NOTIFICATION_ID = -10
        const val ACTION_OPEN_TAGS_REVIEW = "com.pennywiseai.tracker.ACTION_OPEN_TAGS_REVIEW"
        const val EXTRA_OPEN_TAGS_REVIEW = "com.pennywiseai.tracker.OPEN_TAGS_REVIEW"
        const val EXTRA_WINDOW_START_MILLIS = "com.pennywiseai.tracker.TAGS_REVIEW_WINDOW_START"
        const val EXTRA_WINDOW_END_MILLIS = "com.pennywiseai.tracker.TAGS_REVIEW_WINDOW_END"

        /**
         * Next 12:00 AM local run strictly after [now]:
         * - PAST_DAY: tomorrow 00:00
         * - PAST_WEEK: next Monday 00:00
         * - PAST_MONTH: 1st of next month 00:00
         */
        internal fun nextRun(now: ZonedDateTime, period: TagsReviewPeriod): ZonedDateTime {
            val today = now.toLocalDate()
            return when (period) {
                TagsReviewPeriod.PAST_DAY -> today.plusDays(1).atStartOfDay(now.zone)
                TagsReviewPeriod.PAST_WEEK -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atStartOfDay(now.zone)
                TagsReviewPeriod.PAST_MONTH -> today.plusMonths(1).withDayOfMonth(1).atStartOfDay(now.zone)
            }
        }

        /**
         * The most recently completed [start, endExclusive) window as of [now]:
         * - PAST_DAY: [yesterday 00:00, today 00:00)
         * - PAST_WEEK: [previous Monday - 7d 00:00, previousOrSame Monday 00:00)
         * - PAST_MONTH: [1st of last month 00:00, 1st of this month 00:00)
         */
        internal fun completedWindow(now: ZonedDateTime, period: TagsReviewPeriod): Pair<ZonedDateTime, ZonedDateTime> {
            val today = now.toLocalDate()
            return when (period) {
                TagsReviewPeriod.PAST_DAY -> {
                    val end = today.atStartOfDay(now.zone)
                    val start = today.minusDays(1).atStartOfDay(now.zone)
                    start to end
                }
                TagsReviewPeriod.PAST_WEEK -> {
                    val endDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    val end = endDate.atStartOfDay(now.zone)
                    val start = endDate.minusWeeks(1).atStartOfDay(now.zone)
                    start to end
                }
                TagsReviewPeriod.PAST_MONTH -> {
                    val endDate = today.withDayOfMonth(1)
                    val end = endDate.atStartOfDay(now.zone)
                    val start = endDate.minusMonths(1).atStartOfDay(now.zone)
                    start to end
                }
            }
        }

        fun toLocalDateTime(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDateTime =
            ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(epochMillis), zone).toLocalDateTime()

        fun cancelNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID)
        }

        fun scheduleNext(context: Context, period: TagsReviewPeriod) {
            val now = ZonedDateTime.now()
            val target = nextRun(now, period)
            val delay = Duration.between(now, target).coerceAtLeast(Duration.ZERO)
            val request = OneTimeWorkRequestBuilder<TagsReviewWorker>()
                .setInitialDelay(delay)
                .addTag(WORK_NAME)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun sync(context: Context, enabled: Boolean, period: TagsReviewPeriod) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(WORK_NAME)
            } else {
                scheduleNext(context, period)
            }
        }
    }
}
