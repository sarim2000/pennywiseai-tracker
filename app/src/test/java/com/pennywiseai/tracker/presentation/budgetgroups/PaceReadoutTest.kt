package com.pennywiseai.tracker.presentation.budgetgroups

import com.pennywiseai.tracker.data.repository.PaceLines
import com.pennywiseai.tracker.data.repository.plannedPace
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PaceReadoutTest {
    @Test
    fun `pace keeps actual amounts and the full window plan in decimal precision`() {
        val lines = PaceLines(3)
        lines.add("Groceries", 0, "0.100".toBigDecimal())
        lines.add("Groceries", 1, "0.200".toBigDecimal())
        assertEquals("0.300".toBigDecimal(), lines.cumulative(2).last())
        val plan = plannedPace("1.000".toBigDecimal(), windowDays = 3, daysElapsed = 3)
        assertEquals(0, "1.000".toBigDecimal().compareTo(plan.last()))
    }

    @Test
    fun `pace readout keeps the budget currency precision and uses the window date`() {
        val start = LocalDate.of(2026, 11, 28)
        val day = paceDay(start, 3, "10.125".toBigDecimal(), "10.123".toBigDecimal(), "JOD")
        assertEquals(LocalDate.of(2026, 12, 1), day.date)
        assertEquals("10.125".toBigDecimal(), day.spent)
        assertEquals("10.123".toBigDecimal(), day.plan)
        assertEquals("0.002".toBigDecimal(), day.gap)
        val formatted = CurrencyFormatter.formatCurrency(day.gap, "JOD")
        assertTrue(formatted, formatted.contains("JD") && formatted.contains("0.002"))
    }

    @Test
    fun `gap uses the same minor units as the displayed figures`() {
        val start = LocalDate.of(2026, 11, 28)
        val day = paceDay(start, 0, "100.004".toBigDecimal(), "100.002".toBigDecimal(), "JPY")
        assertEquals("100.00".toBigDecimal(), day.spent)
        assertEquals(0, day.gap.signum())

        val previous = AmountPrivacy.hidden
        try {
            AmountPrivacy.hidden = true
            assertEquals(AmountPrivacy.MASK, CurrencyFormatter.formatCurrency(day.spent, "JPY"))
        } finally {
            AmountPrivacy.hidden = previous
        }
    }
}
