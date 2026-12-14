package com.pennywiseai.tracker.worker

import android.util.Log
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.domain.smsimport.SmsScanState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Brackets one scan with the [SmsScanRecord]s the SMS check-up reads: RUNNING before any
 * work, SUCCEEDED only once the scan returns, FAILED when it throws, and CANCELLED when it
 * is cancelled or its work was stopped. A scan that dies with its process stays RUNNING,
 * which reads as interrupted, so no early end ever shows as a success. A scan that returns
 * with failed saves is SUCCEEDED with them counted, and isn't the last success either.
 */
internal class ScanOutcomeRecorder(
    private val preferences: UserPreferencesRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Set once counting starts; a scan that ends before that records no counts. */
    var countsProvider: (() -> SmsScanCounts)? = null

    /**
     * Whether this scan reads the whole window: an earlier whole-window scan that didn't
     * finish clean left messages the incremental cursor won't reach (see
     * [SmsScanRecord.fullWindow]). Known once [run] starts the scan.
     */
    var fullWindow: Boolean = false
        private set

    /**
     * Earlier scans kept failing to save the same messages, past [SmsScanRecord.MAX_SAVE_RETRIES]
     * retries: this scan moves the cursor on even if they fail again. Known once [run] starts.
     */
    var givesUpOnFailedSaves: Boolean = false
        private set

    private var startedAt = 0L
    private var lastSucceededAt: Long? = null
    private var priorFailedSaveStreak = 0

    /** The whole-window marker is stored: [markFullWindow] has nothing to write. */
    private var fullWindowStored = false

    /** Runs [scan] and rethrows whatever it throws, once the outcome is recorded. */
    suspend fun <T> run(isStopped: () -> Boolean, scan: suspend () -> T): T {
        countsProvider = null
        val previous = previousRecord()
        // Always after the stored scan's start, even when the clock reads the same or went
        // back: the late outcome of a scan this one replaced must never pass for newer.
        startedAt = maxOf(clock(), previous.getOrNull()?.let { it.startedAt + 1 } ?: 0L)
        lastSucceededAt = previous.getOrNull()?.lastSucceededAt
        // Unknown isn't "nothing owed": writing over an owed retry would let the next
        // ordinary scan skip messages that failed, so read the whole window instead.
        fullWindow = previous.getOrNull()?.owesFullWindow ?: previous.isFailure
        priorFailedSaveStreak = previous.getOrNull()?.failedSaveStreak ?: 0
        givesUpOnFailedSaves = priorFailedSaveStreak >= SmsScanRecord.MAX_SAVE_RETRIES
        // A marker carried over only counts once it's stored; if not, markFullWindow stores it.
        fullWindowStored = record(running()) && fullWindow
        val result = try {
            scan()
        } catch (e: Exception) {
            val state = if (e is CancellationException || isStopped()) SmsScanState.CANCELLED else SmsScanState.FAILED
            // The coroutine may already be cancelled; the record still has to land.
            withContext(NonCancellable) { record(finished(state)) }
            throw e
        }
        // The scan returned: a cancel now mustn't leave its record RUNNING.
        withContext(NonCancellable) { record(finished(SmsScanState.SUCCEEDED)) }
        return result
    }

    /**
     * The scan reads the whole window, so until it finishes clean the next one must too.
     * Unlike the other records, this one throws when it can't be stored: a scan that went
     * on without it, then died with its process, would leave nothing owing the window, and
     * a rebuild would already have deleted the rows it means to read again.
     */
    suspend fun markFullWindow() {
        if (fullWindowStored) return
        fullWindow = true
        preferences.setLastScanRecord(running())
        fullWindowStored = true
    }

    private fun running() = SmsScanRecord(
        SmsScanState.RUNNING,
        startedAt,
        lastSucceededAt = lastSucceededAt,
        fullWindow = fullWindow,
        failedSaveStreak = priorFailedSaveStreak,
    )

    /**
     * A success with everything saved stamps its own finish time; anything else carries
     * the last success on, so "Scan again" never sits next to "last successful: just now".
     */
    private fun finished(state: SmsScanState): SmsScanRecord {
        val finishedAt = clock()
        val counts = countsProvider?.invoke() ?: SmsScanCounts()
        val clean = state == SmsScanState.SUCCEEDED && counts.failed == 0
        return SmsScanRecord(
            state = state,
            startedAt = startedAt,
            finishedAt = finishedAt,
            counts = counts,
            lastSucceededAt = if (clean) finishedAt else lastSucceededAt,
            fullWindow = fullWindow,
            failedSaveStreak = when {
                counts.failed > 0 -> priorFailedSaveStreak + 1
                clean -> 0
                else -> priorFailedSaveStreak
            },
        )
    }

    /** A failure when the record couldn't be read; success with null when there is none. */
    private suspend fun previousRecord(): Result<SmsScanRecord?> = try {
        Result.success(preferences.lastScanRecord.first())
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.e(TAG, "Couldn't read the last scan record", e)
        Result.failure(e)
    }

    /** Best effort: the check-up's record must never fail the scan itself. False if it failed. */
    private suspend fun record(record: SmsScanRecord): Boolean = try {
        preferences.setLastScanRecord(record)
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.e(TAG, "Couldn't record the scan outcome", e)
        false
    }

    private companion object {
        const val TAG = "ScanOutcomeRecorder"
    }
}
