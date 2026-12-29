package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "budget_categories",
    foreignKeys = [
        ForeignKey(
            entity = BudgetEntity::class,
            parentColumns = ["id"],
            childColumns = ["budget_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["budget_id"]),
        Index(value = ["budget_id", "category_name"], unique = true)
    ]
)
@Serializable
data class BudgetCategoryEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "budget_id")
    val budgetId: Long,

    @ColumnInfo(name = "category_name")
    val categoryName: String,

    @ColumnInfo(name = "budget_amount", defaultValue = "0")
    @Contextual
    val budgetAmount: Decimal = Decimals.ZERO,

    /**
     * When null, this bucket tracks transactions whose `category` equals
     * [categoryName] (the original, category-driven behaviour). When set to a
     * [TransactionType] name (e.g. "INVESTMENT"), it instead tracks every
     * transaction of that type regardless of category, and [categoryName] is
     * just the display label. This is what makes a budget "type-aware".
     */
    @ColumnInfo(name = "match_type", defaultValue = "NULL")
    val matchType: String? = null
)
