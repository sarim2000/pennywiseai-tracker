package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for Axis Bank SMS messages
 */
class AxisBankParser : BaseIndianBankParser() {

    override fun getBankName() = "Axis Bank"

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        val parsed = super.parse(smsBody, sender, timestamp) ?: return null
        // The card's surplus paid out to the savings account: the user's own money moving,
        // already counted when it reached the card (as cashback or a payment), so not income.
        EXCESS_PAID_OUT.find(smsBody)?.let { m ->
            val card = extractLast4Digits(m.groupValues[2])
            return parsed.copy(
                amount = m.groupValues[1].replace(",", "").toBigDecimalOrNull() ?: return null,
                type = TransactionType.TRANSFER,
                merchant = "Credit Card Refund",
                accountLast4 = card,
                fromAccount = card,
                toAccount = extractLast4Digits(m.groupValues[3]),
                isFromCard = true
            )
        }
        if (parsed.type != TransactionType.CREDIT || parsed.amount <= BigDecimal.ZERO) return parsed
        val card = CARD_SPEND.find(smsBody)?.groupValues?.get(1) ?: OLDER_CARD_SPEND.find(smsBody)?.groupValues?.get(1)
        if (card == null || card != parsed.accountLast4) return parsed
        val available = labeledCardAvailability(smsBody, AVAILABLE_CREDIT_LABEL, "INR") ?: return parsed
        return parsed.copy(reportedAvailableCredit = available)
    }

    override fun canHandle(sender: String): Boolean {
        val normalizedSender = sender.uppercase()
        return normalizedSender.contains("AXIS BANK") ||
            normalizedSender.contains("AXISB") ||
            // DLT patterns (-S suffix for transactions, or legacy without suffix)
            normalizedSender.matches(DLT_SENDER) ||
            // Direct sender IDs
            normalizedSender == "AXIS"
    }

    /**
     * Foreign-currency card spend, in both Axis layouts (#888):
     * "Spent USD 100 Axis Bank Card no. XX0000 …" and the older
     * "Spent Card no. XX0000 USD 10 …". Group 1 = ISO code, 2 = amount.
     */
    private val foreignSpendPattern = Regex(
        """\bSpent\s+(?:Card\s+no\.\s*\S+\s+)?([A-Z]{3})\s+((?:[0-9,]+(?:\.\d{1,2})?|\.\d{1,2}))\b"""
    )

    private fun foreignSpend(message: String): MatchResult? =
        foreignSpendPattern.find(message)?.takeIf { it.groupValues[1] != "INR" }

    override fun transactionCurrency(message: String): String =
        foreignSpend(message)?.groupValues?.get(1) ?: getCurrency()

    // The card itself (balance, "Avl Limit: INR …") stays in INR.
    override fun accountCurrency(message: String): String? =
        if (foreignSpend(message) != null) getCurrency() else null

    override fun extractAmount(message: String): BigDecimal? {
        foreignSpend(message)?.let { match ->
            return match.groupValues[2].replace(",", "").toBigDecimalOrNull()
        }

        val inrDebitPattern = Regex(
            """INR\s+([0-9,]+(?:\.\d{2})?)\s+debited""",
            RegexOption.IGNORE_CASE
        )
        inrDebitPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        val inrCreditPattern = Regex(
            """INR\s+([0-9,]+(?:\.\d{2})?)\s+credited""",
            RegexOption.IGNORE_CASE
        )
        inrCreditPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        val paymentPattern = Regex(
            """Payment\s+of\s+INR\s+([0-9,]+(?:\.\d{2})?)""",
            RegexOption.IGNORE_CASE
        )
        paymentPattern.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "")
            return try {
                BigDecimal(amount)
            } catch (e: NumberFormatException) {
                null
            }
        }

        return super.extractAmount(message)
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // ATM withdrawal detection
        // Pattern: "debited from A/c no. XX589034 on AXIS BANK L" or similar
        val lowerMessage = message.lowercase()
        if (lowerMessage.contains("debited from a/c no.") &&
            lowerMessage.contains(" on axis bank")) {
            return "ATM"
        }

        // Also check for explicit ATM mentions
        if ((lowerMessage.contains("atm") || lowerMessage.contains("cash withdrawal")) &&
            lowerMessage.contains("debited")) {
            return "ATM"
        }

        // Debit card transaction pattern (Issue #120)
        // Pattern: "debited from A/c no. XXxxxxy on BURGRILL 04-12-2025 13:13:27 IST"
        // Extract merchant name between "on" and the date pattern
        val debitCardPattern = Regex(
            """debited from A/c no\. [^\s]+ on ([^0-9]+?)(?:\d{2}-\d{2}-\d{4})""",
            RegexOption.IGNORE_CASE
        )
        debitCardPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Credit card "Spent" transactions with merchant after "IST at"
        // Format 3: "Spent INR 623 using Axis Bank Credit Card no. XX1234 on 24-10-26 17:31:29 IST at SWIGGY FOOD. Avl limit:"
        val spentAtPattern = Regex(
            """\bIST\s+at\s+([^\n]+?)\.?\s*(?:\n|Avl\s+L(?:imit|mt)|$)""",
            RegexOption.IGNORE_CASE
        )
        spentAtPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Credit card "Spent" transactions with merchant on separate line
        // Format 1: "Spent INR 131\nAxis Bank Card no. XX0818\n05-10-25 09:43:27 IST\nSwiggy Limi\nAvl Limit:"
        // Format 2: "Spent\nCard no. XX7441\nINR 562\n01-09-25 12:04:18\nAVENUE SUPE\nAvl Lmt"
        val spentPatternWithIST = Regex(
            """Spent[\s\S]*?IST\s*\n\s*([^\n]+?)(?:\s*\n|\s*Avl Limit:|\s*Avl Lmt|\s*Not you?)""",
            RegexOption.IGNORE_CASE
        )
        spentPatternWithIST.find(message)?.let { match ->
            var merchant = match.groupValues[1].trim()

            // Clean up truncated merchant names by removing common truncation patterns
            merchant = merchant.replace(Regex("""\s+Limi$"""), "")  // "Swiggy Limi" -> "Swiggy"
            merchant = merchant.replace(Regex("""\s+Pay$"""), "")   // "Amazon Pay" -> "Amazon"
            merchant = merchant.replace(Regex("""\s+SUPE$"""), "")  // "AVENUE SUPE" -> "AVENUE"

            merchant = cleanMerchantName(merchant)
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        // Alternative pattern without IST (for formats that use different time formats)
        val spentPatternWithTime = Regex(
            """Spent[\s\S]*?\d{2}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\s*\n\s*([^\n]+?)(?:\s*\n|\s*Avl Limit:|\s*Avl Lmt|\s*Not you?)""",
            RegexOption.IGNORE_CASE
        )
        spentPatternWithTime.find(message)?.let { match ->
            var merchant = match.groupValues[1].trim()

            // Clean up truncated merchant names
            merchant = merchant.replace(Regex("""\s+Limi$"""), "")
            merchant = merchant.replace(Regex("""\s+Pay$"""), "")
            merchant = merchant.replace(Regex("""\s+SUPE$"""), "")

            merchant = cleanMerchantName(merchant)
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        val upiMerchantPattern = Regex(
            """UPI/[^/]+/[^/]+/([^\n]+?)(?:\s*Not you|\s*$)""",
            RegexOption.IGNORE_CASE
        )
        upiMerchantPattern.find(message)?.let { match ->
            val candidate = match.groupValues[1].trim()
            // Noun-form alerts are newly admitted by this pattern: their P2M
            // narration may carry same-line footer text, or a digit-bearing
            // code as the final segment. Clean only those — verb-form
            // extraction stays exactly as before.
            if (DEBIT_INR.containsMatchIn(message) || CREDIT_INR.containsMatchIn(message)) {
                val cleaned = candidate.split(NARRATION_TAIL, limit = 2)[0].trim().trimEnd('.', '-', '/')
                if (!cleaned.any { it.isDigit() }) {
                    val merchant = cleanMerchantName(cleaned)
                    if (isValidMerchantName(merchant)) {
                        return merchant
                    }
                }
            } else {
                val merchant = cleanMerchantName(candidate)
                if (isValidMerchantName(merchant)) {
                    return merchant
                }
            }
        }

        val upiPersonPattern = Regex(
            """UPI/P2A/[^/]+/([^\n]+?)(?:\s*Not you|\s*$)""",
            RegexOption.IGNORE_CASE
        )
        upiPersonPattern.find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) {
                return merchant
            }
        }

        val infoPattern = Regex(
            """Info\s*[-–]\s*([^.\n]+?)(?:\.\s*Chk|\s*$)""",
            RegexOption.IGNORE_CASE
        )
        infoPattern.find(message)?.let { match ->
            val info = match.groupValues[1].trim()
            return when {
                info.contains("SALARY", ignoreCase = true) -> "Salary"
                else -> cleanMerchantName(info)
            }
        }

        // "Your A/c has been debited towards Google Play for INR 15.00 on 21-08-25."
        Regex("""\bdebited\s+towards\s+(.+?)\s+for\s+(?:INR|Rs\.?)\s*[\d,]+(?:\.\d+)?\s+on\b""", RegexOption.IGNORE_CASE).find(message)?.let { match ->
            val merchant = cleanMerchantName(match.groupValues[1].trim())
            if (isValidMerchantName(merchant)) return merchant
        }

        // Fall back to base class patterns
        super.extractMerchant(message, sender)?.let { return it }

        // IMPS narration names no payee ("Ref: IMPS/P2A/RRN/..."): label it by
        // direction instead of leaving no merchant at all. Last, so a real
        // payee anywhere in the message still wins.
        // Operation codes are alphanumeric: P2A (person to account), P2M, ...
        if (Regex("""\bIMPS[/-][A-Z0-9]{3}[/-]""", RegexOption.IGNORE_CASE).containsMatchIn(message)) {
            // Same direction the row is typed with, so "received"/"deposited" count too.
            val incoming = extractTransactionType(message) == TransactionType.INCOME
            return if (incoming) "IMPS Credit" else "IMPS Debit"
        }

        // Last of all: a payment-rail narration names the merchant as its
        // last segment — "INB/<ref>/<merchant>", "UPI/P2M/<ref>/<merchant>",
        // "NEFT/<ref>/<merchant>". Only reached when nothing above named a
        // payee (the IMPS direction label above also wins first), so every
        // existing extraction is untouched. Footer or instruction text
        // sharing the narration line is cut off.
        for (match in NARRATION.findAll(message)) {
            // Cut same-line footer text first: it may itself contain a slash
            // ("Avl Bal INR 10000/-"), which would otherwise become the last
            // segment instead of the merchant.
            val rest = match.groupValues[1].split(NARRATION_TAIL, limit = 2)[0]
            val segments = rest.split('/')
            if (segments.size < 2) continue
            val narration = segments.last().trim().trimEnd('.', '-', '/')
            // A segment carrying digits is a reference code ("XYZ789"), not a
            // name — leave those unlabelled rather than invent a payee. Check
            // before cleanup: cleanMerchantName drops a trailing "(54)",
            // which must not launder "Studio (54)" into a digit-free name.
            if (narration.any { it.isDigit() }) continue
            val merchant = cleanMerchantName(narration)
            if (isValidMerchantName(merchant)) return merchant
        }
        return null
    }

    override fun extractAccountLast4(message: String): String? {
        super.extractAccountLast4(message)?.let { return it }
        // Pattern 1: "A/c no. XXNNNN" or "A/c no. XXxxxxy"
        val acNoPattern = Regex(
            """A/c\s+no\.\s+([X*xX\d]+)""",
            RegexOption.IGNORE_CASE
        )
        acNoPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 2: "Card no. XXNNNN"
        val cardNoPattern = Regex(
            """Card\s+no\.\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        cardNoPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        // Pattern 3: "Credit Card XXNNNN"
        val creditCardPattern = Regex(
            """Credit\s+Card\s+([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        creditCardPattern.find(message)?.let { match ->
            return extractLast4Digits(match.groupValues[1])
        }

        return null
    }

    override fun extractReference(message: String): String? {
        val upiRefPattern = Regex(
            """UPI/[^/]+/([0-9]+)""",
            RegexOption.IGNORE_CASE
        )
        upiRefPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // IMPS RRN: "Ref: IMPS/P2A/510048508040/..." (operation codes can hold digits).
        val impsRefPattern = Regex("""IMPS/[A-Z0-9]{3}/(\d{6,})""", RegexOption.IGNORE_CASE)
        impsRefPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        // Rail narrations also carry the reference: "INB/123456789/<merchant>"
        // and "NEFT/<ref>/<merchant>" / "NEFT/<op>/<ref>/<merchant>". The UPI
        // pattern above already captures the ref segment for UPI narrations.
        val inbRefPattern = Regex("""\bINB/([0-9]+)/""", RegexOption.IGNORE_CASE)
        inbRefPattern.find(message)?.let { match ->
            return match.groupValues[1]
        }

        val neftRefPattern = Regex("""\bNEFT/(?:[A-Z0-9]{2,4}/)?([A-Z0-9]{6,40})/""", RegexOption.IGNORE_CASE)
        neftRefPattern.find(message)?.groupValues?.get(1)
            ?.takeIf { ref -> ref.count { it.isDigit() } >= 6 }
            ?.let { return it }

        return super.extractReference(message)
    }

    override fun isTransactionMessage(message: String): Boolean {
        val lowerMessage = message.lowercase()

        // Skip Axis-specific payment confirmation messages (payment TO card, not spending)
        if (lowerMessage.contains("payment") &&
            lowerMessage.contains("has been received") &&
            lowerMessage.contains("towards your axis bank")
        ) {
            return false
        }

        // "Your ... Credit Card no. XX has a credit balance of INR 10/-. The amount will be
        // credited to your Savings Account if not used within 7 days.": nothing has moved yet.
        if (lowerMessage.contains("has a credit balance of") && lowerMessage.contains("will be credited to")) {
            return false
        }

        // OTPs, payment reminders, and similar noise stay out even when the
        // noun form appears in them.
        if (isNonTransactionMessage(message)) return false

        // "Debit INR 500.00 Axis Bank A/c …" / "Credit INR …" states the direction
        // with a noun, so the base checks (which look for "debited"/"credited") miss it.
        if (DEBIT_INR.containsMatchIn(message) || CREDIT_INR.containsMatchIn(message)) {
            // Explicit failure/decline notices move no money. Scoped to the
            // noun shortcut: verb-form alerts keep their existing handling.
            if (lowerMessage.contains("failed") ||
                lowerMessage.contains("declined") ||
                lowerMessage.contains("insufficient funds") ||
                lowerMessage.contains("insufficient balance")
            ) {
                return false
            }
            return true
        }

        // Base class handles common payment reminders and other non-transaction messages
        return super.isTransactionMessage(message)
    }

    override fun extractTransactionType(message: String): TransactionType? {
        val lowerMessage = message.lowercase()

        // Credit card transactions: if message contains "Avl Limit" or "Avl Lmt", it's a credit card
        if (lowerMessage.contains("avl limit") || lowerMessage.contains("avl lmt")) {
            return TransactionType.CREDIT
        }

        // Explicit credit card mention
        if ((lowerMessage.contains("credit card") || lowerMessage.contains(" cc ")) &&
            (lowerMessage.contains("debited") || lowerMessage.contains("spent"))
        ) {
            return TransactionType.CREDIT
        }

        // A noun-form credit is money into the account — income even when a
        // broker paid it out, mirroring the base class's credited/deposited
        // exemption that the noun form slips past.
        if (CREDIT_INR.containsMatchIn(message)) return TransactionType.INCOME

        // Keep the base precedence for SIP/broker debits before the noun-form shortcut.
        if (isInvestmentTransaction(lowerMessage)) return TransactionType.INVESTMENT

        // The noun-form debit the base checks miss: "Debit INR 500".
        if (DEBIT_INR.containsMatchIn(message)) return TransactionType.EXPENSE

        // Fall back to base class for standard checks
        return super.extractTransactionType(message)
    }

    override fun extractAvailableLimit(message: String): BigDecimal? {
        // Axis Bank specific patterns using "INR" instead of "Rs"
        val axisCreditLimitPatterns = listOf(
            // "Avl Limit: INR 217162.72"
            Regex("""Avl\s+Limit:?\s*INR\s+([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Avl Lmt INR 4632.87"
            Regex("""Avl\s+Lmt\s+INR\s+([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE),
            // "Available limit INR 111,111.89"
            Regex("""Available\s+limit:?\s*INR\s+([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
        )

        for (pattern in axisCreditLimitPatterns) {
            pattern.find(message)?.let { match ->
                val limitStr = match.groupValues[1].replace(",", "")
                return try {
                    BigDecimal(limitStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        // Fall back to base class patterns (for Rs-based formats)
        return super.extractAvailableLimit(message)
    }

    private companion object {
        const val SPEND_AMOUNT = """(?:[0-9,]+(?:\.\d{1,2})?|\.\d{1,2})"""
        val CARD_SPEND = Regex(
            """^\s*Spent\s+[A-Z]{3}\s+$SPEND_AMOUNT\s+(?:using\s+)?Axis\s+Bank\s+(?:Credit\s+)?Card\s+no\.\s*[X*]*([0-9]{4})(?!\d)""",
            RegexOption.IGNORE_CASE
        )
        val OLDER_CARD_SPEND = Regex(
            """^\s*Spent\s+Card\s+no\.\s*[X*]*([0-9]{4})(?!\d)\s+[A-Z]{3}\s+$SPEND_AMOUNT(?=\s|$)""",
            RegexOption.IGNORE_CASE
        )
        // "Excess amount of INR 25/- on your Axis Bank Credit Card no. XX1234 has been credited to A/c no. XX5678."
        val EXCESS_PAID_OUT = Regex(
            """\bExcess\s+amount\s+of\s+INR\s+([0-9,]+(?:\.\d{1,2})?)(?:/-)?\s+on\s+your\s+Axis\s+Bank\s+Credit\s+Card\s+no\.\s*([X*\d]+)\s+""" +
                """has\s+been\s+credited\s+to\s+(?:your\s+)?A/c\s+no\.\s*([X*\d]+)""",
            RegexOption.IGNORE_CASE
        )
        val AVAILABLE_CREDIT_LABEL = Regex("""\b(?:Avl\s+(?:Limit|Lmt)|Available\s+Limit)\b\s*:?""", RegexOption.IGNORE_CASE)
        val DLT_SENDER = Regex("^[A-Z]{2}-AXIS(?:-S)?$")
        // "Debit INR 500.00 Axis Bank A/c …" and "Credit INR …" (the noun form).
        val DEBIT_INR = Regex("""\bDebit\s+INR\s+[0-9]""", RegexOption.IGNORE_CASE)
        val CREDIT_INR = Regex("""\bCredit\s+INR\s+[0-9]""", RegexOption.IGNORE_CASE)
        // Payment-rail narration, merchant as the last segment:
        // "INB/123456789/Test Merchant", "UPI/P2M/<ref>/<merchant>".
        // The capture stops at the line end; segments are split afterwards.
        val NARRATION = Regex("""\b(?:INB|UPI|NEFT|IMPS)/([^\n]+)""", RegexOption.IGNORE_CASE)
        // Footer/instruction text that may share the narration line.
        val NARRATION_TAIL = Regex(
            """\s+(?:WhatsApp\b|Not\s+You\b|SMS\s+BLOCK\w*|BAL\s+to\b|Avl\s+(?:Bal|Limit|Lmt)\b)""",
            RegexOption.IGNORE_CASE
        )
    }
}
