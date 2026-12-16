package com.pennywiseai.tracker.data.email

import android.app.PendingIntent

/**
 * Read-only Gmail access. The Play build asks Google's on-device authorization
 * (the token never leaves the phone); the F-Droid build has none, since that
 * needs Play services.
 */
interface GmailAuth {
    val isAvailable: Boolean

    /** A fresh access token, or the consent screen Google wants shown first. */
    suspend fun authorize(): GmailAuthResult
}

sealed interface GmailAuthResult {
    data class Token(val value: String) : GmailAuthResult
    data class NeedsConsent(val intent: PendingIntent) : GmailAuthResult
    data object Unavailable : GmailAuthResult
}

const val GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
