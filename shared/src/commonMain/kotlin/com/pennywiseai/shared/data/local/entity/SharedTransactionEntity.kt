package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(
    tableName = "shared_transactions",
    indices = [
        Index(value = ["occurred_at_epoch_millis"]),
        Index(value = ["transaction_hash"], unique = true),
        Index(value = ["reference"])
    ]
)
data class SharedTransactionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long,
    @ColumnInfo(name = "merchant_name")
    val merchantName: String,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "transaction_type")
    val transactionType: String,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "currency", defaultValue = "INR")
    val currency: String = "INR",
    @ColumnInfo(name = "transaction_hash")
    val transactionHash: String? = null,
    @ColumnInfo(name = "reference")
    val reference: String? = null,
    @ColumnInfo(name = "bank_name")
    val bankName: String? = null,
    @ColumnInfo(name = "account_last4")
    val accountLast4: String? = null,
    @ColumnInfo(name = "balance_after_minor")
    val balanceAfterMinor: Long? = null,
    @ColumnInfo(name = "is_deleted", defaultValue = "0")
    val isDeleted: Boolean = false,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long = occurredAtEpochMillis,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    /** INCOME that gives back an earlier expense: it lowers spending instead of counting as income. */
    @ColumnInfo(name = "is_refund", defaultValue = "0")
    val isRefund: Boolean = false,
    /** Kept in the history and the account's balance, left out of every spending and income figure. */
    @ColumnInfo(name = "excluded_from_analytics", defaultValue = "0")
    val excludedFromAnalytics: Boolean = false,
    /**
     * The two legs of a transfer between the user's own accounts share this id; each leg is a
     * TRANSFER row on its own account and moves only that account. Null on every other row
     * (a lone TRANSFER, as stored before v6, moves no balance).
     */
    @ColumnInfo(name = "transfer_pair_id")
    val transferPairId: String? = null,
    /** On a transfer leg, true for the side the money arrives on, false for the side it leaves. */
    @ColumnInfo(name = "is_transfer_in", defaultValue = "0")
    val isTransferIn: Boolean = false,
    /**
     * Money out that someone pays back: PENDING until they do, REIMBURSED after, null when it
     * isn't one ([com.pennywiseai.shared.domain.reimbursements.Reimbursements]). A label only:
     * the row counts in every figure exactly as before.
     */
    @ColumnInfo(name = "reimbursement_status")
    val reimbursementStatus: String? = null,
    /** Source civil date with a minute only when known, independent of later device zone changes. */
    @ColumnInfo(name = "rule_local_timestamp", defaultValue = "NULL")
    val ruleLocalTimestamp: String? = null
)
