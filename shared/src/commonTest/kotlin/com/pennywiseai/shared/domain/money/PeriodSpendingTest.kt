package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedRecentTransactionItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PeriodSpendingTest {

    // A synthetic 30-day "month": [START, END).
    private val start = 1_000_000_000_000L
    private val end = start + 30L * 86_400_000L
    private val month = SpendingPeriod(start, end)

    private fun row(amountMinor: Long, type: String, currency: String = "INR", at: Long = start + 1) =
        SharedRecentTransactionItem(
            transactionId = 0L, merchantName = "Shop", category = "Others", amountMinor = amountMinor,
            currency = currency, transactionType = type, occurredAtEpochMillis = at, note = null,
            bankName = null, accountLast4 = null
        )

    @Test
    fun spendIsExpenseOnly_incomeIsIncomeOnly() {
        val totals = PeriodSpending.totals(
            listOf(
                row(50_000, "EXPENSE"),
                row(200_000, "INCOME"),
                row(30_000, "TRANSFER"),
                row(40_000, "INVESTMENT"),
                // Card spend: not spend unless the reader asks for it (Android's default).
                row(7_000, "CREDIT"),
            ),
            month
        )
        assertEquals(listOf(CurrencyTotal("INR", 50_000)), totals.spent)
        assertEquals(listOf(CurrencyTotal("INR", 200_000)), totals.income)
        assertEquals(listOf(CurrencyTotal("INR", 150_000)), totals.net)
        assertEquals(5, totals.rows.size)
        assertEquals(1, totals.spendRows.size)
        assertEquals(1, totals.incomeRows.size)
    }

    @Test
    fun cardSpendIsItsOwnType() {
        assertTrue(PeriodSpending.isCardSpend("CREDIT"))
        assertFalse(PeriodSpending.isSpend("CREDIT"))
        assertFalse(PeriodSpending.isIncome("CREDIT"))
        assertFalse(PeriodSpending.isSpend("TRANSFER"))
        assertFalse(PeriodSpending.isIncome("TRANSFER"))
    }

    @Test
    fun periodIsHalfOpen_theEndBelongsToTheNextPeriod() {
        val totals = PeriodSpending.totals(
            listOf(
                row(1_000, "EXPENSE", at = start),
                row(2_000, "EXPENSE", at = end - 1),
                row(4_000, "EXPENSE", at = end),
                row(8_000, "EXPENSE", at = start - 1),
            ),
            month
        )
        assertEquals(listOf(CurrencyTotal("INR", 3_000)), totals.spent)

        val next = PeriodSpending.totals(listOf(row(4_000, "EXPENSE", at = end)), SpendingPeriod(end, end + 1_000))
        assertEquals(listOf(CurrencyTotal("INR", 4_000)), next.spent)
    }

    @Test
    fun currenciesStayApart_threeDecimalJodKeepsItsMinorUnits() {
        val totals = PeriodSpending.totals(
            listOf(
                row(10_005, "EXPENSE", "JOD"),
                row(2_500, "EXPENSE", "JOD"),
                row(1_050, "EXPENSE", "USD"),
                row(20_000, "INCOME", "JOD"),
            ),
            month
        )
        assertEquals(listOf(CurrencyTotal("JOD", 12_505), CurrencyTotal("USD", 1_050)), totals.spent)
        assertEquals(listOf(CurrencyTotal("JOD", 7_495), CurrencyTotal("USD", -1_050)), totals.net)
    }

    @Test
    fun convertedTotals_matchConvertingEachSide() {
        val converter = CurrencyConverter.fromRates("INR", listOf(Triple("USD", "INR", 83_500_000L)))
        val totals = PeriodSpending.totals(
            listOf(
                row(50_000, "EXPENSE"),
                row(1_000, "EXPENSE", "USD"),
                row(2_000, "EXPENSE", "JOD"), // no rate: stays its own line
                row(300_000, "INCOME"),
            ),
            month
        )
        val converted = converter.totalsOf(totals)
        assertEquals(converter.totalOf(totals.spendRows), converted.spent)
        assertEquals(50_000L + 83_500L, converted.spent.amountMinor)
        assertEquals(listOf(CurrencyTotal("JOD", 2_000)), converted.spent.unconverted)
        assertEquals(300_000L - 133_500L, converted.net.amountMinor)
        assertEquals(listOf(CurrencyTotal("JOD", -2_000)), converted.net.unconverted)
    }

    @Test
    fun emptyPeriodHasNoLines() {
        val totals = PeriodSpending.totals(listOf(row(5_000, "EXPENSE", at = end + 10)), month)
        assertTrue(totals.rows.isEmpty())
        assertTrue(totals.spent.isEmpty())
        assertTrue(totals.net.isEmpty())
    }
}
