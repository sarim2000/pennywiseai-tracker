package com.pennywiseai.tracker.data.database.entity

import androidx.room3.Embedded
import androidx.room3.Relation
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.core.decimal.plus

data class BudgetWithCategories(
    @Embedded val budget: BudgetEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["budget_id"])
    val categories: List<BudgetCategoryEntity>
) {
    val totalBudgetAmount: Decimal
        get() {
            val overallAmount = budget.limitAmount
            return if (overallAmount > Decimals.ZERO) overallAmount
            else categories.fold(Decimals.ZERO) { acc, cat -> acc + cat.budgetAmount }
        }
}
