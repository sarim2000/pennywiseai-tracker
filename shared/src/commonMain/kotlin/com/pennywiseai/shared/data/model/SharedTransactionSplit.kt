package com.pennywiseai.shared.data.model

/**
 * One part of a transaction split across categories. It has no currency of its own: a part is
 * always in its transaction's currency, and the parts add up to the transaction's amount exactly.
 */
data class SharedTransactionSplit(
    val category: String,
    val amountMinor: Long
)
