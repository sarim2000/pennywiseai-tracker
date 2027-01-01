package com.pennywiseai.tracker.data.email

/**
 * How this build reads Gmail: Google sign-in where Play services exist, an app password over IMAP
 * where they don't. Which one is bound in each flavor's `GmailSourceModule`; everything after
 * fetching (senders, checks, booking, duplicates) is [GmailSync]'s and the same for both.
 */
interface GmailSource {
    /** True when the user connects with [connect], false when with [authorize]. */
    val usesAppPassword: Boolean

    /** Google sign-in: access, or the consent screen to show first. */
    suspend fun authorize(): GmailAuthResult = GmailAuthResult.Unavailable

    /** App password: checks it with Gmail and, if it works, keeps it sealed on this phone. */
    suspend fun connect(address: String, password: String): AppPasswordResult = AppPasswordResult.REFUSED

    /**
     * Runs [block] on the open mailbox; it can run a second time if access had to be renewed.
     * False, without running it, when Gmail isn't connected.
     */
    suspend fun read(block: suspend (GmailMailbox) -> Unit): Boolean

    /** Cuts access and forgets it. */
    suspend fun disconnect()
}

/** An open mailbox. Read-only: nothing here can send, change, delete or mark mail as read. */
interface GmailMailbox {
    suspend fun address(): String

    /** Ids of every message matching the Gmail search [query], newest first. */
    suspend fun listIds(query: String): List<String>

    /** Null when it is gone, or too big to be an alert. */
    suspend fun message(id: String): GmailMessage?
}

/** Ends a run; what it read so far is kept, and the next one goes on from there. */
sealed class GmailStopped(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Gmail no longer lets us in. Trying again won't help until the user reconnects. */
    class Refused(cause: Throwable? = null) : GmailStopped("Gmail refused access", cause)

    class ConnectionLost(cause: Throwable? = null) : GmailStopped("Connection to Gmail was lost", cause)
}

enum class AppPasswordResult {
    CONNECTED,

    /** Wrong address or password. */
    REFUSED,

    /** Gmail couldn't be reached, or is busy. */
    UNREACHABLE,

    /** "All Mail" is hidden from IMAP in Gmail's settings. */
    NO_ALL_MAIL
}
