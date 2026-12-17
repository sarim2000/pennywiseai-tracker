package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for Bank of Ceylon (BOC, Sri Lanka) SMS messages.
 *
 * Currency is LKR. Sender: BOC.
 *
 * Supported formats include transfer credits/debits, POS/ATM transactions,
 * and ATM cash deposits. BOC exposes three trailing account digits in the
 * observed message format; synthetic digits are used in tests and examples.
 */
class BOCBankParser : BankParser() {

    override fun getBankName() = "Bank of Ceylon"

    override fun getCurrency() = "LKR"

    override fun canHandle(sender: String): Boolean = sender.equals("BOC", ignoreCase = true)

    override fun isTransactionMessage(message: String): Boolean {
        if (isNonTransactionMessage(message)) return false

        return TRANSACTION_PREFIX.containsMatchIn(message)
    }

    override fun extractAmount(message: String): BigDecimal? {
        return AMOUNT.find(message)
            ?.groupValues
            ?.get(1)
            ?.replace(",", "")
            ?.toBigDecimalOrNull()
    }

    override fun extractTransactionType(message: String): TransactionType? {
        val transactionLabel = TRANSACTION_PREFIX.find(message)?.value?.trim()?.lowercase() ?: return null

        return when (transactionLabel) {
            "transfer credit", "atm cash deposit" -> TransactionType.INCOME
            "transfer debit", "pos/atm transaction" -> TransactionType.EXPENSE
            else -> null
        }
    }

    override fun extractMerchant(message: String, sender: String): String? {
        return when (TRANSACTION_PREFIX.find(message)?.value?.trim()?.lowercase()) {
            "transfer credit", "transfer debit" -> "Transfer"
            "pos/atm transaction" -> "POS/ATM Transaction"
            "atm cash deposit" -> "ATM Cash Deposit"
            else -> null
        }
    }

    override fun extractBalance(message: String): BigDecimal? {
        return BALANCE.find(message)
            ?.groupValues
            ?.get(1)
            ?.replace(",", "")
            ?.toBigDecimalOrNull()
    }

    override fun extractAccountLast4(message: String): String? {
        return ACCOUNT.find(message)?.groupValues?.get(1)
    }

    override fun extractReference(message: String): String? = null

    private companion object {
        val TRANSACTION_PREFIX = Regex(
            """^\s*(?:Transfer Credit|Transfer Debit|POS/ATM Transaction|ATM Cash Deposit)\b""",
            RegexOption.IGNORE_CASE
        )
        val AMOUNT = Regex(
            """(?:Transfer Credit|Transfer Debit|POS/ATM Transaction|ATM Cash Deposit)\s+Rs\.?\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        val BALANCE = Regex(
            """Balance\s+available\s+Rs\.?\s*([0-9,]+(?:\.\d{1,2})?)""",
            RegexOption.IGNORE_CASE
        )
        val ACCOUNT = Regex(
            """A/C\s+No\.?\s+X+(\d{3,4})(?!\d)""",
            RegexOption.IGNORE_CASE
        )
    }
}
