package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(
    tableName = "shared_budget_categories",
    foreignKeys = [
        ForeignKey(
            entity = SharedBudgetEntity::class,
            parentColumns = ["id"],
            childColumns = ["budget_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["budget_id", "category_name", "match_type"], unique = true)]
)
data class SharedBudgetCategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "budget_id")
    val budgetId: Long,
    @ColumnInfo(name = "category_name")
    val categoryName: String,
    @ColumnInfo(name = "budget_amount_minor")
    val budgetAmountMinor: Long,
    /** Empty matches a category. INVESTMENT matches a transaction type regardless of its category. */
    @ColumnInfo(name = "match_type", defaultValue = "''")
    val matchType: String = ""
)
