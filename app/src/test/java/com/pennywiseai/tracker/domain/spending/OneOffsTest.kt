package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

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

    private fun tx(payee: String, amount: String, date: String) = TransactionEntity(
        amount = d(amount), merchantName = payee, category = "Others", transactionType = TransactionType.EXPENSE,
        dateTime = LocalDate.parse(date).atTime(9, 0), currency = "INR", transactionHash = payee + date
    )

    @Test
    fun `last month tells a bill from a weekly shop`() {
        val history = PayeeHistory.before(
            LocalDate.parse("2026-11-01"),
            listOf(
                tx("landlord", "20000", "2026-10-02"),
                tx("Market", "3000", "2026-10-10"), tx("Market", "3100", "2026-10-17"),
                tx("Landlord", "800", "2026-10-05"), tx("Clinic", "300", "2026-10-05"), tx("New shop", "3000", "2026-10-28"), tx("Old", "500", "2026-09-05"),
            )
        )
        fun rhythm(payee: String, amount: String) = history.rhythmOf(tx(payee, amount, "2026-11-03"))
        assertEquals(PayeeRhythm.MONTHLY, rhythm("Landlord", "22000"))
        assertEquals(PayeeRhythm.OFTEN, rhythm("Market", "3000"))
        assertEquals(PayeeRhythm.OFTEN, rhythm("New shop", "3000"))
        // Its usual orders say nothing about a far bigger one.
        assertEquals(PayeeRhythm.UNKNOWN, rhythm("Market", "60000"))
        assertEquals(PayeeRhythm.UNKNOWN, rhythm("Clinic", "9000"))
        assertEquals(PayeeRhythm.UNKNOWN, rhythm("Old", "500"))
        assertEquals(PayeeRhythm.UNKNOWN, rhythm("New", "500"))
    }

    @Test
    fun `a budget of monthly bills projects their sum`() {
        val bills = listOf("20000", "15000", "12000").mapIndexed { i, a -> Payment("Bill $i", d(a), PayeeRhythm.MONTHLY) }
        assertEquals(d("47000"), projected(bills, 10))
        // One other payment next to them is still no pace.
        assertEquals(d("56000"), projected(bills + Payment("Dentist", d("9000")), 10))
    }

    @Test
    fun `a weekly shop paid once so far keeps its pace`() {
        val payments = daily(6, "50") + Payment("Market", d("3000"), PayeeRhythm.OFTEN)
        assertEquals(d("14143"), projected(payments, 7))
    }

    @Test
    fun `nothing spent projects nothing`() {
        assertEquals(d("0"), projected(emptyList(), 10))
    }
}
