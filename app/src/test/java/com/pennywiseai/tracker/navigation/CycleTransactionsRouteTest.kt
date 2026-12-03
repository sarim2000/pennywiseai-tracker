package com.pennywiseai.tracker.navigation

import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.insights.CycleDrillDown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** An Insights cycle bar's "See transactions" opens exactly the figures it was worked out from. */
class CycleTransactionsRouteTest {
    private val cycle = CycleDrillDown(
        currency = "JOD",
        start = LocalDate.of(2026, 9, 25),
        end = LocalDate.of(2026, 10, 24),
        type = TransactionTypeFilter.SPENDING,
        profileId = 3L,
    )

    @Test
    fun `a 25th to 24th cycle opens its days in its own currency and type view`() {
        val list = cycleTransactions(cycle)
        assertEquals(TimePeriod.CUSTOM.name, list.period)
        assertEquals(LocalDate.of(2026, 9, 25).toEpochDay(), list.startDate)
        assertEquals(LocalDate.of(2026, 10, 24).toEpochDay(), list.endDate)
        // Never converted, and no fallback to another currency on a quiet cycle.
        assertEquals("JOD" to true, list.currency to list.currencyOnly)
        assertEquals(TransactionTypeFilter.SPENDING.name, list.type)
        assertNull(list.category)
    }

    @Test
    fun `the list keeps to the profile the bar was worked out in, or to every profile`() {
        val one = cycleTransactions(cycle)
        assertTrue(one.profilePinned)
        assertEquals(3L, one.profileId)
        assertFalse(one.allProfiles)

        val all = cycleTransactions(cycle.copy(profileId = null))
        assertTrue(all.profilePinned)
        assertNull(all.profileId)
    }
}
