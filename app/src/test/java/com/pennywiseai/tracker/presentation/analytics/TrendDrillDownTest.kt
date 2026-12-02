package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.ui.components.ScopedChartDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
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
        tagFilter = "Trip",
        profileId = 2L,
        dailyTrend = (1..30).map { BalancePoint(LocalDate.of(2026, 11, it).atStartOfDay(), BigDecimal.ONE, "JOD") }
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
        assertEquals(2L, drill.profileId)
        assertTrue(drill.currencyOnly)
    }

    @Test
    fun `a unified view's drill-down lists every currency, converted`() {
        val drill = daysDrillDown(LocalDate.of(2026, 11, 14)).inScopeOf(state.copy(isUnifiedMode = true))
        assertFalse(drill.currencyOnly)
        assertTrue(drill.unifiedCurrencyPinned)
        assertEquals("JOD", drill.currency)
    }

    @Test
    fun `a selection survives saving and holds while its view does`() {
        val scope = state.selectionScope(ChartType.HEATMAP)
        val day = LocalDate.of(2026, 11, 14)
        val restored = ScopedChartDate.decode(ScopedChartDate(day, scope).encode())
        assertEquals(day, restored?.trendDayIn(state, scope))
    }

    @Test
    fun `a selection from another view is dropped`() {
        val selection = ScopedChartDate(LocalDate.of(2026, 11, 14), state.selectionScope(ChartType.HEATMAP))
        listOf(
            state.copy(currency = "USD"),
            state.copy(isUnifiedMode = true),
            state.copy(profileId = null),
            state.copy(categoryFilter = null),
            state.copy(period = TimePeriod.LAST_MONTH),
            state.copy(dateRange = LocalDate.of(2026, 10, 1) to LocalDate.of(2026, 10, 31))
        ).forEach { other ->
            assertNull(other.toString(), selection.trendDayIn(other, other.selectionScope(ChartType.HEATMAP)))
        }
        assertNull(selection.trendDayIn(state, state.selectionScope(ChartType.LINE)))
    }

    @Test
    fun `a selected day the trend no longer holds is dropped`() {
        val scope = state.selectionScope(ChartType.HEATMAP)
        assertNull(ScopedChartDate(LocalDate.of(2026, 12, 1), scope).trendDayIn(state, scope))
        assertNull(ScopedChartDate.decode(null))
        assertNull(ScopedChartDate.decode("not a day"))
    }

    @Test
    fun `scope distinguishes a null filter from a tag named null`() {
        val unfiltered = state.copy(tagFilter = null)
        val selection = ScopedChartDate(LocalDate.of(2026, 11, 14), unfiltered.selectionScope())
        assertNull(selection.dayIn(state.copy(tagFilter = "null").selectionScope()))
        assertNull(selection.dayIn(unfiltered.selectionScope(grouping = AnalyticsGroupBy.CATEGORY)))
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
