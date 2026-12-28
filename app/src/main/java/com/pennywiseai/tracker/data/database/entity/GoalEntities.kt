package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDate
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDate
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.tracker.data.database.newUid
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/**
 * A Goal: an amount to set aside by a Due date, in one currency (#914, see
 * GLOSSARY.md and docs/adr/0001). Separate from Budgets on purpose.
 *
 * ## Backup contract (#414)
 * Every field has a Kotlin default so an older backup that omits any key still
 * restores (docs/backup-format.md, enforced by `BackupSchemaGuardTest`).
 */
@Entity(tableName = "goals", indices = [Index(value = ["uid"], unique = true)])
@Serializable
data class GoalEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** Stable identity carried through backups; merge-restore dedups on it. */
    @ColumnInfo(name = "uid")
    val uid: String = newUid(),

    @ColumnInfo(name = "name")
    val name: String = "",

    @ColumnInfo(name = "target_amount")
    @Contextual
    val targetAmount: Decimal = Decimals.ZERO,

    /** The goal's one currency. Immutable once the goal has a Contribution. */
    @ColumnInfo(name = "currency")
    val currency: String = "INR",

    @ColumnInfo(name = "due_date")
    @Contextual
    val dueDate: LocalDate = currentDate(),

    @ColumnInfo(name = "color")
    val color: String = "#1565C0",

    /** "Already saved" before the goal was created, counted from day one. */
    @ColumnInfo(name = "already_saved")
    @Contextual
    val alreadySaved: Decimal = Decimals.ZERO,

    @ColumnInfo(name = "is_archived")
    val isArchived: Boolean = false,

    /** Start of the even pace that "Behind" is measured against. */
    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = currentDateTime(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = currentDateTime(),

    /** The profile this goal is for (#1695); null for all of them. It only decides where the goal is listed. */
    @ColumnInfo(name = "profile_id", defaultValue = "NULL")
    val profileId: Long? = null,
) {
    /** Whether the goal is listed while [selected] is the chosen profile; null is all profiles. */
    fun isListedIn(selected: Long?): Boolean = selected == null || profileId == null || profileId == selected
}

/**
 * A Contribution (positive [amount]) or Withdrawal (negative [amount]) to a
 * Goal, always in the goal's currency. Only ever created by the user (ADR 0002).
 *
 * When it came from another currency or from a transaction, [originalAmount] /
 * [originalCurrency] keep the pre-conversion amount (same sign as [amount]).
 * For a transaction-linked row that is the share of the transaction, in the
 * transaction's currency; a transaction's linked shares never exceed its amount.
 *
 * A row linked to a soft-deleted transaction doesn't count toward Saved (undo
 * brings it back); a hard delete of the transaction cascades.
 */
@Entity(
    tableName = "goal_contributions",
    foreignKeys = [
        ForeignKey(
            entity = GoalEntity::class,
            parentColumns = ["id"],
            childColumns = ["goal_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("goal_id"), Index("transaction_id"), Index(value = ["uid"], unique = true)]
)
@Serializable
data class GoalContributionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "uid")
    val uid: String = newUid(),

    @ColumnInfo(name = "goal_id")
    val goalId: Long = 0,

    /** Signed, in the goal's currency: positive = Contribution, negative = Withdrawal. */
    @ColumnInfo(name = "amount")
    @Contextual
    val amount: Decimal = Decimals.ZERO,

    @ColumnInfo(name = "date")
    @Contextual
    val date: LocalDate = currentDate(),

    @ColumnInfo(name = "note")
    val note: String? = null,

    @ColumnInfo(name = "original_amount")
    @Contextual
    val originalAmount: Decimal? = null,

    @ColumnInfo(name = "original_currency")
    val originalCurrency: String? = null,

    @ColumnInfo(name = "transaction_id")
    val transactionId: Long? = null,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = currentDateTime(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = currentDateTime(),
)
