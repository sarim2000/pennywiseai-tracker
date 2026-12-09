package com.pennywiseai.parser.core.bank

import com.pennywiseai.parser.core.TransactionType
import java.math.BigDecimal

/**
 * Parser for the HDFC PayZapp Wallet (India) (#1678).
 *
 * The wallet is a prepaid balance separate from any HDFC bank account, so it is booked
 * to its own wallet account (isMobileWallet). Its SMS come from PAYZAP senders and from
 * the usual HDFC ones; HDFCBankParser leaves wallet bodies ([isWalletMessage]) to this parser.
 *
 * - "Rs.40000\ncredited to your PayZapp Wallet\nOn 03-12-2026 09:45:50\nBal:Rs.40000 ..."
 * - "Rs.8500 Deducted\nFrom PayZapp Wallet\nOn 04-12-2026 19:49:34\nBal: Rs.4136.18 ..."
 */
class PayZappWalletParser : BaseIndianBankParser() {

    override fun getBankName() = "PayZapp Wallet"

    override fun isMobileWallet() = true

    override fun canHandle(sender: String): Boolean {
        // Every sender HDFC accepts, bare IDs included: HDFC hands the wallet bodies over.
        return sender.uppercase().contains("PAYZAP") || HDFC.canHandle(sender)
    }

    // The base keyword list lacks "Deducted", so the wallet shape is the gate.
    override fun isTransactionMessage(message: String): Boolean =
        isWalletMessage(message) && !isNonTransactionMessage(message)

    override fun extractTransactionType(message: String): TransactionType? {
        val lower = message.lowercase()
        return when {
            lower.contains("deducted") -> TransactionType.EXPENSE
            lower.contains("credited") -> TransactionType.INCOME
            else -> null
        }
    }

    // The SMS names no counterparty.
    override fun extractMerchant(message: String, sender: String): String? = null

    override fun extractAccountLast4(message: String): String? = null

    override fun extractBalance(message: String): BigDecimal? =
        BALANCE.find(message)?.groupValues?.get(1)?.replace(",", "")?.toBigDecimalOrNull()

    companion object {
        private val HDFC = HDFCBankParser()
        private val WALLET_BODY = Regex("""(?:credited\s+to\s+your|from)\s+PayZapp\s+Wallet""", RegexOption.IGNORE_CASE)
        private val BALANCE = Regex("""Bal:?\s*(?:Rs\.?|INR|₹)\s*([0-9,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)

        /** A movement on the wallet itself, not a bank-account debit that tops it up. */
        fun isWalletMessage(message: String): Boolean = WALLET_BODY.containsMatchIn(message)
    }
}
