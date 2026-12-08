package com.pennywiseai.shared.domain.usecase

/**
 * What a second look at a bank text no parser could read finds, to start the user's Add with.
 * Any field can be missing: a message the parsers turned down often yields only its bank.
 * [amountMinor] is in [currency]'s minor units (MinorUnits).
 */
data class UnrecognizedSmsReading(
    val bankName: String? = null,
    val amountMinor: Long? = null,
    val currency: String? = null,
    val transactionType: String? = null,
    val merchantName: String? = null,
    val accountLast4: String? = null
)

/**
 * Whether a known bank's text that no parser read still reads like money moving: a
 * currency-tagged amount and a debit or credit word, and not an OTP, a promo or a failed
 * payment (parser-core's GenericTransactionExtractor). Only such texts wait for review, so a
 * bank's other messages don't fill the list.
 */
internal expect fun looksLikeTransaction(sender: String?, bankName: String, body: String): Boolean

/** Reads [body] again for review: a parser's result if one reads it now, otherwise the generic guess. */
internal expect fun readUnrecognizedSms(sender: String?, body: String, receivedAt: Long): UnrecognizedSmsReading
