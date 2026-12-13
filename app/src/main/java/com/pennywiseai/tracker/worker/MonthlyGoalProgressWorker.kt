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
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.notification.AppNotificationChannels
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime

@HiltWorker
class MonthlyGoalProgressWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val goalRepository: GoalRepository,
    private val userPreferencesRepository: UserPreferencesRepository
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        try {
            val isEnabled = userPreferencesRepository.goalProgressNotificationEnabled.first()
            if (!isEnabled) return Result.success()

            val now = LocalDate.now()
            val currentMonth = YearMonth.from(now).toString()
            val lastNotified = userPreferencesRepository.getGoalProgressLastNotifiedMonth()

            if (lastNotified != currentMonth && NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                val goals = goalRepository.observeGoals(now).first().filter { it.isActive }
                if (goals.isNotEmpty()) {
                    val onTrackGoals = goals.filter { it.behind.signum() == 0 }
                    val behindGoals = goals.filter { it.behind > BigDecimal.ZERO }

                    val baseCurrency = userPreferencesRepository.baseCurrency.first()
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

                    if (nm != null) {
                        val title: String
                        val body: String

                        if (behindGoals.isEmpty()) {
                            title = context.getString(R.string.notif_goals_all_on_track_title, onTrackGoals.size)
                            body = context.getString(R.string.notif_goals_all_on_track_body)
                        } else {
                            val totalBehind = behindGoals.sumOf { it.behind }
                            title = context.getString(
                                R.string.notif_goals_status_title,
                                onTrackGoals.size,
                                behindGoals.size
                            )
                            body = context.getString(
                                R.string.notif_goals_status_body,
                                behindGoals.size,
                                CurrencyFormatter.formatCurrency(totalBehind, baseCurrency, maskIfHidden = false)
                            )
                        }

                        val intent = Intent(context, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra(MainActivity.EXTRA_OPEN_BUDGETS, true)
                        }
                        val pendingIntent = PendingIntent.getActivity(
                            context,
                            NOTIFICATION_ID,
                            intent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )

                        val notification = NotificationCompat.Builder(context, AppNotificationChannels.CHANNEL_GOAL_PROGRESS)
                            .setSmallIcon(R.drawable.ic_launcher_foreground)
                            .setContentTitle(title)
                            .setContentText(body)
                            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                            .setContentIntent(pendingIntent)
                            .setAutoCancel(true)
                            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                            .build()

                        try {
                            nm.notify(NOTIFICATION_ID, notification)
                        } catch (_: SecurityException) {
                            // Permission revoked concurrently
                        }

                        userPreferencesRepository.setGoalProgressLastNotifiedMonth(currentMonth)
                    }
                }
            }
        } finally {
            // Re-arm for the next month's Day 1 midnight
            scheduleNext(context)
        }

        return Result.success()
    }

    companion object {
        const val WORK_NAME = "monthly_goal_progress_worker"
        const val NOTIFICATION_ID = 300_001

        internal fun nextRun(now: ZonedDateTime): ZonedDateTime {
            val firstOfCurrentMonthMidnight = now.toLocalDate().withDayOfMonth(1).atStartOfDay(now.zone)
            return if (firstOfCurrentMonthMidnight.isAfter(now)) {
                firstOfCurrentMonthMidnight
            } else {
                now.toLocalDate().plusMonths(1).withDayOfMonth(1).atStartOfDay(now.zone)
            }
        }

        fun scheduleNext(context: Context) {
            val now = ZonedDateTime.now()
            val target = nextRun(now)
            val delay = Duration.between(now, target).coerceAtLeast(Duration.ZERO)
            val request = OneTimeWorkRequestBuilder<MonthlyGoalProgressWorker>()
                .setInitialDelay(delay)
                .addTag(WORK_NAME)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun sync(context: Context, enabled: Boolean) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(WORK_NAME)
            } else {
                scheduleNext(context)
            }
        }
    }
}
