package com.pennywiseai.tracker.data.household

/**
 * When the household syncs, and the one prompt it raises. `worker` implements it (`worker/HouseholdSyncWorker.kt`),
 * so `data` doesn't depend on WorkManager.
 */
interface HouseholdWork {
    /** As soon as there's a network, never cutting a running upload short. */
    fun syncNow()

    /** At [at] (epoch millis), for the earliest delayed share. */
    fun syncAt(at: Long)

    /** The 15-minute fallback. */
    fun ensurePeriodic()

    /** Leave: drop what's queued or running (its upload is abandoned) and start the run that sends the LEAVE. */
    fun restart()

    fun cancelAll()

    /**
     * The "ask me" prompt for [waiting] held entries, without amount or merchant; 0 takes it away.
     * Without [alert] it only updates one already showing.
     */
    fun askToShare(waiting: Int, alert: Boolean)

    /**
     * The reminder for [due] shared bills of mine due tomorrow, without name, amount or merchant; 0 takes it
     * away. Without [alert] it only updates one already showing (paid, skipped or reassigned since).
     */
    fun billsDue(due: Int, alert: Boolean)

    /** The household's next 9 AM check, regardless of network; null cancels any scheduled checks. */
    fun checkBillsAt(at: Long?)
}
