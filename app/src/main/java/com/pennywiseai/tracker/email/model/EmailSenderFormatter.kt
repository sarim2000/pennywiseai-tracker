package com.pennywiseai.tracker.email.model

import com.pennywiseai.parser.core.email.EmailTextExtractor
import com.pennywiseai.tracker.data.manager.EmailChannelTag

/**
 * Extracts readable sender display name and email ID from stored or RFC-5322 `From` values,
 * handling `EMAIL:` channel tags and RFC-2047 encoded headers.
 */
object EmailSenderFormatter {

    data class ParsedEmailSender(
        val displayName: String,
        val emailAddress: String
    )

    private val EMAIL_IN_BRACKETS = Regex("""<\s*([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,})\s*>""")
    private val BARE_EMAIL = Regex("""([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,})""")

    fun parse(rawSender: String): ParsedEmailSender {
        val stripped = EmailChannelTag.decodeSender(rawSender).trim()
        val decoded = EmailTextExtractor.decodeRfc2047(stripped).trim()
        if (decoded.isEmpty()) return ParsedEmailSender(displayName = "", emailAddress = "")

        val bracketMatch = EMAIL_IN_BRACKETS.find(decoded)
        if (bracketMatch != null) {
            val email = bracketMatch.groupValues[1].trim()
            val namePart = decoded.removeRange(bracketMatch.range)
                .trim()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .trim()
            return ParsedEmailSender(displayName = namePart, emailAddress = email)
        }

        val bareMatch = BARE_EMAIL.find(decoded)
        if (bareMatch != null) {
            val email = bareMatch.groupValues[1].trim()
            val namePart = decoded.removeRange(bareMatch.range)
                .trim()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .trim()
            return ParsedEmailSender(displayName = namePart, emailAddress = email)
        }

        return ParsedEmailSender(displayName = decoded, emailAddress = "")
    }

    /** Normalized `EMAIL:` sender key stable across display-name variations. */
    fun normalizeEmailKey(rawSender: String): String {
        val parsed = parse(rawSender)
        val stable = parsed.emailAddress.ifBlank { parsed.displayName }.trim().lowercase()
        return EmailChannelTag.encodeSender(stable)
    }
}
