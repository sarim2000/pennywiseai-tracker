package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.ui.components.BalanceBucket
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
    fun `left-out accounts carry over, except into one account's own rows`() {
        val without = state.copy(accountFilter = null, leftOutAccounts = setOf("Bank_1234"))
        assertEquals(setOf("Bank_1234"), TransactionsDrillDown(category = "Food").inScopeOf(without).leftOutAccounts)
        assertEquals(emptySet<String>(), TransactionsDrillDown(account = "Bank_9999").inScopeOf(without).leftOutAccounts)
        assertFalse(without.selectionScope() == without.copy(leftOutAccounts = emptySet()).selectionScope())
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
    fun `a focused parent's own slice excludes children but the child slice keeps its category`() {
        val focused = state.copy(categoryFilterChildren = setOf("Dining", "Groceries"))
        val direct = focused.categoryDrillDown("Food").inScopeOf(focused)
        val child = focused.categoryDrillDown("Dining").inScopeOf(focused)

        assertEquals(listOf("Dining", "Groceries"), direct.excludedCategories)
        assertEquals("Dining", child.category)
        assertTrue(child.excludedCategories.isEmpty())
        assertEquals(state.accountFilter, child.account)
        assertEquals(state.tagFilter, child.tag)
    }

    @Test
    fun `scope distinguishes a null filter from a tag named null`() {
        val unfiltered = state.copy(tagFilter = null)
        val selection = ScopedChartDate(LocalDate.of(2026, 11, 14), unfiltered.selectionScope())
        assertNull(selection.dayIn(state.copy(tagFilter = "null").selectionScope()))
        assertNull(selection.dayIn(unfiltered.selectionScope(grouping = AnalyticsGroupBy.CATEGORY)))
    }

    @Test
    fun `a hero period holds while its view and chart do, whatever the trend chart`() {
        val oct = PeriodSpend(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), BigDecimal.TEN, true)
        val withHistory = state.copy(
            periodHistory = PeriodHistory(
                PeriodKind.CYCLE, "JOD", listOf(oct, PeriodSpend(nov.first, nov.second, BigDecimal.ONE, true)), null
            )
        )
        val scope = withHistory.selectionScope()
        val selection = ScopedChartDate.decode(ScopedChartDate(oct.start, scope).encode())
        assertEquals(oct.start, selection?.periodIn(withHistory, scope))
        // A filter change, a period the chart doesn't hold, or a lone bar (no chart) drops it.
        val filtered = withHistory.copy(categoryFilter = null)
        assertNull(selection?.periodIn(filtered, filtered.selectionScope()))
        assertNull(ScopedChartDate(LocalDate.of(2026, 9, 1), scope).periodIn(withHistory, scope))
        val lone = withHistory.copy(periodHistory = withHistory.periodHistory?.copy(periods = listOf(oct)))
        assertNull(selection?.periodIn(lone, scope))
        // A bar that lost its rows can't be selected, so a saved selection of it goes too.
        val emptied = withHistory.copy(
            periodHistory = withHistory.periodHistory?.copy(
                periods = listOf(oct.copy(amount = BigDecimal.ZERO, hasData = false)) + withHistory.periodHistory!!.periods.drop(1)
            )
        )
        assertNull(selection?.periodIn(emptied, scope))
    }

    @Test
    fun `a 25th to 24th cycle opens exactly its days with the view's filters`() {
        val cycle = PeriodSpend(LocalDate.of(2026, 9, 25), LocalDate.of(2026, 10, 24), BigDecimal.TEN, true)
        val drill = daysDrillDown(cycle.start, cycle.end).inScopeOf(state)
        assertEquals("CUSTOM", drill.period)
        assertEquals(LocalDate.of(2026, 9, 25).toEpochDay(), drill.startDateEpochDay)
        assertEquals(LocalDate.of(2026, 10, 24).toEpochDay(), drill.endDateEpochDay)
        assertEquals("Food" to "EXPENSE", drill.category to drill.type)
        assertEquals(2L, drill.profileId)
    }

    @Test
    fun `a completed financial year opens April to March, not the year the view shows`() {
        val fy = state.copy(period = TimePeriod.CURRENT_FY, dateRange = LocalDate.of(2026, 4, 1) to LocalDate.of(2027, 3, 31))
        val last = PeriodSpend(LocalDate.of(2025, 4, 1), LocalDate.of(2026, 3, 31), BigDecimal.TEN, true)
        val drill = daysDrillDown(last.start, last.end).inScopeOf(fy)
        assertEquals("CUSTOM", drill.period)
        assertEquals(LocalDate.of(2025, 4, 1).toEpochDay(), drill.startDateEpochDay)
        assertEquals(LocalDate.of(2026, 3, 31).toEpochDay(), drill.endDateEpochDay)
    }

    @Test
    fun `a finished period is compared with the one before, a running one isn't`() {
        val periods = listOf(
            PeriodSpend(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), BigDecimal.ONE, false),
            PeriodSpend(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), BigDecimal.TEN, true),
            PeriodSpend(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), BigDecimal.ONE, true)
        )
        val midNov = LocalDate.of(2026, 11, 14)
        assertNull(comparedPeriod(periods, 2, midNov))
        // Last month shown as the hero's period: finished, so it has a comparison.
        assertEquals(periods[1], comparedPeriod(periods, 2, LocalDate.of(2026, 12, 1)))
        // The one before had no rows: nothing to compare with.
        assertNull(comparedPeriod(periods, 1, midNov))
        assertNull(comparedPeriod(periods, 0, midNov))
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

    @Test
    fun `an averaged line bucket opens its complete range and keeps the trend filters`() {
        val span = LocalDate.of(2026, 11, 4)..LocalDate.of(2027, 1, 14)
        val first = LocalDate.of(2026, 11, 1).atStartOfDay()
        val last = LocalDate.of(2027, 1, 1).atStartOfDay()
        val bucket = BalanceBucket(BalancePoint(first, BigDecimal.ONE, "JOD"), first, last, 3)
        val (start, end) = trendLineDays(bucket, BarGranularity.MONTH, span)
        val drill = daysDrillDown(start, end).inScopeOf(state)
        assertEquals(span.start.toEpochDay(), drill.startDateEpochDay)
        assertEquals(span.endInclusive.toEpochDay(), drill.endDateEpochDay)
        assertEquals("Bank_1234", drill.account)
        assertEquals("JOD", drill.currency)

        val scope = state.selectionScope(ChartType.LINE)
        val selection = ScopedChartDate.decode(ScopedChartDate(first.toLocalDate(), scope).encode())
        assertEquals(first.toLocalDate(), selection?.dayAmong(listOf(bucket), scope))
        assertNull(selection?.dayAmong(emptyList(), scope))
        assertNull(selection?.dayAmong(listOf(bucket), state.selectionScope(ChartType.HEATMAP)))
    }
}
