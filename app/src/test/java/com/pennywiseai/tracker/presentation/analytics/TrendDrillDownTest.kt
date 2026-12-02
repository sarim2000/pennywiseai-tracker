package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.TimePeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** Where a tapped Analytics figure opens Transactions: its own days, or the view's period, plus every filter. */
class TrendDrillDownTest {
    private val nov = LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 30)
    private val state = AnalyticsUiState(
        currency = "JOD",
        period = TimePeriod.THIS_MONTH,
        dateRange = nov,
        typeFilter = TransactionTypeFilter.EXPENSE,
        categoryFilter = "Food",
        accountFilter = "Bank_1234",
        tagFilter = "Trip"
    )

    @Test
    fun `a day opens as a one-day custom range and keeps every filter`() {
        val day = LocalDate.of(2026, 11, 14)
        val drill = daysDrillDown(day).inScopeOf(state)
        assertEquals("CUSTOM", drill.period)
        assertEquals(day.toEpochDay(), drill.startDateEpochDay)
        assertEquals(day.toEpochDay(), drill.endDateEpochDay)
        assertEquals("Food", drill.category)
        assertEquals("Bank_1234", drill.account)
        assertEquals("Trip", drill.tag)
        assertEquals("EXPENSE", drill.type)
        assertEquals("JOD", drill.currency)
    }

    @Test
    fun `a day keeps its own range under a custom Analytics period`() {
        val custom = state.copy(period = TimePeriod.CUSTOM, dateRange = LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 6, 30))
        val day = LocalDate.of(2026, 3, 2)
        val drill = daysDrillDown(day).inScopeOf(custom)
        assertEquals(day.toEpochDay(), drill.startDateEpochDay)
        assertEquals(day.toEpochDay(), drill.endDateEpochDay)
    }

    @Test
    fun `a group without days takes the view's period`() {
        val drill = TransactionsDrillDown(merchant = "Cafe").inScopeOf(state)
        assertEquals("THIS_MONTH", drill.period)
        assertNull(drill.startDateEpochDay)
        assertNull(drill.endDateEpochDay)
        assertEquals("Cafe", drill.merchant)
    }

    @Test
    fun `a group under a custom period takes its range`() {
        val range = LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 6, 30)
        val drill = TransactionsDrillDown(category = "Fuel").inScopeOf(state.copy(period = TimePeriod.CUSTOM, dateRange = range))
        assertEquals("CUSTOM", drill.period)
        assertEquals(range.first.toEpochDay(), drill.startDateEpochDay)
        assertEquals(range.second.toEpochDay(), drill.endDateEpochDay)
        assertEquals("Fuel", drill.category)
    }

    @Test
    fun `a row's own tag joins the filter tag`() {
        val drill = TransactionsDrillDown(tag = "Work").inScopeOf(state)
        assertEquals("Trip", drill.tag)
        assertEquals("Work", drill.alsoTag)
    }

    @Test
    fun `a month bucket covers its days within the trend`() {
        val span = LocalDate.of(2026, 4, 1)..LocalDate.of(2026, 11, 14)
        assertEquals(
            LocalDate.of(2026, 6, 1) to LocalDate.of(2026, 6, 30),
            trendBucketDays(LocalDate.of(2026, 6, 1), BarGranularity.MONTH, span)
        )
        // The running month stops where the trend does (today).
        assertEquals(
            LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 14),
            trendBucketDays(LocalDate.of(2026, 11, 1), BarGranularity.MONTH, span)
        )
    }

    @Test
    fun `a year bucket is cut to the trend's first and last day`() {
        val span = LocalDate.of(2024, 3, 1)..LocalDate.of(2026, 11, 14)
        assertEquals(
            LocalDate.of(2024, 3, 1) to LocalDate.of(2024, 12, 31),
            trendBucketDays(LocalDate.of(2024, 1, 1), BarGranularity.YEAR, span)
        )
        assertEquals(
            LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 11, 14),
            trendBucketDays(LocalDate.of(2026, 1, 1), BarGranularity.YEAR, span)
        )
    }

    @Test
    fun `a day bucket is that day`() {
        val day = LocalDate.of(2026, 2, 28)
        assertEquals(day to day, trendBucketDays(day, BarGranularity.DAY, LocalDate.of(2026, 1, 1)..LocalDate.of(2026, 12, 31)))
    }
}
