package com.pennywiseai.tracker.backup.scheduler

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pennywiseai.tracker.backup.model.BackupDestination
import com.pennywiseai.tracker.backup.model.BackupProfile
import com.pennywiseai.tracker.backup.model.ScheduleConfig
import com.pennywiseai.tracker.worker.BackupExecutionWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

@Singleton
class BackupScheduleManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun scheduleProfile(
        profile: BackupProfile,
        now: LocalDateTime = LocalDateTime.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ) {
        val workManager = WorkManager.getInstance(context)
        val workName = getWorkName(profile.id)

        if (!profile.isEnabled) {
            workManager.cancelUniqueWork(workName)
            return
        }

        val nextTrigger = computeNextTrigger(profile.scheduleConfig, now)
        val delayMs = Duration.between(
            now.atZone(zoneId).toInstant(),
            nextTrigger.atZone(zoneId).toInstant()
        ).toMillis().coerceAtLeast(0L)

        val constraintsBuilder = Constraints.Builder()
            .setRequiresBatteryNotLow(true)

        if (profile.destination is BackupDestination.GoogleDrive) {
            constraintsBuilder.setRequiredNetworkType(NetworkType.CONNECTED)
        }

        val workRequest = OneTimeWorkRequestBuilder<BackupExecutionWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraintsBuilder.build())
            .setInputData(workDataOf(KEY_PROFILE_ID to profile.id))
            .addTag("backup_profile")
            .build()

        workManager.enqueueUniqueWork(
            workName,
            ExistingWorkPolicy.REPLACE,
            workRequest
        )
    }

    fun runProfileNow(profileId: String) {
        val workManager = WorkManager.getInstance(context)
        val workRequest = OneTimeWorkRequestBuilder<BackupExecutionWorker>()
            .setInputData(
                workDataOf(
                    KEY_PROFILE_ID to profileId,
                    KEY_FORCE_RUN to true
                )
            )
            .addTag("backup_profile_immediate")
            .build()
        workManager.enqueue(workRequest)
    }

    fun cancelProfile(profileId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(getWorkName(profileId))
    }

    fun cancelAll() {
        WorkManager.getInstance(context).cancelAllWorkByTag("backup_profile")
        WorkManager.getInstance(context).cancelAllWorkByTag("backup_profile_immediate")
    }

    companion object {
        const val KEY_PROFILE_ID = "profile_id"
        const val KEY_FORCE_RUN = "force_run"
        fun getWorkName(profileId: String) = "backup_profile_$profileId"

        fun computeNextTrigger(
            config: ScheduleConfig,
            from: LocalDateTime = LocalDateTime.now()
        ): LocalDateTime {
            return when (config) {
                is ScheduleConfig.Daily -> {
                    var candidate = from.withHour(config.hour).withMinute(config.minute).withSecond(0).withNano(0)
                    if (!candidate.isAfter(from)) {
                        candidate = candidate.plusDays(1)
                    }
                    candidate
                }
                is ScheduleConfig.Weekly -> {
                    val targetDow = config.dayOfWeek.coerceIn(1, 7)
                    var candidate = from.withHour(config.hour).withMinute(config.minute).withSecond(0).withNano(0)
                    while (candidate.dayOfWeek.value != targetDow || !candidate.isAfter(from)) {
                        candidate = candidate.plusDays(1)
                    }
                    candidate
                }
                is ScheduleConfig.Monthly -> {
                    if (config.isLastDay) {
                        val lastDayCurrent = from.toLocalDate().lengthOfMonth()
                        var candidate = from.withDayOfMonth(lastDayCurrent).withHour(config.hour).withMinute(config.minute).withSecond(0).withNano(0)
                        if (!candidate.isAfter(from)) {
                            val nextMonth = from.plusMonths(1)
                            candidate = nextMonth.withDayOfMonth(nextMonth.toLocalDate().lengthOfMonth())
                                .withHour(config.hour).withMinute(config.minute).withSecond(0).withNano(0)
                        }
                        candidate
                    } else {
                        val targetDay = min(config.dayOfMonth.coerceIn(1, 31), from.toLocalDate().lengthOfMonth())
                        var candidate = from.withDayOfMonth(targetDay).withHour(config.hour).withMinute(config.minute).withSecond(0).withNano(0)
                        if (!candidate.isAfter(from)) {
                            val nextMonth = from.plusMonths(1)
                            val nextTargetDay = min(config.dayOfMonth.coerceIn(1, 31), nextMonth.toLocalDate().lengthOfMonth())
                            candidate = nextMonth.withDayOfMonth(nextTargetDay)
                                .withHour(config.hour).withMinute(config.minute).withSecond(0).withNano(0)
                        }
                        candidate
                    }
                }
                is ScheduleConfig.Quarterly -> {
                    val quarterMonths = when (config.monthOfQuarter) {
                        2 -> listOf(2, 5, 8, 11)
                        3 -> listOf(3, 6, 9, 12)
                        else -> listOf(1, 4, 7, 10)
                    }
                    var candidateDate = from.toLocalDate()
                    var found: LocalDateTime? = null
                    for (monthOffset in 0..12) {
                        val checkDate = candidateDate.plusMonths(monthOffset.toLong())
                        if (checkDate.monthValue in quarterMonths) {
                            val targetDay = min(config.dayOfMonth.coerceIn(1, 31), checkDate.lengthOfMonth())
                            val candidate = checkDate.withDayOfMonth(targetDay)
                                .atTime(config.hour, config.minute, 0, 0)
                            if (candidate.isAfter(from)) {
                                found = candidate
                                break
                            }
                        }
                    }
                    found ?: from.plusMonths(3).withHour(config.hour).withMinute(config.minute)
                }
                is ScheduleConfig.Cron -> {
                    CronParser.findNext(config.expression, from) ?: from.plusDays(1)
                }
            }
        }
    }
}
