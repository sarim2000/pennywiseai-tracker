package com.pennywiseai.tracker.data.database.entity

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Locks in [RecurringTransactionEntity.nextDueAfter] — specifically that a
 * monthly template anchored to a high day-of-month does NOT drift after a short
 * month (the bug the re-anchoring fix addresses, #706).
 */
class RecurringTransactionEntityTest {

    private fun template(
        frequency: RecurringFrequency,
        dayOfMonth: Int? = null,
        dayOfWeek: Int? = null,
    ) = RecurringTransactionEntity(
        merchantName = "Rent",
        frequency = frequency,
        dayOfMonth = dayOfMonth,
        dayOfWeek = dayOfWeek,
    )

    @Test
    fun `monthly day-31 clamps for a short month but does not drift afterward`() {
        val t = template(RecurringFrequency.MONTHLY, dayOfMonth = 31)

        val feb = t.nextDueAfter(LocalDate.of(2026, 1, 31))
        assertEquals("Jan 31 -> Feb 28 (clamped)", LocalDate.of(2026, 2, 28), feb)

        // Re-anchored to the 31st, NOT Mar 28 (which plain plusMonths would give).
        val mar = t.nextDueAfter(feb)
        assertEquals("Feb 28 -> Mar 31 (re-anchored, no drift)", LocalDate.of(2026, 3, 31), mar)

        val apr = t.nextDueAfter(mar)
        assertEquals("Mar 31 -> Apr 30 (clamped)", LocalDate.of(2026, 4, 30), apr)
    }

    @Test
    fun `weekly preserves the weekday`() {
        val t = template(RecurringFrequency.WEEKLY, dayOfWeek = 3)
        val start = LocalDate.of(2026, 1, 7) // a Wednesday
        val next = t.nextDueAfter(start)
        assertEquals(LocalDate.of(2026, 1, 14), next)
        assertEquals(start.dayOfWeek, next.dayOfWeek)
    }

    @Test
    fun `dueOccurrencesThrough counts every missed cycle`() {
        val weekly = template(RecurringFrequency.WEEKLY, dayOfWeek = 1)
            .copy(nextDueDate = LocalDate.of(2026, 5, 4))

        // May 4, 11 and 18 are due by May 20; May 25 is not.
        assertEquals(3, weekly.dueOccurrencesThrough(LocalDate.of(2026, 5, 20)))
        // Nothing due yet.
        assertEquals(0, weekly.dueOccurrencesThrough(LocalDate.of(2026, 5, 3)))
    }

    @Test
    fun `dueOccurrencesThrough keeps the monthly anchor while counting`() {
        val monthly = template(RecurringFrequency.MONTHLY, dayOfMonth = 31)
            .copy(nextDueDate = LocalDate.of(2026, 1, 31))

        // Jan 31 and Feb 28 (clamped) are due by Mar 15; Mar 31 is not.
        assertEquals(2, monthly.dueOccurrencesThrough(LocalDate.of(2026, 3, 15)))
    }

    @Test
    fun `daily steps by one day`() {
        val t = template(RecurringFrequency.DAILY)
        assertEquals(LocalDate.of(2026, 3, 1), t.nextDueAfter(LocalDate.of(2026, 2, 28)))
    }
}
