package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.core.decimal.Decimal
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "transaction_splits",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("transaction_id")]
)
@Serializable
data class TransactionSplitEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    @ColumnInfo(name = "transaction_id")
    val transactionId: Long,

    val category: String,

    @Contextual
    val amount: Decimal,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = currentDateTime()
)
