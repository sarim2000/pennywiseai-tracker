package com.pennywiseai.tracker.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class BalanceSmoothingTest {

    private val start = LocalDateTime.of(2026, 1, 1, 9, 0)

    private fun day(offset: Long, balance: Int, currency: String = "JOD") =
        BalancePoint(start.plusDays(offset), BigDecimal(balance), currency)

    @Test
    fun shortHistory_isPlottedAsIs() {
        val history = (0L until 50L).map { day(it, it.toInt()) }

        val buckets = smoothBalanceData(history)

        assertEquals(history, buckets.map { it.point })
        assertTrue(buckets.none { it.isAverage })
        assertTrue(buckets.all { it.from == it.point.timestamp && it.to == it.point.timestamp })
    }

    @Test
    fun longHistory_averagesEachRun_andKeepsItsDateRange() {
        val history = (0L until 200L).map { day(it, it.toInt()) }

        val buckets = smoothBalanceData(history)

        // 199 days over 50 points: 3-day runs.
        val first = buckets.first()
        assertTrue(first.isAverage)
        assertEquals(3, first.count)
        assertEquals(start, first.from)
        assertEquals(start.plusDays(2), first.to)
        assertEquals(0, BigDecimal.ONE.compareTo(first.point.balance))
        assertEquals(history.size, buckets.sumOf { it.count })
        assertEquals(buckets.sortedBy { it.point.timestamp }, buckets)
    }

    @Test
    fun average_keepsItsFraction() {
        // 101 days over 50 points: 2-day runs of 0 and 1.
        val history = (0L until 102L).map { day(it, (it % 2).toInt()) }

        val first = smoothBalanceData(history).first()

        assertEquals(2, first.count)
        assertEquals(0, BigDecimal("0.5").compareTo(first.point.balance))
    }

    @Test
    fun longHistory_neverAveragesAcrossACurrencyChange() {
        // Every run of 3 days straddles a change: JOD on even days, USD on odd ones.
        val history = (0L until 200L).map { day(it, 100, if (it % 2 == 0L) "JOD" else "USD") }

        val buckets = smoothBalanceData(history)

        assertEquals(history.size, buckets.size)
        assertFalse(buckets.any { it.isAverage })
        assertEquals(history.map { it.currency }, buckets.map { it.point.currency })
    }

    @Test
    fun longHistory_inOneCurrencyThenAnother_splitsOnlyAtTheChange() {
        val history = (0L until 200L).map { day(it, 100, if (it < 100) "JOD" else "USD") }

        val buckets = smoothBalanceData(history)

        val change = buckets.indexOfFirst { it.point.currency == "USD" }
        assertTrue(buckets.take(change).all { it.point.currency == "JOD" })
        assertTrue(buckets.drop(change).all { it.point.currency == "USD" })
        assertEquals(start.plusDays(100), buckets[change].from)
        assertEquals(start.plusDays(99), buckets[change - 1].to)
    }
}
