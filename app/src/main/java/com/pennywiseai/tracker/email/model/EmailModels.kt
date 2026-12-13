package com.pennywiseai.tracker.email.model

import kotlinx.serialization.Serializable

/**
 * Mutually exclusive active account mode for Google/email access.
 * Only one mode may be active at a time.
 */
enum class ConnectionMode {
    NONE,
    GOOGLE_OAUTH,
    IMAP_APP_PASSWORD
}

/**
 * How PennyWise receives or checks for new emails.
 */
enum class EmailSyncStrategy {
    DIRECT_POLLING,
    EMAIL_BRIDGE,
    NTFY_WAKEUP,
    IMAP_IDLE
}

enum class EmailSourceChannel {
    GMAIL_OAUTH,
    IMAP,
    EMAIL_BRIDGE
}

/**
 * Normalized email payload emitted by all transports (Gmail API, IMAP, Email Bridge).
 * Phase 2 parsing + cross-channel deduplication will consume this model.
 */
data class FetchedEmail(
    val externalId: String,
    val sourceChannel: EmailSourceChannel,
    val sender: String,
    val subject: String,
    val bodyText: String,
    val receivedAtMillis: Long
)

data class EmailFetchBatch(
    val emails: List<FetchedEmail>,
    val nextCursor: String? = null,
    val uidValidity: Long? = null,
    val lastUid: Long? = null,
    val resetOccurred: Boolean = false
)

/**
 * Non-secret metadata preview stored locally for Phase 1 Settings diagnostics
 * so the user can verify email access without retaining full email bodies.
 */
@Serializable
data class EmailPreview(
    val externalId: String = "",
    val sourceChannel: String = "",
    val sender: String = "",
    val subject: String = "",
    val receivedAtMillis: Long = 0L,
    val bodyCharCount: Int = 0
)

data class EmailSyncStatus(
    val lastSyncAtMillis: Long? = null,
    val lastSyncError: String? = null,
    val lastFetchedCount: Int = 0
)

data class ImapConfigSnapshot(
    val email: String = "",
    val host: String = DEFAULT_IMAP_HOST,
    val port: Int = DEFAULT_IMAP_PORT,
    val hasPassword: Boolean = false
) {
    companion object {
        const val DEFAULT_IMAP_HOST = "imap.gmail.com"
        const val DEFAULT_IMAP_PORT = 993
    }
}

data class EmailBridgeConfigSnapshot(
    val baseUrl: String = "",
    val hasToken: Boolean = false
)

data class NtfyConfigSnapshot(
    val topic: String = "",
    val hasSecret: Boolean = false
)

data class EmailScanPeriodConfig(
    val scanMonths: Int = 3,
    val allTime: Boolean = false,
    val useCustomDate: Boolean = false,
    val customDateMillis: Long? = null
) {
    fun resolveStartMillis(zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? {
        if (allTime) return null
        if (useCustomDate && customDateMillis != null) return customDateMillis
        return java.time.LocalDate.now(zoneId)
            .minusMonths(scanMonths.toLong())
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    }
}
