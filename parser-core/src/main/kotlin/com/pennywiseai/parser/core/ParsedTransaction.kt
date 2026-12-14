package com.pennywiseai.parser.core

import java.math.BigDecimal

/** An explicit bank-reported available-credit amount, independent of debt, limits and deposits. */
data class ParsedAvailableCredit(val amount: BigDecimal, val currency: String)

data class ParsedTransaction(
    val amount: BigDecimal,
    val type: TransactionType,
    val merchant: String?,
    val reference: String?,
    val accountLast4: String?,
    val balance: BigDecimal?,
    val creditLimit: BigDecimal? = null,
    val smsBody: String,
    val sender: String,
    val timestamp: Long,
    val bankName: String,
    val transactionHash: String? = null,
    val isFromCard: Boolean = false,
    val currency: String = "INR",
    val fromAccount: String? = null,
    val toAccount: String? = null,
    // Mobile-money wallet (e.g. eMola, M-Pesa Mozambique): the SMS carries a
    // running balance but no per-account number, because the whole wallet IS the
    // account. When true, the app derives a single service-level account row from
    // the balance instead of requiring an accountLast4.
    val isMobileWallet: Boolean = false,
    // Currency the ACCOUNT (balance / limit) is kept in, when it differs from the
    // transaction's: a USD spend on an INR credit card. Null means "same as
    // [currency]" — the common case, and the right answer for a foreign-currency
    // account whose SMS reports its balance in that currency (#888).
    val accountCurrency: String? = null,
    val reportedAvailableCredit: ParsedAvailableCredit? = null
) {
    fun generateTransactionId(): String {
        val normalizedAmount = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        // Use SMS body hash for reliable deduplication across different timestamp sources
        // (BroadcastReceiver uses SC timestamp, ContentProvider uses device timestamp)
        val smsBodyHash = md5Hex(smsBody)
            .take(16) // First 16 chars of SMS body hash
        val data = "$sender|$normalizedAmount|$smsBodyHash"
        return md5Hex(data)
    }
}
