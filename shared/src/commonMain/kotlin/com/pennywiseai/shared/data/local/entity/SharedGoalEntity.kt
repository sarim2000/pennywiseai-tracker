package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * An amount to set aside, in one currency. What is saved so far is never stored: it is
 * [alreadySavedMinor] (set aside before the goal was made) plus the goal's contributions.
 * [uid] stays the same through a backup, and makes a repeated save add nothing.
 */
@Entity(tableName = "shared_goals", indices = [Index(value = ["uid"], unique = true)])
data class SharedGoalEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "uid")
    val uid: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "target_minor")
    val targetMinor: Long,
    @ColumnInfo(name = "currency")
    val currency: String,
    @ColumnInfo(name = "already_saved_minor")
    val alreadySavedMinor: Long = 0L,
    @ColumnInfo(name = "due_epoch_millis")
    val dueEpochMillis: Long? = null,
    @ColumnInfo(name = "is_archived")
    val isArchived: Boolean = false,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long
)

/**
 * Money put toward a goal (positive) or taken back out (negative), always in the goal's
 * currency. It is goal tracking only: it is not a transaction and moves no account balance.
 */
@Entity(
    tableName = "shared_goal_contributions",
    foreignKeys = [
        ForeignKey(
            entity = SharedGoalEntity::class,
            parentColumns = ["id"],
            childColumns = ["goal_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SharedTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index(value = ["goal_id"]), Index(value = ["uid"], unique = true), Index(value = ["transaction_id"])]
)
data class SharedGoalContributionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "uid")
    val uid: String,
    @ColumnInfo(name = "goal_id")
    val goalId: Long,
    @ColumnInfo(name = "amount_minor")
    val amountMinor: Long,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    /** The ledger entry that funded this share. Keeping the contribution can outlive the entry. */
    @ColumnInfo(name = "transaction_id", defaultValue = "NULL")
    val transactionId: Long? = null
)
