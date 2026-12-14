package com.pennywiseai.tracker.presentation.insights

import com.pennywiseai.tracker.domain.review.CycleTotal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class IncomeSpendChartTest {
    private fun cycle(month: Int, income: String, spent: String, byCategory: Map<String, BigDecimal> = emptyMap()): CycleTotal {
        val start = LocalDate.of(2026, month, 1)
        return CycleTotal(start, start.plusMonths(1).minusDays(1), BigDecimal(income), BigDecimal(spent), byCategory)
    }

    @Test
    fun `a cycle keeps what its income leaves after spending`() {
        assertEquals(BigDecimal("320"), cycle(10, income = "1200", spent = "880").saved)
    }

    @Test
    fun `a cycle that spent past its income reads negative`() {
        assertEquals(BigDecimal("-50"), cycle(10, income = "500", spent = "550").saved)
    }

    @Test
    fun `a cycle without income has nothing to keep, not a loss`() {
        assertNull(cycle(10, income = "0", spent = "550").saved)
    }

    @Test
    fun `the chart needs income in some cycle`() {
        assertFalse(showsIncomeAndSpending(listOf(cycle(9, "0", "400"), cycle(10, "0", "550"))))
        assertTrue(showsIncomeAndSpending(listOf(cycle(9, "0", "400"), cycle(10, "1200", "550"))))
    }

    @Test
    fun `one cycle alone is no trend`() {
        assertFalse(showsIncomeAndSpending(listOf(cycle(9, "0", "0"), cycle(10, "1200", "550"))))
    }

    @Test
    fun `a fully refunded cycle still counts as one with rows`() {
        val refunded = cycle(9, "0", "0", byCategory = mapOf("Food" to BigDecimal.ZERO))
        assertTrue(showsIncomeAndSpending(listOf(refunded, cycle(10, "1200", "550"))))
    }

    @Test
    fun `an overspend that abbreviates to zero takes no minus`() {
        assertFalse(roundsBelowZero(BigDecimal("-0.40")))
        assertTrue(roundsBelowZero(BigDecimal("-0.60")))
        assertFalse(roundsBelowZero(BigDecimal("941.46")))
    }

    @Test
    fun `both series share one scale`() {
        val max = BigDecimal("1200")
        assertEquals(1f, barFraction(BigDecimal("1200"), max), 0f)
        assertEquals(0.5f, barFraction(BigDecimal("600"), max), 0f)
    }

    @Test
    fun `nothing to draw fills nothing`() {
        assertEquals(0f, barFraction(BigDecimal.ZERO, BigDecimal("1200")), 0f)
        assertEquals(0f, barFraction(BigDecimal("10"), BigDecimal.ZERO), 0f)
    }
}
