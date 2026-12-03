package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.ui.components.BalancePoint
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** How the trend's points are bucketed for the Chart values sheet. */
class BarFrameTest {
    private fun frame(vararg days: String) =
        BarFrame.from(days.map { BalancePoint(LocalDate.parse(it).atStartOfDay(), BigDecimal.TEN, "JOD") }, "JOD")

    @Test
    fun `points on the first of each month are months`() {
        assertEquals(BarGranularity.MONTH, frame("2026-01-01", "2026-02-01", "2026-03-01").granularity)
    }

    @Test
    fun `points on the first of each year are years`() {
        assertEquals(BarGranularity.YEAR, frame("2024-01-01", "2025-01-01", "2026-01-01").granularity)
    }

    @Test
    fun `anything else is days, oldest first`() {
        val frame = frame("2026-03-05", "2026-03-02", "2026-03-03")
        assertEquals(BarGranularity.DAY, frame.granularity)
        assertEquals(listOf(2, 3, 5), frame.bars.map { it.key.dayOfMonth })
    }
}
