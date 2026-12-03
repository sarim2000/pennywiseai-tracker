package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for Doha Bank (Qatar) card alerts (#1601):
 *   "QA Visa Infinite card *1234 debited QAR 61 at <MERCHANT> QA on 11/27 12:17.
 *    Available limit QAR 37806.62 For enquiries call …"
 * The merchant carries a trailing 2-letter country code, which is dropped.
 * "Available limit" is the remaining credit limit, never the amount.
 */
class DohaBankParser : BankParser() {

    override fun getBankName() = "Doha Bank"

    override fun getCurrency() = "QAR"

    override fun canHandle(sender: String): Boolean =
        sender.uppercase().replace(NON_LETTERS, "").contains("DOHABANK")

    override fun isTransactionMessage(message: String): Boolean =
        !isNonTransactionMessage(message) && DEBIT.containsMatchIn(message)

    override fun extractAmount(message: String): BigDecimal? =
        DEBIT.find(message)?.groupValues?.get(3)?.replace(",", "")?.toBigDecimalOrNull()

    override fun transactionCurrency(message: String): String =
        DEBIT.find(message)?.groupValues?.get(2)?.uppercase() ?: getCurrency()

    // The limit's currency when the card is debited in a different one.
    override fun accountCurrency(message: String): String? =
        AVAILABLE_LIMIT.find(message)?.groupValues?.get(1)?.uppercase()?.takeIf { it != transactionCurrency(message) }

    override fun extractTransactionType(message: String): TransactionType? = when {
        !DEBIT.containsMatchIn(message) -> null
        AVAILABLE_LIMIT.containsMatchIn(message) -> TransactionType.CREDIT
        else -> TransactionType.EXPENSE
    }

    override fun extractMerchant(message: String, sender: String): String? =
        DEBIT.find(message)?.groupValues?.get(4)?.trim()?.takeIf { isValidMerchantName(it) }

    override fun extractAccountLast4(message: String): String? = DEBIT.find(message)?.groupValues?.get(1)

    override fun extractAvailableLimit(message: String): BigDecimal? =
        AVAILABLE_LIMIT.find(message)?.groupValues?.get(2)?.replace(",", "")?.toBigDecimalOrNull()

    // The limit line is not an account balance.
    override fun extractBalance(message: String): BigDecimal? = null

    override fun detectIsCard(message: String): Boolean = true

    private companion object {
        val NON_LETTERS = Regex("[^A-Z]")

        // ponytail: drops any trailing 2-letter token as the country code; a merchant whose
        // name genuinely ends in one loses it. Tighten to an ISO list if that shows up.
        val DEBIT = Regex(
            """card\s*\*+(\d{4})\s+debited\s+([A-Z]{3})\s*(\d[\d,]*(?:\.\d+)?)\s+at\s+(.+?)(?:\s+[A-Z]{2})?\s+on\s+\d{1,2}/\d{1,2}"""
        )
        val AVAILABLE_LIMIT = Regex("""Available limit\s+([A-Z]{3})\s*(\d[\d,]*(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    }
}
