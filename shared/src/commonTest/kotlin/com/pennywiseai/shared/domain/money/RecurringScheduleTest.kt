package com.pennywiseai.shared.domain.money

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecurringScheduleTest {
    @Test
    fun monthlyAnchorRecoversAfterFebruary() {
        val february = RecurringSchedule.due(
            LocalDate(2028, 1, 31), LocalDate(2028, 2, 29), RecurringCadence.MONTHLY, 31
        )
        assertEquals(RecurringOccurrence(LocalDate(2028, 2, 29), LocalDate(2028, 3, 31)), february)
    }

    @Test
    fun severalMissedWeeksProduceOneOccurrenceOnTheAnchoredWeekday() {
        val plan = RecurringSchedule.due(
            LocalDate(2026, 5, 4), LocalDate(2026, 5, 20), RecurringCadence.WEEKLY, 1
        )
        assertEquals(RecurringOccurrence(LocalDate(2026, 5, 18), LocalDate(2026, 5, 25)), plan)
        assertNull(RecurringSchedule.due(LocalDate(2026, 5, 25), LocalDate(2026, 5, 20), RecurringCadence.DAILY, 1))
    }

    @Test
    fun theMonthlyAnchorStartsAfterTheMonthOfTheExplicitFirstDate() {
        val plan = RecurringSchedule.due(
            LocalDate(2026, 7, 22), LocalDate(2026, 8, 3), RecurringCadence.MONTHLY, 31
        )
        assertEquals(RecurringOccurrence(LocalDate(2026, 7, 22), LocalDate(2026, 8, 31)), plan)
    }
}
