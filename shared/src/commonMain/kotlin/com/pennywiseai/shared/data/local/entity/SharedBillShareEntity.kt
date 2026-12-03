package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/** An immutable amount already included in the linked loan's principal. */
@Entity(
    tableName = "shared_bill_shares",
    foreignKeys = [
        ForeignKey(
            entity = SharedLoanEntity::class,
            parentColumns = ["id"],
            childColumns = ["loan_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SharedTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index(value = ["loan_id"]), Index(value = ["transaction_id", "loan_id"], unique = true)]
)
data class SharedBillShareEntity(
    @PrimaryKey
    val uid: String = "",
    @ColumnInfo(name = "transaction_id")
    val transactionId: Long? = null,
    @ColumnInfo(name = "loan_id")
    val loanId: Long = 0,
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long = 0,
    val currency: String = "INR",
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long = 0
)
