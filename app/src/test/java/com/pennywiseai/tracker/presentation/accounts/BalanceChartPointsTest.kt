package com.pennywiseai.tracker.presentation.accounts

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class BalanceChartPointsTest {

    private val start = LocalDateTime.of(2026, 1, 1, 9, 0)

    private fun row(day: Long, currency: String, sourceType: String?, bank: String = "Liv Bank") = AccountBalanceEntity(
        bankName = bank,
        accountLast4 = "0000",
        balance = BigDecimal(100 + day),
        timestamp = start.plusDays(day),
        sourceType = sourceType,
        currency = currency
    )

    @Test
    fun accountBalance_isInTheAccountsCurrency_notTheUnifiedDisplayCurrency() {
        val state = AccountDetailUiState(bankName = "Liv Bank", currentBalance = row(0, "AED", "MANUAL"), primaryCurrency = "USD")

        assertEquals("AED", state.accountCurrency)
    }

    @Test
    fun singleMarketBank_readsTheInrDefaultInItsCurrency() {
        val history = listOf(row(0, "AED", "SMS_BALANCE"), row(1, "INR", "TRANSACTION"), row(2, "INR", null))

        val points = balanceChartPoints(history, latest = history.last(), bankName = "Liv Bank")

        assertEquals(listOf("AED", "AED", "AED"), points.map { it.currency })
        assertEquals(listOf(BigDecimal(100), BigDecimal(101), BigDecimal(102)), points.map { it.balance })
        assertEquals((0L..2L).map { start.plusDays(it) }, points.map { it.timestamp })
    }

    @Test
    fun multiMarketBank_readsTheInrDefaultInTheCurrencyTheAccountsOtherRowsState() {
        // Arab Bank keeps EGP and JOD accounts and falls back to EGP: a JOD account's legacy
        // row must not turn into EGP.
        val history = listOf(row(0, "JOD", "SMS_BALANCE", "Arab Bank"), row(1, "INR", "TRANSACTION", "Arab Bank"))

        val points = balanceChartPoints(history, latest = history.last(), bankName = "Arab Bank")

        assertEquals(listOf("JOD", "JOD"), points.map { it.currency })
    }

    @Test
    fun multiMarketBank_withNoStatedCurrency_leavesTheRowsOut() {
        val history = listOf(row(0, "INR", "TRANSACTION", "Arab Bank"), row(1, "INR", null, "Arab Bank"))

        assertTrue(balanceChartPoints(history, latest = history.last(), bankName = "Arab Bank").isEmpty())
    }

    @Test
    fun manualRow_keepsTheCurrencyTheUserChose() {
        val history = listOf(row(0, "USD", "MANUAL"))

        val points = balanceChartPoints(history, latest = history.last(), bankName = "Liv Bank")

        assertEquals("USD", points.single().currency)
    }

    @Test
    fun afterACurrencyChange_onlyTheBalancesInTheCurrentCurrencyArePlotted() {
        val history = listOf(row(0, "USD", "MANUAL"), row(1, "AED", "MANUAL"), row(2, "INR", "TRANSACTION"))

        val points = balanceChartPoints(history, latest = history[1], bankName = "Liv Bank")

        assertEquals(listOf(start.plusDays(1)), points.map { it.timestamp })
        assertEquals("AED", points.single().currency)
    }

    @Test
    fun balanceFromSms_keepsTheCurrencyOfAnEarlierManualEdit() {
        val history = listOf(row(0, "AED", "SMS_BALANCE"), row(1, "USD", "MANUAL"), row(90, "USD", "TRANSACTION"))

        val points = balanceChartPoints(history, latest = history.last(), bankName = "Liv Bank")

        assertEquals(listOf(start.plusDays(1), start.plusDays(90)), points.map { it.timestamp })
        assertEquals(listOf("USD", "USD"), points.map { it.currency })
    }

    @Test
    fun currencyEdit_doesNotRelabelLegacyBalancesBeforeIt() {
        val history = listOf(row(0, "INR", "TRANSACTION"), row(1, "USD", "MANUAL"), row(90, "USD", "TRANSACTION"))

        val points = balanceChartPoints(history, latest = history.last(), bankName = "Liv Bank")

        assertEquals(listOf(start.plusDays(1), start.plusDays(90)), points.map { it.timestamp })
        assertEquals(listOf("USD", "USD"), points.map { it.currency })
        val recent = points.filter { it.timestamp >= start.plusDays(60) }
        assertEquals("USD", recent.single().currency)
    }

    @Test
    fun noLatestBalance_plotsNothing() {
        assertTrue(balanceChartPoints(listOf(row(0, "AED", "SMS_BALANCE")), latest = null, bankName = "Liv Bank").isEmpty())
    }

    @Test
    fun chosenCurrency_holdsWithItsManualRowGone() {
        // A USD card added by hand under an INR bank, its MANUAL row since deleted.
        val history = listOf(row(0, "USD", "TRANSACTION", "HDFC Bank"), row(1, "USD", "TRANSACTION", "HDFC Bank"))
            .map { it.copy(currencyChosen = true) }

        val points = balanceChartPoints(history, latest = history.last(), bankName = "HDFC Bank")

        assertEquals(listOf("USD", "USD"), points.map { it.currency })
    }
}
