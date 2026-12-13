package com.pennywiseai.tracker.worker

import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.repository.BudgetGroupSpending
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class BudgetThresholdAlertEvaluatorTest {

    private fun budgetSpending(
        id: Long,
        name: String,
        totalBudget: String,
        totalActual: String,
        pctUsed: Float,
        windowStart: LocalDate = LocalDate.of(2026, 11, 1)
    ): BudgetGroupSpending {
        val budget = BudgetEntity(
            id = id,
            name = name,
            limitAmount = BigDecimal(totalBudget),
            periodType = BudgetPeriodType.MONTHLY,
            startDate = windowStart,
            endDate = windowStart.plusMonths(1).minusDays(1)
        )
        val budgetWithCategories = BudgetWithCategories(budget, emptyList())
        val budgetDecimal = BigDecimal(totalBudget)
        val actualDecimal = BigDecimal(totalActual)
        val remaining = (budgetDecimal - actualDecimal).max(BigDecimal.ZERO)
        return BudgetGroupSpending(
            group = budgetWithCategories,
            categorySpending = emptyList(),
            totalBudget = budgetDecimal,
            totalActual = actualDecimal,
            remaining = remaining,
            percentageUsed = pctUsed,
            dailyAllowance = BigDecimal.ZERO,
            daysRemaining = 10,
            daysElapsed = 20,
            windowStart = windowStart
        )
    }

    @Test
    fun `no alerts when spending is below safe percentage`() {
        val spending = budgetSpending(1L, "Food", "1000", "700", 70f)
        val decisions = BudgetThresholdAlertEvaluator.evaluateAlerts(
            groups = listOf(spending),
            safePercent = 80f,
            isNotified = { false }
        )
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun `warning alert generated when spending reaches safe percentage`() {
        val spending = budgetSpending(1L, "Food", "1000", "850", 85f)
        val decisions = BudgetThresholdAlertEvaluator.evaluateAlerts(
            groups = listOf(spending),
            safePercent = 80f,
            isNotified = { false }
        )
        assertEquals(1, decisions.size)
        val decision = decisions.single()
        assertEquals(1L, decision.budgetId)
        assertEquals(BudgetThresholdAlertEvaluator.BudgetAlertDecision.AlertType.WARNING, decision.type)
        assertEquals("1_2026-11-01_warning", decision.cycleKey)
    }

    @Test
    fun `exceeded alert generated when spending is 100 percent or more`() {
        val spending = budgetSpending(2L, "Shopping", "1000", "1100", 110f)
        val decisions = BudgetThresholdAlertEvaluator.evaluateAlerts(
            groups = listOf(spending),
            safePercent = 80f,
            isNotified = { false }
        )
        assertEquals(1, decisions.size)
        val decision = decisions.single()
        assertEquals(2L, decision.budgetId)
        assertEquals(BudgetThresholdAlertEvaluator.BudgetAlertDecision.AlertType.EXCEEDED, decision.type)
        assertEquals("2_2026-11-01_exceeded", decision.cycleKey)
    }

    @Test
    fun `cycle deduplication suppresses repeat alerts in the same cycle window`() {
        val spending = budgetSpending(1L, "Food", "1000", "850", 85f)
        val alreadyNotified = setOf("1_2026-11-01_warning")
        val decisions = BudgetThresholdAlertEvaluator.evaluateAlerts(
            groups = listOf(spending),
            safePercent = 80f,
            isNotified = { key -> key in alreadyNotified }
        )
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun `new cycle window resets deduplication and triggers warning again`() {
        val spendingNextMonth = budgetSpending(
            id = 1L,
            name = "Food",
            totalBudget = "1000",
            totalActual = "850",
            pctUsed = 85f,
            windowStart = LocalDate.of(2026, 12, 1)
        )
        val previousMonthNotified = setOf("1_2026-11-01_warning")
        val decisions = BudgetThresholdAlertEvaluator.evaluateAlerts(
            groups = listOf(spendingNextMonth),
            safePercent = 80f,
            isNotified = { key -> key in previousMonthNotified }
        )
        assertEquals(1, decisions.size)
        assertEquals("1_2026-12-01_warning", decisions.single().cycleKey)
    }
}
