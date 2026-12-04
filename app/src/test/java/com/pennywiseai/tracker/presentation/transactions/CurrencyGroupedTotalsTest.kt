package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class CurrencyGroupedTotalsTest {

    private fun tx(
        amount: String,
        type: TransactionType = TransactionType.EXPENSE,
        currency: String = "USD",
        impact: BudgetImpactType? = null
    ) = TransactionEntity(
        amount = BigDecimal(amount), merchantName = "Synthetic Shop", category = "Food",
        transactionType = type, dateTime = LocalDateTime.of(2026, 1, 1, 12, 0),
        transactionHash = "synthetic", currency = currency, budgetImpactType = impact
    )

    private fun assertSame(expected: String, actual: BigDecimal?) =
        assertEquals(0, BigDecimal(expected).compareTo(actual))

    @Test
    fun sumsWithoutBinaryFloatingPointDrift() {
        // As doubles this is 0.30000000000000004.
        val totals = calculateCurrencyGroupedTotals(listOf(tx("0.1"), tx("0.2")))
        assertSame("0.3", totals.totalsByCurrency.getValue("USD").expenses)
    }

    @Test
    fun keepsLargeAmountsExact() {
        // Beyond a double's 15-16 significant digits: the cents would be lost.
        val totals = calculateCurrencyGroupedTotals(listOf(tx("90071992547409.93"), tx("0.01")))
        assertSame("90071992547409.94", totals.totalsByCurrency.getValue("USD").expenses)
    }

    @Test
    fun aMarkedTransferPairCountsOnce() {
        val leg = tx("877.844", TransactionType.TRANSFER).copy(transferPairId = "pair")
        val totals = calculateCurrencyGroupedTotals(listOf(leg.copy(id = 1), leg.copy(id = 2), tx("10", TransactionType.TRANSFER)))
        assertSame("887.844", totals.totalsByCurrency.getValue("USD").transfer)
    }

    @Test
    fun neverAddsAcrossCurrencies() {
        val totals = calculateCurrencyGroupedTotals(listOf(tx("500", currency = "INR"), tx("10")))
        assertSame("500", totals.totalsByCurrency.getValue("INR").expenses)
        assertSame("10", totals.totalsByCurrency.getValue("USD").expenses)
    }

    @Test
    fun refundShrinksExpensesAndIsFlooredAtZero() {
        val refund = tx("15.50", TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)
        val income = tx("100.25", TransactionType.INCOME)
        val usd = calculateCurrencyGroupedTotals(listOf(tx("10"), refund, income))
            .totalsByCurrency.getValue("USD")
        assertSame("0", usd.expenses)
        assertSame("100.25", usd.income)
    }

    @Test
    fun excludedAndFullyLoanLinkedRowsAreLeftOut() {
        val totals = calculateCurrencyGroupedTotals(
            listOf(tx("7"), tx("100").copy(excludedFromAnalytics = true), tx("200").copy(loanId = 1))
        )
        assertSame("7", totals.totalsByCurrency.getValue("USD").expenses)
        assertEquals(1, totals.totalsByCurrency.getValue("USD").transactionCount)
        assertEquals(1, totals.transactionCount)
    }

    @Test
    fun creditTransferAndInvestmentKeepTheirOwnBuckets() {
        val usd = calculateCurrencyGroupedTotals(
            listOf(tx("1", TransactionType.CREDIT), tx("2", TransactionType.TRANSFER), tx("3", TransactionType.INVESTMENT))
        ).totalsByCurrency.getValue("USD")
        assertSame("1", usd.credit)
        assertSame("2", usd.transfer)
        assertSame("3", usd.investment)
        assertSame("0", usd.expenses)
    }

    @Test
    fun availableCurrenciesPutRupeesFirstThenAlphabetical() {
        val totals = calculateCurrencyGroupedTotals(listOf(tx("1"), tx("1", currency = "INR"), tx("1", currency = "AED")))
        assertEquals(listOf("INR", "AED", "USD"), totals.availableCurrencies)
    }

    @Test
    fun aSpendViewNetsTheRefundsItDoesNotList() {
        val refund = tx("15", TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)
        val usd = calculateCurrencyGroupedTotals(listOf(tx("100")), netRefunds = listOf(refund, refund.copy(currency = "INR")))
        assertSame("85", usd.totalsByCurrency.getValue("USD").expenses)
        assertSame("0", usd.totalsByCurrency.getValue("USD").income)
        assertEquals(1, usd.transactionCount)
        // A refund in another currency never comes off this one, nor opens a bucket of its own.
        assertEquals(setOf("USD"), usd.totalsByCurrency.keys)
    }

    // ─── Transfers in and out of one account ─────────────────────────────────

    /** A transfer filed under its source "Test Bank ••[from]" into "Test Bank ••[to]". */
    private fun transfer(amount: String, from: String, to: String) =
        tx(amount, TransactionType.TRANSFER).copy(
            bankName = "Test Bank",
            accountNumber = from,
            fromBankName = "Test Bank",
            fromAccount = from,
            toBankName = "Test Bank",
            toAccount = to,
        )

    private val viewed = "Test Bank_1002"

    @Test
    fun anAccountsTransfersSplitIntoInAndOut() {
        val rows = listOf(transfer("100", "1001", "1002"), transfer("30", "1002", "3003"), transfer("50", "3003", "1002"))
        val usd = calculateCurrencyGroupedTotals(rows, viewedAccountKey = viewed).totalsByCurrency.getValue("USD")
        assertSame("150", usd.transferIn)
        assertSame("30", usd.transferOut)
        // The single figure is unchanged.
        assertSame("180", usd.transfer)
    }

    /** A parsed SMS transfer: filed under the account, no from/to. */
    private fun unsigned(amount: String) = tx(amount, TransactionType.TRANSFER)

    private fun usd(vararg rows: com.pennywiseai.tracker.data.database.entity.TransactionEntity) =
        calculateCurrencyGroupedTotals(rows.toList(), viewedAccountKey = viewed).totalsByCurrency.getValue("USD")

    @Test
    fun allSignedSplitsAndInPlusOutIsTheSingleFigure() {
        val t = usd(transfer("100", "1001", "1002"), transfer("30", "1002", "3003"))
        assertSame("100", t.transferIn)
        assertSame("30", t.transferOut)
        assertSame("130", t.transfer)
    }

    @Test
    fun oneUnsignedAmongSignedKeepsTheSingleFigure() {
        val t = usd(transfer("100", "1001", "1002"), transfer("30", "1002", "3003"), unsigned("5000"))
        assertEquals(null, t.transferIn)
        assertEquals(null, t.transferOut)
        assertSame("5130", t.transfer)
    }

    @Test
    fun aTransferWithTheAccountOnBothSidesKeepsTheSingleFigure() {
        val t = usd(transfer("7", "1002", "1002"), transfer("100", "1001", "1002"))
        assertEquals(null, t.transferIn)
        assertEquals(null, t.transferOut)
        assertSame("107", t.transfer)
    }

    @Test
    fun aCurrencySplitsOnItsOwnWhileAnotherStaysSingle() {
        val rows = listOf(transfer("100", "1001", "1002"), unsigned("500").copy(currency = "INR"))
        val totals = calculateCurrencyGroupedTotals(rows, viewedAccountKey = viewed).totalsByCurrency
        assertSame("100", totals.getValue("USD").transferIn)
        assertEquals(null, totals.getValue("INR").transferIn)
        assertSame("500", totals.getValue("INR").transfer)
    }

    @Test
    fun withNoAccountInViewTransfersHaveNoDirection() {
        val usd = calculateCurrencyGroupedTotals(listOf(transfer("100", "1001", "1002"))).totalsByCurrency.getValue("USD")
        assertEquals(null, usd.transferIn)
        assertEquals(null, usd.transferOut)
    }

    @Test
    fun anAccountInViewWithNoTransfersShowsTheSingleZero() {
        // Deliberate: nothing to split, so the plain Transfer figure (zero) shows.
        val t = usd(tx("10"))
        assertEquals(null, t.transferIn)
        assertEquals(null, t.transferOut)
        assertSame("0", t.transfer)
    }

    @Test
    fun inAndOutStayInTheirOwnCurrency() {
        val rows = listOf(transfer("100", "1001", "1002"), transfer("500", "1001", "1002").copy(currency = "INR"))
        val totals = calculateCurrencyGroupedTotals(rows, viewedAccountKey = viewed).totalsByCurrency
        assertSame("100", totals.getValue("USD").transferIn)
        assertSame("500", totals.getValue("INR").transferIn)
    }
}
