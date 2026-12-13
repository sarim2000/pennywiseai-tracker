package com.pennywiseai.parser.core.email

import com.pennywiseai.parser.core.ParsedTransaction

/**
 * Normalized text and metadata extracted from a raw `.eml`, MIME message, or HTML body.
 */
data class ExtractedEmailContent(
    val sender: String,
    val subject: String,
    val plainText: String,
    val receivedAtMillis: Long
)

/**
 * Detailed outcome returned by [EmailParserFactory.parseEmailDetailed] and [EmailParser.parseDetailed].
 *
 * @property transaction The parsed transaction, or null if the email is not a supported transaction alert.
 * @property parserBankName Canonical bank name of the matching [EmailParser], if any.
 * @property normalizedText Extracted, HTML-stripped, whitespace-normalized body text.
 * @property usedBodyDateOnly True when the email body specified a calendar date without a time component
 * (used by cross-channel deduplication to apply a full-day matching window).
 */
data class EmailParseResult(
    val transaction: ParsedTransaction?,
    val parserBankName: String? = null,
    val normalizedText: String,
    val usedBodyDateOnly: Boolean = false
)
