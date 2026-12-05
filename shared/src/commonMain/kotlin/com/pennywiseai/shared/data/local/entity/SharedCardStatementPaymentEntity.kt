package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(
    tableName = "shared_card_statement_payments",
    foreignKeys = [
        ForeignKey(entity = SharedTransactionEntity::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = SharedCardEntity::class, parentColumns = ["id"], childColumns = ["card_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(
            entity = SharedTransactionEntity::class, parentColumns = ["id"],
            childColumns = ["counterpart_transaction_id"], onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("card_id"), Index("counterpart_transaction_id", unique = true)]
)
data class SharedCardStatementPaymentEntity(
    @PrimaryKey @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "card_id") val cardId: Long,
    @ColumnInfo(name = "statement_date_epoch_millis") val statementDateEpochMillis: Long,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    val currency: String,
    @ColumnInfo(name = "counterpart_transaction_id") val counterpartTransactionId: Long? = null
)
