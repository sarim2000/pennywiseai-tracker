package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.domain.categories.CategoryHierarchy

/** Category names and transaction types occupy independent namespaces. */
internal sealed interface BudgetBucketKey {
    data class Category(val name: String) : BudgetBucketKey
    data class Type(val name: String) : BudgetBucketKey

    companion object {
        fun of(categoryName: String, matchType: String?): BudgetBucketKey =
            if (matchType.isNullOrEmpty()) Category(categoryName) else Type(matchType)
    }
}

internal data class BudgetWindowSpending(
    val totalMinor: Long,
    val byBucket: Map<BudgetBucketKey, Long>
)

internal object BudgetSpending {
    const val INVESTMENT = "INVESTMENT"

    fun calculate(
        currency: String,
        limits: List<SharedBudgetCategoryEntity>,
        transactions: List<SharedRecentTransactionItem>,
        parents: Map<String, String>,
        period: SpendingPeriod
    ): BudgetWindowSpending {
        val rows = transactions.filter {
            it.currency.equals(currency, ignoreCase = true) && period.contains(it.occurredAtEpochMillis) && PeriodSpending.counts(it)
        }
        val amounts = mutableMapOf<BudgetBucketKey, SignedMinorTotal>()
        val selected = limits.filter { it.matchType.isEmpty() }.mapTo(mutableSetOf()) { it.categoryName }
        if (limits.isEmpty() || selected.isNotEmpty()) {
            for (row in PeriodSpending.categoryRows(rows.filterNot { it.transactionType == INVESTMENT })) {
                val line = CategoryHierarchy.budgetLine(row.category, selected, parents) ?: continue
                val amount = PeriodSpending.spendMinor(row) ?: continue
                amounts.getOrPut(BudgetBucketKey.Category(line), ::SignedMinorTotal).add(amount)
            }
        }

        if (limits.any { it.matchType == INVESTMENT }) {
            val investment = amounts.getOrPut(BudgetBucketKey.Type(INVESTMENT), ::SignedMinorTotal)
            for (row in rows) {
                if (row.transactionType == INVESTMENT && row.amountMinor > 0) investment.add(row.amountMinor)
            }
        }

        // Refunds are netted within each ordinary line before the existing zero floor.
        val byBucket = amounts.mapValues { (_, total) -> total.nonnegativeMinor() }
        val total = SignedMinorTotal()
        byBucket.values.forEach(total::add)
        return BudgetWindowSpending(total.nonnegativeMinor(), byBucket)
    }

    /** Retains exact signed sums across refunds until the final floor and Long limit. */
    private class SignedMinorTotal {
        private var low = 0uL
        private var high = 0L

        fun add(value: Long) {
            val before = low
            low += value.toULong()
            if (low < before) high++
            if (value < 0L) high--
        }

        fun nonnegativeMinor(): Long = when {
            high < 0L -> 0L
            high > 0L || low > Long.MAX_VALUE.toULong() -> Long.MAX_VALUE
            else -> low.toLong()
        }
    }
}
