package com.pennywiseai.tracker.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.pennywiseai.tracker.backup.folder.ScheduledFolderBackupConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScheduledFolderBackupScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) {
    /**
     * Runs on every app start too, so it keeps a backup already scheduled: replacing it would
     * measure the new delay from when the old one was scheduled, landing at any hour of the day.
     */
    fun schedule() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request().setInitialDelay(computeInitialDelayMs(), TimeUnit.MILLISECONDS).build()
        )
    }

    /**
     * WorkManager counts a day from when the last run ended, so a late one would make every
     * later one late. Called by the run [id] once it has written its backup, and only then:
     * a fixed time would replace the retry of one that hasn't.
     */
    fun pinNextRun(id: UUID) {
        // Whole milliseconds, so the two halves of the sum don't round to just before 2 AM.
        val now = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS)
        WorkManager.getInstance(context).updateWork(
            request()
                .setId(id)
                .setNextScheduleTimeOverride(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() + computeInitialDelayMs(now))
                .build()
        )
    }

    private fun request() = PeriodicWorkRequestBuilder<ScheduledFolderBackupWorker>(24, TimeUnit.HOURS)
        .setConstraints(
            Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
        )

    fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    companion object {
        const val WORK_NAME = "scheduled_folder_backup"

        /**
         * Milliseconds until the next [ScheduledFolderBackupConstants.BACKUP_HOUR_OF_DAY]:00
         * in the device's default timezone.
         */
        fun computeInitialDelayMs(
            now: LocalDateTime = LocalDateTime.now(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ): Long {
            val targetTime = LocalTime.of(
                ScheduledFolderBackupConstants.BACKUP_HOUR_OF_DAY,
                0
            )
            var nextRun = now.toLocalDate().atTime(targetTime)
            if (!nextRun.isAfter(now)) {
                nextRun = nextRun.plusDays(1)
            }
            return Duration.between(now.atZone(zoneId).toInstant(), nextRun.atZone(zoneId).toInstant())
                .toMillis()
        }
    }
}
