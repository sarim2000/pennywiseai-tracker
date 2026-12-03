package com.pennywiseai.shared.data.model

data class SharedTransaction(
    val id: Long = 0L,
    val amountMinor: Long,
    val merchantName: String,
    val category: String,
    val transactionType: SharedTransactionType,
    val occurredAtEpochMillis: Long,
    val note: String? = null,
    val currency: String = "INR",
    val transactionHash: String? = null,
    val reference: String? = null,
    val bankName: String? = null,
    val accountLast4: String? = null,
    val balanceAfterMinor: Long? = null,
    val isDeleted: Boolean = false,
    val createdAtEpochMillis: Long = occurredAtEpochMillis,
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    val isRefund: Boolean = false,
    val excludedFromAnalytics: Boolean = false,
    /** Shared by the two legs of a transfer between the user's accounts; null on any other row. */
    val transferPairId: String? = null,
    /** On a transfer leg: the side the money arrives on. */
    val isTransferIn: Boolean = false,
    /** PENDING or REIMBURSED on money out someone pays back; null otherwise. Written only by the reimbursement writes. */
    val reimbursementStatus: String? = null,
    /** The categories the amount is split across, in order; empty when it isn't split. Read only: written by replaceSplits. */
    val splits: List<SharedTransactionSplit> = emptyList(),
    /** Amount owed by others on this expense, in the transaction's original currency. */
    val billShareMinor: Long = 0,
    /** Incoming repayments to loans that originated as shares of a bill. */
    val billRepaymentMinor: Long = 0,
    val ruleLocalTimestamp: String? = null
)
