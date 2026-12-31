package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.CompiledPatterns
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Base abstract class for UAE bank parsers.
 * Handles common patterns across UAE banks (AED currency, specific transaction types, etc.).
 */
abstract class UAEBankParser : BankParser() {

    /**
     * Checks if the message contains a credit/debit card purchase pattern.
     * Common across UAE banks.
     */
    protected open fun containsCardPurchase(message: String): Boolean {
        return message.contains("Credit Card Purchase", ignoreCase = true) ||
            message.contains("Debit Card Purchase", ignoreCase = true)
    }

    override fun parse(smsBody: String, sender: String, timestamp: Long): ParsedTransaction? {
        val transaction = super.parse(smsBody, sender, timestamp) ?: return null
        val extractedCurrency = extractCurrency(smsBody)
        return if (extractedCurrency != null) {
            transaction.copy(currency = extractedCurrency)
        } else {
            transaction
        }
    }

    override fun extractCurrency(message: String): String? {
        for (pattern in CURRENCY_PATTERNS) {
            val found = pattern.find(message)
            if (found != null) {
                // Every pattern has exactly one group: the currency code
                val upperVal = found.groupValues[1].uppercase()
                if (upperVal.length == 3 &&
                    upperVal.all { it.isLetter() } &&
                    !isMonthAbbreviation(upperVal)) {
                    return upperVal
                }
            }
        }

        // Final fallback
        CURRENCY_FALLBACK.find(message)?.let {
            val code = it.groupValues[1].uppercase()
            if (!isMonthAbbreviation(code)) return code
        }

        return null
    }

    override fun getCurrency() = "AED"

    override fun extractAmount(message: String): BigDecimal? {
        // Generic multi-currency amount extraction for UAE banks
        // Patterns: "AED 100.00", "USD 50.50", "Purchase of EUR 20.00", etc.
        for (pattern in AMOUNT_PATTERNS) {
            pattern.find(message)?.let { match ->
                val currencyCode = match.groupValues[1].uppercase()
                // Skip if currency code looks like a month
                if (isMonthAbbreviation(currencyCode)) {
                    return@let
                }

                var amountStr = match.groupValues[2].replace(",", "")

                // Handle masked amounts if present (e.g. *123.45 or ***.45)
                if (amountStr.contains("*")) {
                    amountStr = amountStr.replace("*", "")
                    if (amountStr.isEmpty() || amountStr == ".") return@let
                }

                return try {
                    BigDecimal(amountStr)
                } catch (e: NumberFormatException) {
                    null
                }
            }
        }

        return super.extractAmount(message)
    }

    protected fun isMonthAbbreviation(code: String): Boolean = code in MONTH_ABBREVIATIONS

    override fun extractTransactionType(message: String): TransactionType? {
        val lowerMessage = message.lowercase()

        return when {
            // Credit card transactions (always expenses)
            lowerMessage.contains("credit card purchase") -> TransactionType.CREDIT
            containsCardPurchase(message) -> TransactionType.EXPENSE

            // Cheque transactions
            lowerMessage.contains("cheque credited") -> TransactionType.INCOME
            lowerMessage.contains("cheque returned") -> TransactionType.EXPENSE

            // ATM withdrawals are expenses
            lowerMessage.contains("atm cash withdrawal") ||
                (lowerMessage.contains("atm") && lowerMessage.contains("withdrawn")) -> TransactionType.EXPENSE

            // Income transactions
            lowerMessage.contains("inward remittance") -> TransactionType.INCOME
            lowerMessage.contains("cash deposit") -> TransactionType.INCOME
            lowerMessage.contains("has been credited") -> TransactionType.INCOME
            lowerMessage.contains("is credited") -> TransactionType.INCOME

            // Outward remittance and payment instructions are expenses
            lowerMessage.contains("outward remittance") -> TransactionType.EXPENSE
            lowerMessage.contains("payment instructions") -> TransactionType.EXPENSE
            lowerMessage.contains("funds transfer request") -> TransactionType.TRANSFER
            lowerMessage.contains("has been processed") -> TransactionType.EXPENSE

            // Standard keywords
            lowerMessage.contains("credit") && !lowerMessage.contains("credit card") &&
                !lowerMessage.contains("debit") &&
                !lowerMessage.contains("purchase") &&
                !lowerMessage.contains("payment") -> TransactionType.INCOME

            lowerMessage.contains("debit") && !lowerMessage.contains("credit") -> TransactionType.EXPENSE
            lowerMessage.contains("purchase") -> TransactionType.EXPENSE
            lowerMessage.contains("payment") -> TransactionType.EXPENSE

            else -> super.extractTransactionType(message)
        }
    }

    private companion object {
        // Explicit patterns with [A-Z]{3} inlined to avoid compilation issues
        val CURRENCY_PATTERNS = listOf(
            Regex("""Amount\s+([A-Z]{3})""", RegexOption.IGNORE_CASE),
            Regex("""\b([A-Z]{3})\s+[0-9,]+(?:\.\d{2})?""", RegexOption.IGNORE_CASE),
            Regex("""for\s+([A-Z]{3})\s+[0-9,]+(?:\.\d{2})?""", RegexOption.IGNORE_CASE),
            Regex("""of\s+([A-Z]{3})\s+[0-9,]+(?:\.\d{2})?""", RegexOption.IGNORE_CASE),
            Regex("""[A-Z]{3}\s+([A-Z]{3})""", RegexOption.IGNORE_CASE)
        )
        val CURRENCY_FALLBACK = Regex("""\b([A-Z]{3})\s+\d""", RegexOption.IGNORE_CASE)
        // \b before the code: without it the last 3 letters of a plain word count as a
        // currency ("Smart 0806…" read "art" as a code and the helpline number as money).
        val AMOUNT_PATTERNS = listOf(
            Regex("""(?:purchase of|transfer of|amount|for|of)\s+\b(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""\b(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE),
            Regex("""\b(${CompiledPatterns.Currency.ISO_CODE.pattern})\s+\*+([0-9,]+(?:\.\d{2})?)""", RegexOption.IGNORE_CASE) // Masked amount *123.45
        )
        val MONTH_ABBREVIATIONS = setOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    }
}
