package com.pennywiseai.tracker.domain.spending

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

class OneOffsTest {

    private fun d(s: String) = BigDecimal(s)
    private fun daily(days: Int, amount: String) = (1..days).map { Payment("Shop ${it % 4}", d(amount)) }

    private fun projected(payments: List<Payment>, elapsed: Int, total: Int = 30) =
        projectedSpend(payments.sumOf { it.amount }, oneOffTotal(payments, elapsed), elapsed, total)

    @Test
    fun `rent counts once and daily spending carries on`() {
        // 20000 + 300 a day for 30 days, not (20000 + 3000) × 3.
        assertEquals(d("29000"), projected(daily(10, "300") + Payment("Landlord", d("20000")), 10))
    }

    @Test
    fun `several big bills all count once`() {
        val bills = listOf(Payment("Landlord", d("20000")), Payment("School", d("19000")))
        assertEquals(d("48000"), projected(daily(10, "300") + bills, 10))
    }

    @Test
    fun `a lone payment is no pace`() {
        assertEquals(d("20000"), projected(listOf(Payment("Landlord", d("20000"))), 10))
    }

    @Test
    fun `a weekly shop at the same place keeps its pace`() {
        val shops = listOf(Payment("Market", d("3000")), Payment("market ", d("3200")))
        assertEquals(d("0"), oneOffTotal(daily(14, "100") + shops, 14))
    }

    @Test
    fun `similar payments to different shops keep their pace`() {
        assertEquals(d("0"), oneOffTotal((1..5).map { Payment("Cafe $it", d("500")) }, 10))
        assertEquals(d("3000"), projected(listOf(Payment("A", d("500")), Payment("B", d("500"))), 10))
    }

    @Test
    fun `refunds never push the projection under what is spent`() {
        assertEquals(d("5000"), projectedSpend(d("5000"), d("20000"), 10, 30))
        assertEquals(d("-300"), projectedSpend(d("-100"), d("20000"), 10, 30))
    }

    @Test
    fun `nothing spent projects nothing`() {
        assertEquals(d("0"), projected(emptyList(), 10))
    }
}
