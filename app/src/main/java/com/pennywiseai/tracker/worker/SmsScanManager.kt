package com.pennywiseai.tracker.worker

import android.content.Context
import android.os.SystemClock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pennywiseai.tracker.core.SmsScanRunning
import com.pennywiseai.tracker.utils.canReadSms
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages SMS scanning operations using WorkManager.
 * Uses OptimizedSmsReaderWorker for parallel processing and progress tracking.
 */
@Singleton
class SmsScanManager @Inject constructor(
    @ApplicationContext private val context: Context
) : SmsScanRunning {
    private val workManager = WorkManager.getInstance(context)

    /**
     * Starts a one-time SMS scan using the optimized worker for faster processing.
     * [rescanAll] re-reads the whole scan window without deleting anything, so it
     * adds what an earlier scan missed and keeps every edit.
     */
    fun startSmsLoggingScan(rescanAll: Boolean = false) {
        val smsReaderWork = OneTimeWorkRequestBuilder<OptimizedSmsReaderWorker>()
            .setInputData(workDataOf(OptimizedSmsReaderWorker.INPUT_RESCAN_ALL to rescanAll))
            .addTag("sms_logging")
            .addTag("optimized_sms_processing")
            // Home watches this tag, so it shows a scan started here as running.
            .addTag(OptimizedSmsReaderWorker.WORK_NAME)
            .build()

        workManager.enqueueUniqueWork(
            OptimizedSmsReaderWorker.WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            smsReaderWork
        )
    }

    /**
     * An incremental scan (from the last finished one, so it reads whatever arrived while
     * messages weren't being read), unless a scan is already queued or running: that one,
     * maybe a rebuild, is never replaced.
     */
    fun startScanUnlessRunning() {
        val smsReaderWork = OneTimeWorkRequestBuilder<OptimizedSmsReaderWorker>()
            .addTag("sms_logging")
            .addTag("optimized_sms_processing")
            .addTag(OptimizedSmsReaderWorker.WORK_NAME)
            .build()
        workManager.enqueueUniqueWork(OptimizedSmsReaderWorker.WORK_NAME, ExistingWorkPolicy.KEEP, smsReaderWork)
    }

    @Volatile private var caughtUpAt: Long? = null

    /**
     * The app came to the foreground: read what arrived without the "new SMS" broadcast.
     * A bank's verified-sender (RCS) messages never send it, so until now only Sync found
     * them (#1521). Incremental, never replaces a running scan, and tagged [TAG_QUIET] so
     * Home shows no progress dialog. Without SMS access it does nothing.
     */
    fun catchUpOnForeground(nowElapsedMillis: Long = SystemClock.elapsedRealtime()) {
        if (!catchUpDue(nowElapsedMillis, caughtUpAt) || !context.canReadSms()) return
        caughtUpAt = nowElapsedMillis
        val smsReaderWork = OneTimeWorkRequestBuilder<OptimizedSmsReaderWorker>()
            .addTag("sms_logging")
            .addTag(OptimizedSmsReaderWorker.WORK_NAME)
            .addTag(TAG_QUIET)
            .build()
        workManager.enqueueUniqueWork(OptimizedSmsReaderWorker.WORK_NAME, ExistingWorkPolicy.KEEP, smsReaderWork)
    }

    /** Whether a scan is queued or running, whoever started it. */
    override fun isScanRunning(): Flow<Boolean> =
        workManager.getWorkInfosForUniqueWorkFlow(OptimizedSmsReaderWorker.WORK_NAME)
            .map { infos -> infos.any { !it.state.isFinished } }

    companion object {
        /** A scan nobody asked for: it runs without Home's progress dialog. */
        const val TAG_QUIET = "sms_quiet_catch_up"

        // Switching apps and back shouldn't queue a scan each time.
        private const val CATCH_UP_GAP_MILLIS = 5 * 60 * 1000L

        internal fun catchUpDue(nowMillis: Long, lastMillis: Long?): Boolean =
            lastMillis == null || nowMillis - lastMillis >= CATCH_UP_GAP_MILLIS
    }
}
