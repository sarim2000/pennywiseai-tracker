package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.math.BigDecimal
import java.time.LocalDateTime
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/**
 * Links an expense transaction and an income transaction (e.g. reimbursements, refunds,
 * or expenses drawn against a loan/advance income).
 *
 * Symmetrical and currency-isolated:
 * - [expenseAmount] is the portion offset from the expense in the expense's currency.
 * - [incomeAmount] is the portion offset from the income in the income's currency.
 * For same-currency links, both amounts are equal. For cross-currency links, each
 * amount represents the respective value in that transaction's currency, preserving
 * the hard constraint that currencies are never mixed in arithmetic.
 */
@Entity(
    tableName = "transaction_links",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["expense_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["income_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["expense_id", "income_id"], unique = true),
        Index(value = ["expense_id"]),
        Index(value = ["income_id"])
    ]
)
@Serializable
data class TransactionLinkEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "expense_id")
    val expenseId: Long = 0,

    @ColumnInfo(name = "income_id")
    val incomeId: Long = 0,

    @ColumnInfo(name = "expense_amount")
    @Contextual
    val expenseAmount: BigDecimal = BigDecimal.ZERO,

    @ColumnInfo(name = "income_amount")
    @Contextual
    val incomeAmount: BigDecimal = BigDecimal.ZERO,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = LocalDateTime.now()
)
