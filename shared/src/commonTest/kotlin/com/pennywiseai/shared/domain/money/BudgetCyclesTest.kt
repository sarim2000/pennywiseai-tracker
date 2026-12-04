package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BudgetCyclesTest {
    private val zone = TimeZone.of("Asia/Amman")

    private fun fixture(type: String, anchor: Int?) = SharedBudgetEntity(
        name = "Budget fixture",
        limitMinor = 1_005,
        periodType = type,
        startEpochMillis = 1,
        endEpochMillis = 2,
        groupType = "LIMIT",
        createdAtEpochMillis = 0,
        updatedAtEpochMillis = 0,
        repeatAnchor = anchor,
        weekendRegion = "JO"
    )

    @Test
    fun weeklyStartsOnItsIsoAnchorAndLegacyStaysFixed() {
        val today = moment(8, 3)
        val window = BudgetCycles.resolve(fixture("weekly", 1), today, zone)
        assertEquals(SpendingPeriod(moment(8, 3), moment(8, 10)), window)
        assertEquals(SpendingPeriod(1, 2), BudgetCycles.resolve(fixture("weekly", null), today, zone))
    }

    @Test
    fun lastWorkingDayFollowsTheSelectedRegionsFridaySaturdayWeekend() {
        // 31 July 2026 is Friday. In Jordan the cycle begins Thursday.
        val window = BudgetCycles.resolve(fixture("monthly", BudgetCycles.LAST_WORKING_DAY), moment(7, 31), zone)
        assertEquals(SpendingPeriod(moment(7, 30), moment(8, 31)), window)
    }

    @Test
    fun draftLastWorkingDayUsesTheSameRegionalWindowAsTheSavedCycle() {
        val now = moment(7, 31)
        val regionAnchor = BudgetCycles.LAST_WORKING_DAY
        val jordan = BudgetCyclePreview.repeatingWindow("monthly", regionAnchor, "JO", now, zone.id)
        val us = BudgetCyclePreview.repeatingWindow("monthly", regionAnchor, "US", now, zone.id)
        assertEquals(SpendingPeriod(moment(7, 30), moment(8, 31)), jordan)
        assertEquals(SpendingPeriod(moment(7, 31), moment(8, 31)), us)
        assertEquals(BudgetCycles.resolve(fixture("monthly", regionAnchor), now, zone), jordan)
    }

    @Test
    fun draftMonthlyThirtyFirstUsesFebruaryEndAndHasNoOverlappingReset() {
        val reset = moment(2, 28)
        val previous = assertNotNull(BudgetCyclePreview.repeatingWindow("monthly", 31, "JO", reset - 1, zone.id))
        val next = assertNotNull(BudgetCyclePreview.repeatingWindow("monthly", 31, "JO", reset, zone.id))
        assertEquals(SpendingPeriod(moment(1, 31), reset), previous)
        assertEquals(SpendingPeriod(reset, moment(3, 31)), next)
        assertTrue(previous.contains(reset - 1))
        assertFalse(previous.contains(reset))
        assertTrue(next.contains(reset))
    }

    @Test
    fun draftSundayCycleKeepsCivilMidnightAcrossTheSpringClockChange() {
        val newYork = TimeZone.of("America/New_York")
        val start = LocalDate(2026, 3, 8).atStartOfDayIn(newYork).toEpochMilliseconds()
        val end = LocalDate(2026, 3, 15).atStartOfDayIn(newYork).toEpochMilliseconds()
        val preview = BudgetCyclePreview.repeatingWindow("weekly", 7, "US", start, newYork.id)
        assertEquals(SpendingPeriod(start, end), preview)
        assertEquals(167L * 3_600_000L, end - start)
    }

    @Test
    fun draftPreviewDoesNotGuessAnInvalidCadenceOrTimeZone() {
        val now = moment(7, 31)
        assertNull(BudgetCyclePreview.repeatingWindow("weekly", 8, "JO", now, zone.id))
        assertNull(BudgetCyclePreview.repeatingWindow("custom", 1, "JO", now, zone.id))
        assertNull(BudgetCyclePreview.repeatingWindow("monthly", 1, "JO", now, "Fixture/Unknown"))
    }

    @Test
    fun rolloverIsBoundedAndNeverUsesEarlierCarry() {
        assertEquals(0L, BudgetCycles.rollover(1_005, null))
        assertEquals(100L, BudgetCycles.rollover(1_005, 905))
        assertEquals(-1_005L, BudgetCycles.rollover(1_005, 5_200))
        assertEquals(0L, BudgetCycles.effectiveLimit(1_005, -1_005))
    }

    private fun moment(month: Int, day: Int) = LocalDate(2026, month, day).atStartOfDayIn(zone).toEpochMilliseconds()
}
