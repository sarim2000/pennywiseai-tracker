package com.pennywiseai.tracker.presentation.add

import com.pennywiseai.parser.core.GenericTransactionExtractor
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/**
 * Reads a whole transaction out of shared text (a copied bank email or SMS) with the
 * same [GenericTransactionExtractor] that suggests unrecognised SMS. Email "label  value"
 * lines ("To  Merchant", "Transaction date  02-Dec-26") are folded into a sentence first,
 * so SMS parsing is untouched. Null when nothing is read (OTP, balance, plain note).
 */
object SharedTextTransaction {
    data class Draft(
        val amount: BigDecimal,
        val currency: String,
        val type: TransactionType,
        val merchant: String?,
        val dateTime: LocalDateTime?,
        val last4: String?,
        val reference: String?
    )

    private val LABEL = Regex("""^[ \t]*(to|from)(?:[ \t]{2,}|[ \t]*\r?\n[ \t]*)(\S.*?)[ \t]*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private val DATE_LABEL = Regex(
        """^[ \t]*(?:transaction[ \t]+)?date(?:[ \t]*:[ \t]*|[ \t]+|[ \t]*\r?\n[ \t]*)(\d{1,2}[-/ ](?:\d{1,2}|[A-Za-z]{3})[-/ ]\d{2,4})(?:,?[ \t]+(\d{1,2}:\d{2}(?::\d{2})?)(?:[ \t]*([AaPp])[Mm]\b)?)?""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
    )

    // An SMS states its date inside the sentence: "... on 01-Dec-26 ...".
    private val ON_DATE = Regex(
        """\bon[ \t]+(\d{1,2}[-/ ](?:\d{1,2}|[A-Za-z]{3})[-/ ]\d{2,4})(?:,?[ \t]+(?:at[ \t]+)?(\d{1,2}:\d{2}(?::\d{2})?)(?:[ \t]*([AaPp])[Mm]\b)?)?""",
        RegexOption.IGNORE_CASE
    )
    private val DATE_FORMATS = listOf("d-MMM-yy", "d-MMM-yyyy", "d MMM yyyy", "d MMM yy", "d/M/yyyy", "d-M-yyyy", "d/M/yy", "d-M-yy")
        .map { DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.ENGLISH) }

    // "RRN    100000000001", or "(UPI Ref: 100000000001)" inside a sentence. Letters too (a UTR), with
    // enough digits to be one. A plain "Ref" is read last, and an order's isn't the payment's.
    private const val AFTER_LABEL = """\b(?:[ \t]*(?:No|Number|ID)\b)?\.?[ \t]*[-:]?[ \t]*(?:\r?\n[ \t]*)?"""
    private val REFERENCES = listOf(
        Regex("""\b(?:RRN|UTR|UPI[ \t]+Ref)$AFTER_LABEL(?=[A-Z]*\d{6})([A-Z0-9]{8,})\b""", RegexOption.IGNORE_CASE),
        Regex("""(?<!\border[ \t]{1,8})\bRef(?:erence)?$AFTER_LABEL(?=[A-Z]*\d{5})([A-Z0-9]{8,})\b""", RegexOption.IGNORE_CASE)
    )

    // Mail apps line a copied email's columns up with one tab or no-break spaces: read either
    // as the gap between a label and its value, like two plain spaces.
    private val WIDE_SPACE = Regex("""[\t\u00A0\u2000-\u200A\u202F\u3000]""")

    fun read(shared: String): Draft? {
        val text = WIDE_SPACE.replace(shared, "  ")
        val folded = LABEL.replace(text) { "${it.groupValues[1].lowercase()} ${it.groupValues[2]}." }
        val t = GenericTransactionExtractor.extract("", folded)?.transaction ?: return null
        // A type the form has no entry for (a balance update) is not a transaction to add.
        val type = TransactionType.entries.firstOrNull { it.name == t.type.name } ?: return null
        return Draft(t.amount, t.currency, type, t.merchant, dateOf(text), t.accountLast4, REFERENCES.firstNotNullOfOrNull { it.find(text) }?.groupValues?.get(1))
    }

    private fun dateOf(text: String): LocalDateTime? {
        val m = DATE_LABEL.find(text) ?: ON_DATE.find(text) ?: return null
        val raw = m.groupValues[1]
        val date = DATE_FORMATS.firstNotNullOfOrNull { runCatching { LocalDate.parse(raw, it) }.getOrNull() } ?: return null
        val time = m.groupValues[2].takeIf { it.isNotEmpty() }
            ?.let { runCatching { LocalTime.parse(if (it.indexOf(':') == 1) "0$it" else it) }.getOrNull() }
            ?.let { t ->
                // "02:05 PM" is 14:05, "12:05 AM" is 00:05.
                when (m.groupValues[3].lowercase()) {
                    "p" -> if (t.hour < 12) t.plusHours(12) else t
                    "a" -> if (t.hour == 12) t.minusHours(12) else t
                    else -> t
                }
            }
        return date.atTime(time ?: LocalTime.MIDNIGHT)
    }
}
