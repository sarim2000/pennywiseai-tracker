package com.pennywiseai.tracker.data.email

/** Offers an email no parser read in Unrecognized, where the user can add it or teach its shape. */
interface EmailSuggestions {
    /** [tracked]: a sender the user added, so anything that reads as money is listed. */
    suspend fun offer(sender: String, body: String, timestamp: Long, tracked: Boolean)
}
