package com.pennywiseai.tracker.data.email

/** Offers an email no parser read in Unrecognized, where the user can add it or teach its shape. */
interface EmailSuggestions {
    /** [verified]: Gmail confirmed the sender. If not, it is only offered, even where the user switched automatic adding on. */
    suspend fun offer(sender: String, body: String, timestamp: Long, verified: Boolean)
}
