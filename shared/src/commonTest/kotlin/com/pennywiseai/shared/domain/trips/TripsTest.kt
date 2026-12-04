package com.pennywiseai.shared.domain.trips

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.SpendingPeriod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TripsTest {
    private val day = 86_400_000L
    private val start = 1_000_000_000_000L

    private fun row(
        id: Long,
        amountMinor: Long,
        type: String = "EXPENSE",
        currency: String = "JOD",
        at: Long = start,
        refund: Boolean = false,
        excluded: Boolean = false
    ) = SharedRecentTransactionItem(
        transactionId = id, merchantName = "Test Shop", category = "Travel", amountMinor = amountMinor,
        currency = currency, transactionType = type, occurredAtEpochMillis = at, note = null,
        bankName = null, accountLast4 = null, isRefund = refund, excludedFromAnalytics = excluded
    )

    @Test
    fun aTripInTwoCurrenciesHasTwoTotalsNeverOneSum() {
        val spent = Trips.spent(
            listOf(
                row(1, 2_500, currency = "USD"),
                row(2, 10_005, currency = "JOD"),
                row(3, 20_000, currency = "JOD"),
                row(4, 1_000_000, currency = "INR")
            )
        )
        // By currency code: 10,000.00 INR isn't "more" than 30.005 JOD.
        assertEquals(listOf(CurrencyTotal("INR", 1_000_000), CurrencyTotal("JOD", 30_005), CurrencyTotal("USD", 2_500)), spent)
    }

    @Test
    fun cardSpendCountsARefundComesOffAndIncomeTransfersAndExcludedRowsDont() {
        val spent = Trips.spent(
            listOf(
                row(1, 10_000),
                row(2, 3_000, type = "CREDIT"),
                row(3, 1_500, type = "INCOME", refund = true),
                row(4, 50_000, type = "INCOME"),
                row(5, 7_000, type = "TRANSFER"),
                row(6, 9_000, excluded = true)
            )
        )
        assertEquals(listOf(CurrencyTotal("JOD", 11_500)), spent)
    }

    @Test
    fun aTripWithNothingThatCountsHasNoTotal() {
        assertTrue(Trips.spent(emptyList()).isEmpty())
        assertTrue(Trips.spent(listOf(row(1, 50_000, type = "INCOME"))).isEmpty())
    }

    @Test
    fun aTripMayBeUndatedOrOpenEndedAndTheLastDayIsNotBeforeTheFirst() {
        assertNull(Trips.tripProblem("Test Trip", null, null))
        assertNull(Trips.tripProblem("Test Trip", start, start)) // a one-day trip
        assertNull(Trips.tripProblem("Test Trip", start, start + 3 * day))
        assertEquals("Give the trip a name.", Trips.tripProblem("  ", null, null))
        assertNull(Trips.tripProblem("Test Trip", start, null, automaticAssignment = true))
        assertEquals("Pick the first day of the trip.", Trips.tripProblem("Test Trip", null, start))
        assertEquals("Pick the first day of the trip.", Trips.tripProblem("Test Trip", null, null, automaticAssignment = true))
        assertEquals("The last day can't be before the first.", Trips.tripProblem("Test Trip", start, start - day))
    }

    @Test
    fun automaticWindowsAreInclusiveAndOnlyOrdinaryMoneyOutQualifies() {
        assertTrue(Trips.dayInWindow(start, start, start))
        assertFalse(Trips.dayInWindow(start, start, start + day))
        assertTrue(Trips.dayInWindow(start, null, start + day))
        assertFalse(Trips.windowsOverlap(start, start, start + day, null))
        assertTrue(Trips.windowsOverlap(start, null, start + day, start + day))
        assertTrue(Trips.automaticCandidate("EXPENSE", false))
        assertTrue(Trips.automaticCandidate("CREDIT", false))
        assertFalse(Trips.automaticCandidate("INCOME", false))
        assertFalse(Trips.automaticCandidate("EXPENSE", true))
    }

    @Test
    fun datesSuggestRowsInsideThemButNeverTransfersOrRowsAlreadyInATrip() {
        // The trip's days, both included: the caller passes [first day, the day after the last).
        val days = SpendingPeriod(start, start + 3 * day)
        val rows = listOf(
            row(1, 100, at = start),
            row(2, 200, at = start + 3 * day - 1),
            row(3, 300, at = start + 3 * day), // the day after
            row(4, 400, at = start - 1), // the day before
            row(5, 500, type = "TRANSFER", at = start + day),
            row(6, 600, at = start + day), // in another trip
            row(7, 700, type = "INCOME", at = start + day)
        )
        val candidates = Trips.candidates(rows, days, inATrip = setOf(6L))
        assertEquals(listOf(2L, 7L, 1L), candidates.map { it.transactionId })
    }

    @Test
    fun spendingAndRefundsStartTickedOtherIncomeAndExcludedRowsDont() {
        assertTrue(Trips.suggested(row(1, 100)))
        assertTrue(Trips.suggested(row(2, 100, type = "CREDIT")))
        assertTrue(Trips.suggested(row(3, 100, type = "INCOME", refund = true)))
        assertFalse(Trips.suggested(row(4, 100, type = "INCOME")))
        assertFalse(Trips.suggested(row(5, 100, excluded = true)))
        assertFalse(Trips.canJoin("TRANSFER"))
        assertTrue(Trips.canJoin("EXPENSE"))
    }
}
