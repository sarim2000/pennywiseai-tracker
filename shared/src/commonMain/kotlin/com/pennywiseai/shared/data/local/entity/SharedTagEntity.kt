package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * A free-text label transactions can carry across categories. [name] is stored normalized
 * ([com.pennywiseai.shared.domain.tags.Tags]) and [nameKey] is its case-folded form, unique, so
 * "Work" and "work" are one tag. A tag no live transaction carries is removed.
 */
@Entity(tableName = "shared_tags", indices = [Index(value = ["name_key"], unique = true)])
data class SharedTagEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "name_key")
    val nameKey: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long
)

/**
 * One transaction carrying one tag. The pair is the key, so linking twice stores it once. A soft
 * delete never fires the cascade: the transaction writes remove a deleted row's links themselves.
 */
@Entity(
    tableName = "shared_transaction_tags",
    primaryKeys = ["transaction_id", "tag_id"],
    foreignKeys = [
        ForeignKey(
            entity = SharedTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SharedTagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tag_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["tag_id"])]
)
data class SharedTransactionTagEntity(
    @ColumnInfo(name = "transaction_id")
    val transactionId: Long,
    @ColumnInfo(name = "tag_id")
    val tagId: Long
)

/** A tag with how many live transactions carry it. */
data class SharedTagWithCount(
    @ColumnInfo(name = "id")
    val id: Long,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "transaction_count")
    val transactionCount: Int
)

/** One (transaction, tag name) pair, for reading every row's tags at once. */
data class SharedTransactionTagName(
    @ColumnInfo(name = "transaction_id")
    val transactionId: Long,
    @ColumnInfo(name = "name")
    val name: String
)
