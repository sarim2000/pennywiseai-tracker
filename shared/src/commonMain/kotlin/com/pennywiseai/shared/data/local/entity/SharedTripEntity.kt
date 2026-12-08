package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * A named group of transactions with its own spending figure. A user may enable automatic
 * assignment for newly recorded expenses while the trip is active. Dates also suggest past
 * entries for explicit review. First and last days are stored as UTC midnight for each date.
 * [uid] stays the same through a backup, and makes a repeated save add nothing.
 */
@Entity(tableName = "shared_transaction_groups", indices = [Index(value = ["uid"], unique = true)])
data class SharedTripEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "uid")
    val uid: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "start_epoch_millis")
    val startEpochMillis: Long? = null,
    @ColumnInfo(name = "end_epoch_millis")
    val endEpochMillis: Long? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "automatic_assignment", defaultValue = "0")
    val automaticAssignment: Boolean = false
)

/**
 * A transaction in a trip. The transaction is the key, so a row is in one trip at most; putting
 * it in another moves it. Kept apart from the transaction row, so no edit of the row can drop
 * it. A soft delete fires no cascade: the delete removes the row's link itself.
 */
@Entity(
    tableName = "shared_transaction_group_members",
    primaryKeys = ["transaction_id"],
    foreignKeys = [
        ForeignKey(
            entity = SharedTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SharedTripEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["group_id"])]
)
data class SharedTripMemberEntity(
    @ColumnInfo(name = "transaction_id")
    val transactionId: Long,
    @ColumnInfo(name = "group_id")
    val groupId: Long
)

/** A transaction and the uid of the trip it is in, for a backup. */
data class SharedTripMemberUid(
    @ColumnInfo(name = "transaction_id")
    val transactionId: Long,
    @ColumnInfo(name = "uid")
    val uid: String
)

/** A removed or moved transaction stays excluded until explicitly put back in this trip. */
@Entity(
    tableName = "shared_trip_exclusions",
    primaryKeys = ["group_id", "transaction_key"],
    foreignKeys = [
        ForeignKey(
            entity = SharedTripEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SharedTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["transaction_id"])]
)
data class SharedTripExclusionEntity(
    @ColumnInfo(name = "group_id")
    val groupId: Long = 0,
    @ColumnInfo(name = "transaction_key")
    val transactionKey: String = "",
    @ColumnInfo(name = "transaction_id")
    val transactionId: Long? = null
)
