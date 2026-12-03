package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubscriptionRecognitionTest {
    private val zone = TimeZone.UTC

    @Test
    fun matchingRequiresTheSameMerchantCurrencyAndFundingAccountWithinTheWindow() {
        val due = on(3, 31)
        val bill = SharedSubscriptionEntity(
            merchantName = "Test Media", amountMinor = 1_005, currency = "JOD",
            bankName = "Test Bank", accountLast4 = "4242", billingCadence = "MONTHLY",
            billingAnchorDay = 31, nextPaymentEpochMillis = due, createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val evidence = charge(1, 3, 31).copy(merchantName = "TEST-MEDIA")
        assertTrue(SubscriptionRecognition.duePayment(bill, evidence, zone))
        assertFalse(SubscriptionRecognition.duePayment(bill.copy(direction = "INCOME"), evidence, zone))
        assertFalse(SubscriptionRecognition.duePayment(bill, evidence.copy(currency = "USD"), zone))
        assertFalse(SubscriptionRecognition.duePayment(bill, evidence.copy(merchantName = "Test Media Extra"), zone))
        assertFalse(SubscriptionRecognition.duePayment(bill, evidence.copy(accountLast4 = null), zone))
        assertFalse(SubscriptionRecognition.duePayment(bill, evidence.copy(occurredAtEpochMillis = on(3, 24)), zone))
        assertFalse(SubscriptionRecognition.duePayment(bill.copy(lastPaidAtEpochMillis = due), evidence, zone))
    }

    @Test
    fun cycleAnchorReturnsToTheThirtyFirstAfterAShortMonth() {
        val next = SubscriptionRecognition.nextDue(on(2, 28), "MONTHLY", 31, zone)
        assertEquals(on(3, 31), next)
        assertEquals(on(4, 7), SubscriptionRecognition.nextDue(on(3, 31), "WEEKLY", null, zone))
        assertFalse(SubscriptionRecognition.canMarkManuallyPaid(on(4, 30), on(3, 31), "MONTHLY", on(3, 31), zone))
        assertTrue(SubscriptionRecognition.canMarkManuallyPaid(on(4, 30), on(3, 31), "MONTHLY", on(4, 28), zone))
    }

    @Test
    fun repeatedMonthEndChargesSuggestOnlyUntrackedSameCurrencySubscriptions() {
        val history = listOf(charge(1, 1, 31), charge(2, 2, 28), charge(3, 3, 31))
        val today = LocalDate(2026, 4, 3)
        val suggestion = SubscriptionRecognition.suggestions(history, emptyList(), zone, today).single()
        assertEquals("MONTHLY", suggestion.cadence)
        assertEquals(31, suggestion.anchorDay)
        assertEquals(on(4, 30), suggestion.nextDueEpochMillis)
        assertEquals(listOf(1L, 2L, 3L), suggestion.charges.map { it.id })
        val existing = SharedSubscriptionEntity(
            merchantName = "Test Media", amountMinor = 1_005, currency = "JOD",
            state = "PAUSED", createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        assertTrue(SubscriptionRecognition.suggestions(history, listOf(existing), zone, today).isEmpty())
        assertEquals(listOf(suggestion), SubscriptionRecognition.suggestions(history, listOf(existing.copy(direction = "INCOME")), zone, today))
        assertTrue(SubscriptionRecognition.suggestions(history.map { it.copy(category = "Groceries") }, emptyList(), zone, today).isEmpty())
        assertTrue(SubscriptionRecognition.suggestions(history.mapIndexed { index, row ->
            if (index == 0) row.copy(currency = "USD") else row
        }, emptyList(), zone, today).isEmpty())
    }

    @Test
    fun anInterveningSamePricePurchaseIsNotASubscriptionAndPriceChangesStayBounded() {
        val history = listOf(charge(1, 1, 31), charge(2, 2, 28), charge(3, 3, 20), charge(4, 3, 31))
        assertTrue(SubscriptionRecognition.suggestions(history, emptyList(), zone, LocalDate(2026, 4, 3)).isEmpty())
        assertTrue(SubscriptionRecognition.plausiblePriceChange(1_005, 1_006))
        assertFalse(SubscriptionRecognition.plausiblePriceChange(1_005, 1_005))
        assertFalse(SubscriptionRecognition.plausiblePriceChange(1_005, 2_011))
        assertTrue(SubscriptionRecognition.plausiblePriceChange(Long.MAX_VALUE, Long.MAX_VALUE - 1))
    }

    private fun charge(id: Long, month: Int, day: Int) = SubscriptionCharge(
        id, "Test Media", 1_005, "JOD", "Entertainment", "Test Bank", "4242", on(month, day)
    )

    private fun on(month: Int, day: Int): Long =
        LocalDate(2026, month, day).atStartOfDayIn(zone).toEpochMilliseconds()
}
