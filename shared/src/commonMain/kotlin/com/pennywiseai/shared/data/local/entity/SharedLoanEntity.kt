package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * Money lent to someone ([direction] `LENT`: owed to me) or borrowed from them (`BORROWED`: I
 * owe), in one currency. What is left is never stored: it is [amountMinor] minus the loan's
 * payments, and the loan is settled when that reaches zero. [uid] stays the same through a
 * backup, and makes a repeated save add nothing.
 */
@Entity(tableName = "shared_loans", indices = [Index(value = ["uid"], unique = true)])
data class SharedLoanEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "uid")
    val uid: String,
    @ColumnInfo(name = "person_name")
    val personName: String,
    @ColumnInfo(name = "direction")
    val direction: String,
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long,
    @ColumnInfo(name = "currency")
    val currency: String,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "is_archived", defaultValue = "0")
    val isArchived: Boolean = false
)

/**
 * Money paid back on a loan, always above zero and in the loan's currency. It is loan tracking
 * only: it is not a transaction and moves no account balance.
 */
@Entity(
    tableName = "shared_loan_payments",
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
    indices = [Index(value = ["loan_id"]), Index(value = ["uid"], unique = true), Index(value = ["transaction_id"])]
)
data class SharedLoanPaymentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "uid")
    val uid: String,
    @ColumnInfo(name = "loan_id")
    val loanId: Long,
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    /** An optional existing ledger payment. Removing the source leaves the repayment recorded. */
    @ColumnInfo(name = "transaction_id", defaultValue = "NULL")
    val transactionId: Long? = null
)
