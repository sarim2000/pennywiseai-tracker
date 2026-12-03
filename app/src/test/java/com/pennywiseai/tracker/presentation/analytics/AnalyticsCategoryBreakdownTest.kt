package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.spending.analyticsRowsFor
import com.pennywiseai.tracker.domain.spending.netOf
import com.pennywiseai.tracker.domain.spending.refundNetting
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class AnalyticsCategoryBreakdownTest {
    private val parents = mapOf("Coffee" to "Food", "Groceries" to "Food", "Dining Out" to "Food")

    private val rows = listOf(
        row(1, "Food", 30),
        row(2, "Health", 100, "Food" to 10, "Coffee" to 20, "Coffee" to 10, "Groceries" to 20, "Travel" to 40),
        row(3, "Health", 20),
        row(4, "Others", 10, refundCategory = "Food"),
        row(5, "Others", 10, refundCategory = "Coffee"),
        row(6, "Others", 25, refundCategory = "Groceries"),
        row(7, "Others", 15, refundCategory = "Dining Out"),
        row(8, "Others", 50, refundCategory = "Travel")
    )

    @Test
    fun `parent focus counts only its split shares and nets refunds against each spent category`() = runBlocking {
        val breakdown = breakdown(setOf("Food") + parents.keys)

        assertEquals(listOf("Food", "Coffee", "Groceries"), breakdown.map { it.name })
        assertEquals(listOf(30, 20, 0).map { it.toBigDecimal() }, breakdown.map { it.amount })
        assertEquals(listOf(60f, 40f, 0f), breakdown.map { it.percentage })
        assertEquals(listOf(2, 1, 1), breakdown.map { it.transactionCount })
        assertEquals(listOf(MerchantData("Test 2", BigDecimal("30"), 1, false)), breakdown[1].topMerchants)
    }

    @Test
    fun `leaf focus preserves its name and excludes sibling and unrelated split shares`() = runBlocking {
        val leaf = breakdown(setOf("Coffee")).single()

        assertEquals("Coffee", leaf.name)
        assertEquals(BigDecimal("20"), leaf.amount)
        assertEquals(100f, leaf.percentage, 0f)
    }

    @Test
    fun `a split rounded to zero by a loan deduction creates no focused row`() = runBlocking {
        val split = row(1, "Food", 100, "Coffee" to 1, "Food" to 99)
        val loan = split.copy(transaction = split.transaction.copy(loanId = 1, loanContribution = BigDecimal("99.99")))
        val direct = breakdown(setOf("Food", "Coffee"), listOf(loan)).single()

        assertEquals("Food", direct.name)
        assertEquals(BigDecimal("0.01"), direct.amount)
        assertEquals(100f, direct.percentage, 0f)
    }

    @Test
    fun `unfiltered breakdown rolls categories and refunds up and keeps the headline denominator`() = runBlocking {
        val breakdown = breakdown(null)

        assertEquals(listOf("Food", "Health", "Travel"), breakdown.map { it.name })
        assertEquals(listOf(30, 20, 0).map { it.toBigDecimal() }, breakdown.map { it.amount })
        assertEquals(listOf(75f, 50f, 0f), breakdown.map { it.percentage })
    }

    private suspend fun breakdown(categories: Set<String>?, source: List<TransactionWithSplits> = rows): List<CategoryData> {
        val type = TransactionTypeFilter.SPENDING
        val parentOf = if (categories == null) parents else emptyMap()
        val counted = analyticsRowsFor(source, type).filter { row ->
            categories == null || row.getAmountByCategory().keys.any { it in categories }
        }
        val refunds = refundNetting(source, type, categories, parentOf) { it.amount }
        val headline = netOf(counted.sumOf { it.transaction.amount }, refunds.total)
        return calculateCategoryBreakdown(counted, categories, parentOf, emptyMap(), refunds.byCategory, headline) { amount, _ ->
            amount
        }
    }

    private fun row(
        id: Long,
        category: String,
        amount: Int,
        vararg splits: Pair<String, Int>,
        refundCategory: String? = null
    ) = TransactionWithSplits(
        transaction = TransactionEntity(
            id = id,
            amount = amount.toBigDecimal(),
            merchantName = "Test $id",
            category = category,
            transactionType = if (refundCategory == null) TransactionType.EXPENSE else TransactionType.INCOME,
            dateTime = LocalDateTime.of(2026, 10, 1, 12, 0),
            transactionHash = "test-$id",
            budgetImpactType = refundCategory?.let { BudgetImpactType.DEDUCT_SPENT },
            budgetCategory = refundCategory
        ),
        splits = splits.map { (name, part) -> TransactionSplitEntity(transactionId = id, category = name, amount = part.toBigDecimal()) }
    )
}
