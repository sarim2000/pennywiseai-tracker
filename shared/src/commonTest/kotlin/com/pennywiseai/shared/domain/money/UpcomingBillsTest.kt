package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedSubscriptionItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UpcomingBillsTest {

    private val day = 86_400_000L

    // Today starts at day 100; the window is today plus the next 29 days.
    private val today = 100 * day
    private val window = SpendingPeriod(today, today + 30 * day)

    private fun subscription(
        id: Long,
        amountMinor: Long,
        due: Long?,
        currency: String = "USD",
        state: String = "ACTIVE",
        name: String = "Service $id",
    ) = SharedSubscriptionItem(
        id = id,
        merchantName = name,
        amountMinor = amountMinor,
        category = null,
        currency = currency,
        state = state,
        nextPaymentEpochMillis = due,
        createdAtEpochMillis = 0L,
    )

    @Test
    fun listsOverdueTodayAndInsideTheWindow_inDueOrder() {
        val result = UpcomingBills.from(
            listOf(
                subscription(1, 1_000, today + 3 * day),
                subscription(2, 2_000, today),
                subscription(3, 3_000, today - 5 * day),
            ),
            window,
        )
        assertEquals(listOf(3L, 2L, 1L), result.bills.map { it.subscriptionId })
        assertEquals(listOf(true, false, false), result.bills.map { it.isOverdue })
    }

    @Test
    fun dueAtTodaysFirstInstantIsNotOverdue_oneMillisecondEarlierIs() {
        val result = UpcomingBills.from(
            listOf(subscription(1, 1_000, today), subscription(2, 1_000, today - 1)),
            window,
        )
        assertEquals(false, result.bills.single { it.subscriptionId == 1L }.isOverdue)
        assertEquals(true, result.bills.single { it.subscriptionId == 2L }.isOverdue)
    }

    @Test
    fun theCutoffIsExclusive() {
        val result = UpcomingBills.from(
            listOf(
                subscription(1, 1_000, window.endEpochMillis - 1),
                subscription(2, 1_000, window.endEpochMillis),
            ),
            window,
        )
        assertEquals(listOf(1L), result.bills.map { it.subscriptionId })
    }

    @Test
    fun undatedAndInactiveSubscriptionsAreLeftOut_undatedActiveOnesAreCounted() {
        val result = UpcomingBills.from(
            listOf(
                subscription(1, 1_000, null),
                subscription(2, 1_000, null, state = "PAUSED"),
                subscription(3, 1_000, today + day, state = "CANCELLED"),
                subscription(4, 1_000, today + day, state = "active"),
            ),
            window,
        )
        assertEquals(listOf(4L), result.bills.map { it.subscriptionId })
        assertEquals(1, result.undatedCount)
    }

    @Test
    fun twoCurrenciesStayTwoTotals() {
        val result = UpcomingBills.from(
            listOf(
                subscription(1, 10_005, today + day, currency = "JOD"),
                subscription(2, 1_299, today + 2 * day, currency = "USD"),
                subscription(3, 5_000, today - day, currency = "JOD"),
            ),
            window,
        )
        assertEquals(
            listOf(CurrencyTotal("JOD", 15_005), CurrencyTotal("USD", 1_299)),
            result.totals,
        )
    }

    @Test
    fun nothingDue_isEmpty() {
        val result = UpcomingBills.from(listOf(subscription(1, 1_000, window.endEpochMillis + day)), window)
        assertTrue(result.bills.isEmpty())
        assertTrue(result.totals.isEmpty())
        assertEquals(0, result.undatedCount)
    }
}
