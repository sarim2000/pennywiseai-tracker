package com.pennywiseai.tracker.data.email

import android.app.PendingIntent

/**
 * Read-only Gmail access through Google's on-device authorization (the token never leaves the
 * phone). Needs Play services, so only the Play build has it.
 */
interface GmailAuth {
    /** A fresh access token, or the consent screen Google wants shown first. */
    suspend fun authorize(): GmailAuthResult

    /** Drops [token] from the on-device cache, so the next [authorize] can't hand back a dead one. */
    suspend fun forget(token: String)
}

sealed interface GmailAuthResult {
    data class Token(val value: String) : GmailAuthResult
    data class NeedsConsent(val intent: PendingIntent) : GmailAuthResult
    data object Unavailable : GmailAuthResult
}

const val GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
