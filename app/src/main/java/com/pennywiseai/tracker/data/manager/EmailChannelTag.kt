package com.pennywiseai.tracker.data.manager

/**
 * Distinguishes email-ingested transactions from SMS/notification transactions using
 * the existing `TransactionEntity.smsSender` column, avoiding Room schema changes.
 */
object EmailChannelTag {
    const val EMAIL_SENDER_PREFIX = "EMAIL:"

    fun encodeSender(sender: String): String {
        val cleaned = sender.trim()
        return when {
            cleaned.startsWith(EMAIL_SENDER_PREFIX) -> cleaned
            cleaned.isEmpty() -> "${EMAIL_SENDER_PREFIX}unknown"
            else -> "$EMAIL_SENDER_PREFIX$cleaned"
        }
    }

    fun isEmailSender(smsSender: String?): Boolean =
        smsSender?.startsWith(EMAIL_SENDER_PREFIX) == true

    fun decodeSender(smsSender: String?): String =
        smsSender?.removePrefix(EMAIL_SENDER_PREFIX).orEmpty()
}
