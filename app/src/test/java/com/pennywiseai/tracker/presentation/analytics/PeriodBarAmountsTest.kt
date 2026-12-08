package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDateTime

class PeriodBarAmountsTest {
    @Test
    fun `an unrelated expense cannot make a filtered bar selectable`() = runBlocking {
        val rows = listOf(row("Transport", TransactionType.EXPENSE), row("Food", TransactionType.INCOME))
        val spend = periodNetSpend(rows, TransactionTypeFilter.EXPENSE, setOf("Food"), emptyMap()) { it.amount }
        assertEquals(BigDecimal.ZERO, spend.total)
        assertFalse(spend.hasVisibleRows)
    }

    @Test
    fun `a net zero bar with qualifying rows stays selectable`() = runBlocking {
        val rows = listOf(row("Food", TransactionType.EXPENSE), row("Food", TransactionType.INCOME, refund = true))
        val spend = periodNetSpend(rows, TransactionTypeFilter.EXPENSE, setOf("Food"), emptyMap()) { it.amount }
        assertEquals(BigDecimal.ZERO, spend.total)
        assertTrue(spend.hasVisibleRows)
    }

    @Test
    fun `refund-only period has a forecast value but no drill-down rows`() = runBlocking {
        val rows = listOf(row("Food", TransactionType.INCOME, refund = true))
        val spend = periodNetSpend(rows, TransactionTypeFilter.EXPENSE, null, emptyMap()) { it.amount }
        assertEquals(BigDecimal.ZERO, spend.total)
        assertFalse(spend.hasVisibleRows)
    }

    @Test
    fun `period comparison keeps large percentages exact`() {
        assertEquals(BigInteger("2499999900"), periodChangePercent(BigDecimal("25000"), BigDecimal("0.001")))
    }

    private fun row(category: String, type: TransactionType, refund: Boolean = false) = TransactionWithSplits(
        transaction = TransactionEntity(
            amount = BigDecimal.TEN,
            currency = "JOD",
            merchantName = "Demo Store",
            category = category,
            transactionType = type,
            dateTime = LocalDateTime.of(2026, 10, 1, 9, 0),
            transactionHash = "$category-$type",
            budgetCategory = category.takeIf { refund },
            budgetImpactType = BudgetImpactType.DEDUCT_SPENT.takeIf { refund }
        ),
        splits = emptyList()
    )
}
