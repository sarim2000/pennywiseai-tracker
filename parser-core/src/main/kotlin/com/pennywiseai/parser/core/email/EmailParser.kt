package com.pennywiseai.parser.core.email

import com.pennywiseai.parser.core.CompiledPatterns
import com.pennywiseai.parser.core.Constants
import com.pennywiseai.parser.core.InvestmentDetector
import com.pennywiseai.parser.core.ParsedTransaction
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import java.math.BigDecimal

/**
 * Contract for bank-specific email transaction parsers.
 *
 * Developers can add support for a new bank by implementing [EmailParser] (or extending
 * [BaseEmailParser]) and registering it in [EmailParserRegistry].
 */
interface EmailParser {

    /**
     * Mandatory human-readable bank display name (matches SMS [com.pennywiseai.parser.core.bank.BankParser.getBankName]
     * when applicable). Every parser implementation must return a clear bank name; the UI dynamically numbers
     * and displays every registered parser's bank name on the Email Sync screen.
     */
    fun getBankName(): String

    /**
     * Sender addresses, domains, or tokens used by server-side mail queries (Gmail `from:`,
     * IMAP `SEARCH FROM`) so sync/rescan fetches only emails from supported bank senders.
     */
    fun getSupportedSenderFilters(): List<String> = emptyList()

    /** Human-readable alert types parsed by this bank email parser (shown in Settings UI). */
    fun getSupportedAlertTypes(): List<String> = emptyList()

    /**
     * Returns true if this parser handles emails from [sender] (or, when [sender] is blank in
     * manual paste inputs, when [subject] hints at a known alert format for this bank).
     */
    fun canHandle(sender: String, subject: String): Boolean

    /** Parses a single email into a [ParsedTransaction], or returns null for non-transaction alerts. */
    fun parse(
        subject: String,
        body: String,
        sender: String,
        timestamp: Long
    ): ParsedTransaction?

    /** Extended parse returning normalized body text and body date precision metadata. */
    fun parseDetailed(
        subject: String,
        body: String,
        sender: String,
        timestamp: Long
    ): EmailParseResult {
        val extracted = EmailTextExtractor.extract(
            rawInput = body,
            fallbackSender = sender,
            fallbackSubject = subject,
            fallbackTimestamp = timestamp
        )
        val parsed = parse(
            subject = extracted.subject,
            body = extracted.plainText,
            sender = extracted.sender,
            timestamp = extracted.receivedAtMillis
        )
        return EmailParseResult(
            transaction = parsed,
            parserBankName = if (parsed != null) getBankName() else null,
            normalizedText = extracted.plainText,
            usedBodyDateOnly = false
        )
    }
}

/**
 * Convenience base class providing shared amount parsing, merchant cleanup, and KMP-safe
 * body date/time resolution for bank email parsers.
 */
abstract class BaseEmailParser : EmailParser {

    protected companion object {
        private val MONTHS = mapOf(
            "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
            "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
            "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12
        )

        private val TRAILING_PUNCTUATION = Regex("""[\s.,;:]+$""")
        private val MULTI_SPACE = Regex("""\s+""")
        private val ONE_TIME_PASSWORD = Regex("""one[-\s]?time\s+password""", RegexOption.IGNORE_CASE)
        private val FUTURE_DEBIT_VERB = Regex("""\b(will\s+be\s+(?:auto[- ]?)?debited|mandate\s+set\s+for)\b""", RegexOption.IGNORE_CASE)
        private val COMPLETED_DEBIT_VERB = Regex("""\b(debited|deducted|spent|charged|withdrawn|paid)\b""", RegexOption.IGNORE_CASE)
        private val CURRENCY_PATTERN = Regex("""(?:Rs\.?|INR|₹)""")
        private val CREDIT_LIMIT_PATTERNS = listOf(
            Regex("""Available\s+(?:Credit\s+)?Limit:?\s*(?:Rs\.?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            Regex("""Avl\s+Lmt:?\s*(?:Rs\.?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            Regex("""Avail\s+Limit:?\s*(?:Rs\.?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
        )
        private val BLOCK_INSTRUCTION_PREFIXES = listOf(
            "BLOCK UPI", "BLOCK CARD", "BLOCK ACT", "BLOCK A/C", "BLOCK ACCOUNT", "TO BLOCK", "UPIBLOCK"
        )
        private val COMMON_NOISE_WORDS = setOf(
            "USING", "VIA", "THROUGH", "BY", "WITH", "FOR", "TO", "FROM", "AT", "THE",
            "BLOCK", "BLOCK UPI", "UPIBLOCK", "BLOCK ACT", "BLOCK CARD", "BLOCK A/C", "BLOCK ACCOUNT"
        )
    }

    override fun parse(
        subject: String,
        body: String,
        sender: String,
        timestamp: Long
    ): ParsedTransaction? = parseDetailed(subject, body, sender, timestamp).transaction

    protected fun parseAmount(rawAmount: String): BigDecimal? {
        val cleaned = rawAmount.replace(",", "").trim()
        return runCatching { BigDecimal(cleaned) }.getOrNull()?.takeIf { it > BigDecimal.ZERO }
    }

    protected fun isInvestmentTransaction(vararg textParts: String?): Boolean =
        InvestmentDetector.isInvestmentText(*textParts)

    /**
     * Filters out non-transaction emails (OTPs, promos, payment requests, ASBA/IPO blocks,
     * future auto-debit intimations, bill due reminders, and e-mandate setup notices),
     * matching [com.pennywiseai.parser.core.bank.BankParser.isNonTransactionMessage].
     */
    protected open fun isNonTransactionMessage(subject: String, text: String): Boolean {
        val lower = "$subject $text".lowercase()

        if (lower.contains("otp") ||
            ONE_TIME_PASSWORD.containsMatchIn(lower) ||
            lower.contains("verification code")
        ) {
            return true
        }

        if ((lower.contains("pre-approved") || lower.contains("offer") || lower.contains("discount")) &&
            !COMPLETED_DEBIT_VERB.containsMatchIn(lower)
        ) {
            return true
        }

        if (lower.contains("has requested") ||
            lower.contains("payment request") ||
            lower.contains("collect request") ||
            lower.contains("requesting payment") ||
            lower.contains("ignore if already paid") ||
            lower.contains("ignore if paid")
        ) {
            return true
        }

        if (lower.contains("asba") || lower.contains("is blocked in your")) {
            return true
        }

        if (FUTURE_DEBIT_VERB.containsMatchIn(lower) ||
            (lower.contains("upcoming") && lower.contains("mandate")) ||
            lower.contains("e-mandate") && lower.contains("successfully created") ||
            lower.contains("mandate") && lower.contains("successfully created") ||
            (lower.contains("nach mandate") && lower.contains("for processing"))
        ) {
            return true
        }

        if ((lower.contains("due on") || lower.contains("is due") || lower.contains("min amount due") ||
                lower.contains("minimum amount due") || lower.contains("is overdue") || lower.contains("bill alert")) &&
            !COMPLETED_DEBIT_VERB.containsMatchIn(lower)
        ) {
            return true
        }

        return false
    }

    protected fun cleanMerchant(raw: String): String {
        return raw
            .replace(CompiledPatterns.Cleaning.TRAILING_PARENTHESES, "")
            .replace(CompiledPatterns.Cleaning.REF_NUMBER_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.DATE_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.UPI_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.TIME_SUFFIX, "")
            .replace(CompiledPatterns.Cleaning.TRAILING_DASH, "")
            .replace(CompiledPatterns.Cleaning.PVT_LTD, "")
            .replace(CompiledPatterns.Cleaning.LTD, "")
            .replace(MULTI_SPACE, " ")
            .replace(TRAILING_PUNCTUATION, "")
            .trim()
    }

    protected open fun isValidMerchantName(name: String): Boolean {
        val upper = name.uppercase().trim()
        val isBlockInstruction = upper in COMMON_NOISE_WORDS ||
            BLOCK_INSTRUCTION_PREFIXES.any { upper.startsWith(it) }
        return name.length >= Constants.Parsing.MIN_MERCHANT_NAME_LENGTH &&
            name.any { it.isLetter() } &&
            !isBlockInstruction &&
            !name.all { it.isDigit() }
    }

    protected open fun extractBalance(text: String): BigDecimal? {
        for (pattern in CompiledPatterns.Balance.ALL_PATTERNS) {
            pattern.find(text)?.let { match ->
                val value = match.groupValues[1].replace(",", "")
                return runCatching { BigDecimal(value) }.getOrNull()
            }
        }
        return null
    }

    protected open fun extractAvailableLimit(text: String): BigDecimal? {
        for (pattern in CREDIT_LIMIT_PATTERNS) {
            pattern.find(text)?.let { match ->
                val value = match.groupValues[1].replace(",", "")
                return runCatching { BigDecimal(value) }.getOrNull()
            }
        }
        return null
    }

    /**
     * Resolves an exact timestamp, prioritizing [arrivalTimestamp] when valid (`> 0L`) and only
     * falling back to the body's explicit date/time as a last resort when arrival time is missing.
     */
    protected fun parseBodyDateTime(
        day: Int,
        month: Int,
        year: Int,
        hour: Int,
        minute: Int,
        second: Int,
        arrivalTimestamp: Long = 0L,
        timeZone: TimeZone = TimeZone.currentSystemDefault()
    ): Long? {
        if (arrivalTimestamp > 0L) return arrivalTimestamp
        return runCatching {
            val fullYear = normalizeYear(year)
            LocalDateTime(fullYear, month, day, hour, minute, second)
                .toInstant(timeZone)
                .toEpochMilliseconds()
        }.getOrNull()
    }

    /**
     * Resolves a transaction timestamp from a date-only body string (e.g. `03-12-23`, `16-Nov-2026`).
     * Always prioritizes [fallbackTimestamp] (the email's arrival timestamp) whenever available;
     * falls back to `12:00:00` local time on the body date only as a last resort when arrival time
     * is missing or unparsable (`<= 0L`).
     */
    protected fun parseBodyDateOnly(
        day: Int,
        month: Int,
        year: Int,
        fallbackTimestamp: Long,
        timeZone: TimeZone = TimeZone.currentSystemDefault()
    ): Long? {
        if (fallbackTimestamp > 0L) return fallbackTimestamp
        return runCatching {
            val fullYear = normalizeYear(year)
            LocalDateTime(fullYear, month, day, 12, 0, 0)
                .toInstant(timeZone)
                .toEpochMilliseconds()
        }.getOrNull()
    }

    protected fun parseMonthName(monthAbbrev: String): Int? =
        MONTHS[monthAbbrev.trim().lowercase().take(3)]

    private fun normalizeYear(year: Int): Int =
        if (year in 0..99) 2000 + year else year
}
