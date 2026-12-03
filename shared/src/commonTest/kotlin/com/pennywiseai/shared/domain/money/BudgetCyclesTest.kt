package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun rolloverIsBoundedAndNeverUsesEarlierCarry() {
        assertEquals(0L, BudgetCycles.rollover(1_005, null))
        assertEquals(100L, BudgetCycles.rollover(1_005, 905))
        assertEquals(-1_005L, BudgetCycles.rollover(1_005, 5_200))
        assertEquals(0L, BudgetCycles.effectiveLimit(1_005, -1_005))
    }

    private fun moment(month: Int, day: Int) = LocalDate(2026, month, day).atStartOfDayIn(zone).toEpochMilliseconds()
}
