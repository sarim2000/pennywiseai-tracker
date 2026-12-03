package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for Qatar National Bank (QNB, Qatar) SMS alerts (#1600). Two shapes:
 *
 * Credit card purchase (multi-line):
 *   "Your credit card has been used for a purchase. Details: Card number: …
 *    Amount: QAR 58 Location: <MERCHANT> Available balance: QAR 553.62. …"
 *   The "Available balance" here is the remaining credit limit, not the amount.
 *
 * Multi-currency wallet purchase:
 *   "Your EUR Wallet has been used for a purchase for EUR 9.5 approx. at <MERCHANT>
 *    and the available balance is EUR 4714.41."
 */
class QNBParser : BankParser() {

    override fun getBankName() = "QNB Qatar"

    override fun getCurrency() = "QAR"

    override fun canHandle(sender: String): Boolean =
        sender.trim().uppercase().replace('_', '-').matches(SENDER)

    override fun isTransactionMessage(message: String): Boolean =
        !isNonTransactionMessage(message) &&
            ((CARD_PURCHASE.containsMatchIn(message) && CARD_AMOUNT.containsMatchIn(message)) || WALLET.containsMatchIn(message))

    override fun extractAmount(message: String): BigDecimal? =
        (CARD_AMOUNT.find(message)?.groupValues?.get(2) ?: WALLET.find(message)?.groupValues?.get(3))
            ?.replace(",", "")?.toBigDecimalOrNull()

    override fun transactionCurrency(message: String): String =
        (CARD_AMOUNT.find(message)?.groupValues?.get(1) ?: WALLET.find(message)?.groupValues?.get(2))
            ?.uppercase() ?: getCurrency()

    // The wallet's / card limit's own currency when a purchase is debited in a different one.
    override fun accountCurrency(message: String): String? =
        (WALLET.find(message)?.groupValues?.get(1) ?: CARD_AVAILABLE.find(message)?.groupValues?.get(1))
            ?.uppercase()?.takeIf { it != transactionCurrency(message) }

    override fun extractTransactionType(message: String): TransactionType? = when {
        CARD_AMOUNT.containsMatchIn(message) && message.contains("credit card", ignoreCase = true) ->
            TransactionType.CREDIT
        CARD_AMOUNT.containsMatchIn(message) || WALLET.containsMatchIn(message) -> TransactionType.EXPENSE
        else -> null
    }

    override fun extractMerchant(message: String, sender: String): String? =
        (LOCATION.find(message)?.groupValues?.get(1) ?: WALLET.find(message)?.groupValues?.get(4))
            ?.let { cleanMerchantName(it.trim()) }
            ?.takeIf { isValidMerchantName(it) }

    override fun extractAccountLast4(message: String): String? =
        CARD_NUMBER.find(message)?.groupValues?.get(1)

    // Wallet: a real balance. Credit card: "Available balance" is the remaining limit, not a balance.
    override fun extractBalance(message: String): BigDecimal? =
        WALLET.find(message)?.groupValues?.get(6)?.replace(",", "")?.toBigDecimalOrNull()

    override fun extractAvailableLimit(message: String): BigDecimal? =
        CARD_AVAILABLE.find(message)?.groupValues?.get(2)?.replace(",", "")?.toBigDecimalOrNull()

    override fun detectIsCard(message: String): Boolean = CARD_AMOUNT.containsMatchIn(message)

    private companion object {
        const val NUM = """(\d[\d,]*(?:\.\d+)?)"""
        val SENDER = Regex("""^(?:[A-Z]{2}-)?QNB(?:-[A-Z])?$""")
        val CARD_PURCHASE = Regex("""card has been used for a purchase""", RegexOption.IGNORE_CASE)
        val CARD_AMOUNT = Regex("""Amount:\s*([A-Z]{3})\s*$NUM""", RegexOption.IGNORE_CASE)
        val LOCATION = Regex("""Location:\s*([^\n]+?)\s*(?:\n|$)""", RegexOption.IGNORE_CASE)
        val CARD_NUMBER = Regex("""Card number:\s*\S*?(\d{4})\b""", RegexOption.IGNORE_CASE)
        val CARD_AVAILABLE = Regex("""Available balance:\s*([A-Z]{3})\s*$NUM""", RegexOption.IGNORE_CASE)
        val WALLET = Regex(
            """([A-Z]{3}) Wallet has been used for a purchase for ([A-Z]{3})\s*$NUM(?:\s*approx\.?)?\s+at\s+(.+?)\s+and the available balance is ([A-Z]{3})\s*$NUM""",
            RegexOption.IGNORE_CASE
        )
    }
}
