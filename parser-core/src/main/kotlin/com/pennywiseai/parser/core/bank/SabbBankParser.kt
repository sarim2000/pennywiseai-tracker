package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for SABB - Saudi Awwal Bank (Saudi Arabia) SMS messages.
 *
 * Handles Arabic transaction formats such as:
 *   شراء عبر نقاط البيع                    (POS purchase, e.g. Samsung Pay)
 *   شراء إنترنت                            (Online / internet purchase)
 *   حوالة صادرة مقبولة                     (Outgoing transfer)
 *   إيداع حوالة واردة                      (Incoming deposit / transfer)
 *   حوالة راتب                             (Salary transfer / credit)
 *
 * Common fields:
 *   بطاقة: ***1234;mada(Samsung Pay)       Card with last 4
 *   مبلغ: SAR 56.00  /  مبلغ: 126.28 SAR   Amount (either order)
 *   لدى: MERCHANT                          Purchase merchant
 *   من: SENDER / **NNNN                    From (sender for incoming, own a/c for outgoing)
 *   إلى: RECIPIENT / **NNNN                To (recipient for outgoing, own a/c for incoming)
 *   رسوم: SAR 0.57                         Fees on outgoing transfers
 *   في: 2026-05-06 20:02:46                Timestamp
 *
 * English purchases come on one line or as "Key: value" lines:
 *   PoS Purchase
 *   SAB mada(Google Pay) Card (1234) from (***999) was used at MERCHANT for SAR 47.00 on ...
 *
 *   Online Purchase / PoS International Purchase
 *   By: ***1234;mada
 *   At: MERCHANT
 *   Amount: SAR 75.00
 *
 * English transfers use the same fields as the Arabic ones ("From:", "To:", "Amount:", "Fees:")
 * under "Funds Transfer Accepted (sarie)" (out) or "Fund Transfer Credited (sarie)" (in).
 *
 * English cash withdrawal:
 *   ATM Withdrawal
 *   Account (***123) was debited with SAR 80.00 by (1234) on 2026-12-20 12:14:09 at JIDDAH
 *
 * Sender example: SAB
 */
class SabbBankParser : BankParser() {

    override fun getBankName() = "SABB"

    override fun getCurrency() = "SAR"

    override fun canHandle(sender: String): Boolean {
        val normalized = sender.uppercase().replace(SENDER_SEPARATOR, "")
        // Match sender variants like "SAB", "SABB", "SAB-Bank", "JD-SAB-S".
        // Avoid catching banks with "SAB" as a sub-token only when there is
        // additional bank-identifying context.
        if (normalized == "SAB" || normalized == "SABB") return true
        if (normalized.contains("SABBANK") || normalized.contains("SABB")) return true
        // DLT-style headers e.g. "JD-SAB-S", "VK-SAB-T"
        if (SAB_TOKEN.containsMatchIn(sender.uppercase())) return true
        // Arabic name for SABB / Saudi Awwal Bank
        if (sender.contains("ساب") || sender.contains("الأول")) return true
        return false
    }

    override fun extractAmount(message: String): BigDecimal? {
        // Pattern 1: "مبلغ: SAR 56.00"
        val amountSarFirst = Regex(
            """مبلغ\s*:?\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        amountSarFirst.find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        // Pattern 2: "مبلغ: 126.28 SAR"
        val amountSarLast = Regex(
            """مبلغ\s*:?\s*([0-9,]+(?:\.\d{1,2})?)\s*SAR""",
            RegexOption.IGNORE_CASE
        )
        amountSarLast.find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        // Pattern 3: fallback "SAR 123.45"
        val looseSar = Regex(
            """(?<![A-Za-z])SAR\s+([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        looseSar.find(message)?.let { return parseSarAmount(it.groupValues[1]) }

        return null
    }

    private fun parseSarAmount(raw: String): BigDecimal? {
        val cleaned = raw.replace(",", "")
        return try {
            BigDecimal(cleaned)
        } catch (e: NumberFormatException) {
            null
        }
    }

    override fun extractTransactionType(message: String): TransactionType? {
        return when {
            // The English title decides first: a name in the message can hold an Arabic keyword ("شركة سداد").
            ENGLISH_TRANSFER_IN.containsMatchIn(message) -> TransactionType.INCOME
            ENGLISH_PURCHASE.containsMatchIn(message) ||
                ENGLISH_TRANSFER_OUT.containsMatchIn(message) ||
                ENGLISH_ATM.containsMatchIn(message) -> TransactionType.EXPENSE

            // Incoming / deposit first so it wins over generic "حوالة"
            message.contains("حوالة راتب") -> TransactionType.INCOME   // salary credit
            message.contains("إيداع") -> TransactionType.INCOME
            message.contains("واردة") -> TransactionType.INCOME

            message.contains("صادرة") -> TransactionType.EXPENSE
            message.contains("شراء") -> TransactionType.EXPENSE
            message.contains("سحب") -> TransactionType.EXPENSE
            message.contains("خصم") -> TransactionType.EXPENSE
            message.contains("سداد") -> TransactionType.EXPENSE
            else -> null
        }
    }

    override fun extractMerchant(message: String, sender: String): String? {
        // Salary credit (حوالة راتب) has no merchant line; label it as "Salary".
        if (message.contains("حوالة راتب")) {
            return "Salary"
        }

        val isIncoming = message.contains("إيداع") || message.contains("واردة")
        val isOutgoingTransfer = message.contains("صادرة")

        // Purchases use "لدى:" (at / with) for the merchant.
        val ladaPattern = Regex("""لدى\s*:?\s*([^\n]+?)(?:\n|في\s*:|$)""")
        ladaPattern.find(message)?.let { match ->
            cleanSabbMerchant(match.groupValues[1])?.let { return it }
        }

        if (ENGLISH_PURCHASE.containsMatchIn(message)) {
            ENGLISH_MERCHANT.firstNotNullOfOrNull { it.find(message) }?.let { match ->
                cleanSabbMerchant(match.groupValues[1])?.let { return it }
            }
        }

        if (ENGLISH_ATM.containsMatchIn(message)) return "ATM Withdrawal"

        val englishParty = when {
            ENGLISH_TRANSFER_OUT.containsMatchIn(message) -> ENGLISH_TO
            ENGLISH_TRANSFER_IN.containsMatchIn(message) -> ENGLISH_FROM
            else -> null
        }
        englishParty?.find(message)?.let { return cleanSabbMerchant(it.groupValues[1]) }

        // Outgoing transfer: recipient is on "إلى:" line (Arabic "to").
        if (isOutgoingTransfer) {
            val toPattern = Regex("""إلى\s*:?\s*([^\n]+?)(?:\n|في\s*:|$)""")
            toPattern.find(message)?.let { match ->
                cleanSabbMerchant(match.groupValues[1])?.let { return it }
            }
        }

        // Incoming transfer: sender is on "من:" line.
        if (isIncoming) {
            val fromPattern = Regex("""من\s*:?\s*([^\n]+?)(?:\n|في\s*:|$)""")
            fromPattern.find(message)?.let { match ->
                cleanSabbMerchant(match.groupValues[1])?.let { return it }
            }
        }

        return null
    }

    /**
     * Cleans a captured field: trims, removes trailing masking chars (× and *),
     * runs base cleaning, and validates the result. Returns null if invalid
     * (e.g. purely masked account such as "**9999").
     */
    private fun cleanSabbMerchant(raw: String): String? {
        var value = raw.trim()
        // Strip trailing masking symbols and whitespace.
        value = value.trimEnd('×', '*', ' ', '\t')
        // Reject if what remains is just digits / mask chars (account number).
        if (value.isBlank()) return null
        if (value.all { it == '*' || it == '×' || it.isDigit() || it.isWhitespace() }) return null
        val cleaned = cleanMerchantName(value)
        return if (isValidMerchantName(cleaned)) cleaned else null
    }

    override fun extractAccountLast4(message: String): String? {
        // "بطاقة: ***1234;..." (card with last 4)
        val cardPattern = Regex("""بطاقة\s*:?\s*\*+\s*(\d{3,4})""")
        cardPattern.find(message)?.let { return extractLast4Digits(it.groupValues[1]) }

        ENGLISH_CARD.firstNotNullOfOrNull { it.find(message) }
            ?.let { return extractLast4Digits(it.groupValues[1]) }

        val englishAccount = when {
            ENGLISH_TRANSFER_OUT.containsMatchIn(message) -> ENGLISH_FROM
            ENGLISH_TRANSFER_IN.containsMatchIn(message) -> ENGLISH_TO
            ENGLISH_ATM.containsMatchIn(message) -> ENGLISH_ATM_ACCOUNT
            else -> null
        }
        if (englishAccount != null) {
            return englishAccount.find(message)?.let { ACCOUNT_TAIL.find(it.groupValues[1].trim()) }?.value
        }

        // For transfers, own account often appears as "من: **9999" (outgoing)
        // or "إلى: **9999" (incoming). Capture those too.
        val ownAccountPatterns = listOf(
            Regex("""من\s*:?\s*\*+\s*(\d{3,4})"""),
            Regex("""إلى\s*:?\s*\*+\s*(\d{3,4})""")
        )
        for (pattern in ownAccountPatterns) {
            pattern.find(message)?.let { return extractLast4Digits(it.groupValues[1]) }
        }

        return super.extractAccountLast4(message)
    }

    override fun extractBalance(message: String): BigDecimal? {
        // "الرصيد: SAR 1234.56" or "الرصيد المتاح: SAR 1234.56"
        val balancePattern = Regex(
            """الرصيد(?:\s*المتاح)?\s*:?\s*SAR\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        balancePattern.find(message)?.let { return parseSarAmount(it.groupValues[1]) }
        return null
    }

    override fun detectIsCard(message: String): Boolean {
        if (ENGLISH_PURCHASE.containsMatchIn(message) ||
            message.contains("بطاقة") ||           // card
            message.contains("مدى") ||             // Mada
            message.contains("نقاط البيع") ||      // POS in Arabic
            message.contains("SamsungPay", ignoreCase = true) ||
            message.contains("Samsung Pay", ignoreCase = true) ||
            message.contains("ApplePay", ignoreCase = true) ||
            message.contains("Apple Pay", ignoreCase = true)
        ) {
            return true
        }
        return super.detectIsCard(message)
    }

    override fun isTransactionMessage(message: String): Boolean {
        if (message.contains("رمز") || OTP.containsMatchIn(message) ||
            message.contains("كلمة المرور")
        ) {
            return false
        }

        val keywords = listOf(
            "شراء",      // purchase
            "سحب",       // withdrawal
            "حوالة",     // transfer
            "إيداع",     // deposit
            "خصم",       // deduction
            "سداد",      // bill payment
            "SAR"
        )
        return keywords.any { message.contains(it) }
    }

    private companion object {
        val SAB_TOKEN = Regex("""(?:^|[^A-Z])SAB(?:[^A-Z]|$)""")
        val SENDER_SEPARATOR = Regex("[\\s\\-_]")

        // A whole word: "HOTPOT" is a restaurant, not a one-time code.
        val OTP = Regex("""\bOTP\b|\bverification code\b|\bone[- ]time pass""", RegexOption.IGNORE_CASE)

        // The title is the whole first line, so "PoS Purchase Refund" or "... Declined" stays out.
        val ENGLISH_PURCHASE = Regex(
            """^\s*(?:PoS|Online)(?:\s+International)?\s+Purchase[ \t\r]*\n""",
            RegexOption.IGNORE_CASE
        )
        val ENGLISH_TRANSFER_OUT = Regex(
            """^\s*Funds?\s+Transfer\s+Accepted[ \t]*(?:\([^)\n]*\))?[ \t\r]*\n""",
            RegexOption.IGNORE_CASE
        )
        val ENGLISH_TRANSFER_IN = Regex(
            """^\s*Funds?\s+Transfer\s+Credited[ \t]*(?:\([^)\n]*\))?[ \t\r]*\n""",
            RegexOption.IGNORE_CASE
        )
        val ENGLISH_ATM = Regex("""^\s*ATM\s+Withdrawal[ \t\r]*\n""", RegexOption.IGNORE_CASE)
        val ENGLISH_FROM = Regex("""\n[ \t]*From[ \t]*:[ \t]*([^\n]+)""", RegexOption.IGNORE_CASE)
        val ENGLISH_TO = Regex("""\n[ \t]*To[ \t]*:[ \t]*([^\n]+)""", RegexOption.IGNORE_CASE)
        val ENGLISH_ATM_ACCOUNT = Regex("""\bAccount\s*\(([^)\n]*)\)\s+was\s+debited""", RegexOption.IGNORE_CASE)

        /** The visible end of a masked account ("**9999", "***999"). */
        val ACCOUNT_TAIL = Regex("""[0-9]{3,4}$""")
        val ENGLISH_MERCHANT = listOf(
            Regex("""\bwas used at\s+(.+?)\s+for\s+SAR\s*[0-9]""", RegexOption.IGNORE_CASE),
            Regex("""\n[ \t]*At[ \t]*:[ \t]*([^\n]+)""", RegexOption.IGNORE_CASE)
        )
        val ENGLISH_CARD = listOf(
            Regex("""\bCard\s*\(\**([0-9]{3,4})\)""", RegexOption.IGNORE_CASE),
            Regex("""\n[ \t]*By[ \t]*:[ \t]*\*+([0-9]{3,4})""", RegexOption.IGNORE_CASE)
        )
    }
}
