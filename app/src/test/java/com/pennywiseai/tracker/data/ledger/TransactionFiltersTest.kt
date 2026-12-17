package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #800/#831: the one shared "how much of this counts toward a total" rule every screen defers to. */
class TransactionFiltersTest {
    private fun tx(
        amount: String = "100",
        loanId: Long? = null,
        loanContribution: String? = null,
        excludedFromAnalytics: Boolean = false,
        currency: String = "INR"
    ) = TransactionEntity(
        id = 7, amount = BigDecimal(amount), merchantName = "Test", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 9, 15, 12, 0),
        transactionHash = "h", loanId = loanId, loanContribution = loanContribution?.let(::BigDecimal),
        excludedFromAnalytics = excludedFromAnalytics, currency = currency
    )

    @Test
    fun `plain transaction counts in full and is returned as is`() {
        val t = tx()
        assertEquals(BigDecimal("100"), t.countedAmount())
        assertSame(t, t.forTotals())
    }

    @Test
    fun `fully loan-linked transaction counts nothing`() {
        assertEquals(BigDecimal.ZERO, tx(loanId = 1L).countedAmount())
        assertNull(tx(loanId = 1L).forTotals())
    }

    @Test
    fun `excluded-from-analytics transaction counts nothing, loan or not`() {
        assertNull(tx(excludedFromAnalytics = true).forTotals())
        assertNull(tx(loanId = 1L, loanContribution = "40", excludedFromAnalytics = true).forTotals())
    }

    @Test
    fun `split bill counts your own share`() {
        // ₹1,000 dinner, ₹400 of it lent: ₹600 is your spend.
        val counted = tx(amount = "1000", loanId = 1L, loanContribution = "400").forTotals()!!
        assertEquals(BigDecimal("600"), counted.amount)
        assertNull(counted.loanId)
        assertEquals(7L, counted.id)
    }

    @Test
    fun `overpaid repayment counts the extra`() {
        // ₹500 back on a ₹130 loan, repayment capped at ₹130: ₹370 is income.
        assertEquals(BigDecimal("370"), tx(amount = "500", loanId = 2L, loanContribution = "130").countedAmount())
    }

    @Test
    fun `forTotals is idempotent`() {
        val once = tx(amount = "1000", loanId = 1L, loanContribution = "400").forTotals()!!
        assertSame(once, once.forTotals())
        assertEquals(BigDecimal("600"), listOf(once).forTotals().single().amount)
    }

    @Test
    fun `a loan part larger than the amount never goes negative`() {
        assertNull(tx(amount = "100", loanId = 1L, loanContribution = "150").forTotals())
    }

    @Test
    fun `splits shrink in proportion and still sum to the counted amount`() {
        val row = TransactionWithSplits(
            tx(amount = "100", loanId = 1L, loanContribution = "40"),
            listOf(
                TransactionSplitEntity(transactionId = 7, category = "Food", amount = BigDecimal("33.33")),
                TransactionSplitEntity(transactionId = 7, category = "Drinks", amount = BigDecimal("33.33")),
                TransactionSplitEntity(transactionId = 7, category = "Tip", amount = BigDecimal("33.34"))
            )
        )
        val counted = row.forTotals()!!
        assertEquals(BigDecimal("60"), counted.transaction.amount)
        assertEquals(listOf("20.00", "20.00", "20.00"), counted.splits.map { it.amount.setScale(2).toPlainString() })
        assertEquals(0, counted.getSplitsTotal().compareTo(BigDecimal("60")))
    }

    @Test
    fun `three-decimal splits shrink to fils, not cents`() {
        val row = TransactionWithSplits(
            tx(amount = "10", loanId = 1L, loanContribution = "6.001", currency = "JOD"),
            listOf("3.333", "6.667").map { TransactionSplitEntity(transactionId = 7, category = "C$it", amount = BigDecimal(it)) }
        )
        // 3.999 counted: 3.333 x 0.3999 = 1.33287 -> 1.333, not 1.33.
        assertEquals(listOf("1.333", "2.666"), row.forTotals()!!.splits.map { it.amount.toPlainString() })
    }

    @Test
    fun `tiny counted part never makes a split negative`() {
        // ₹1,000 with ₹999.97 lent: ₹0.03 spread over 167/167/167/167/332.
        val row = TransactionWithSplits(
            tx(amount = "1000", loanId = 1L, loanContribution = "999.97"),
            listOf("167", "167", "167", "167", "332").map {
                TransactionSplitEntity(transactionId = 7, category = "C$it", amount = BigDecimal(it))
            }
        )
        val splits = row.forTotals()!!.splits
        splits.forEach { assertTrue("negative split ${it.amount}", it.amount.signum() >= 0) }
        assertEquals(0, splits.fold(BigDecimal.ZERO) { a, s -> a + s.amount }.compareTo(BigDecimal("0.03")))
    }

    @Test
    fun `bill split with several people counts only your part`() {
        // #346: ₹1,000 between you and two others, ₹333.33 each lent: ₹333.34 is yours.
        val split = tx(amount = "1000").copy(lentSharesTotal = BigDecimal("666.66"))
        assertEquals(BigDecimal("333.34"), split.countedAmount())
        val counted = split.forTotals()!!
        assertEquals(BigDecimal("333.34"), counted.amount)
        assertNull(counted.lentSharesTotal)
        // Idempotent: a row already cut isn't cut again.
        assertEquals(BigDecimal("333.34"), counted.forTotals()!!.amount)
    }

    @Test
    fun `bill paid entirely for others counts nothing`() {
        assertNull(tx(amount = "900").copy(lentSharesTotal = BigDecimal("900")).forTotals())
    }

    @Test
    fun `excluded split bill counts nothing`() {
        assertNull(tx(amount = "1000", excludedFromAnalytics = true).copy(lentSharesTotal = BigDecimal("500")).forTotals())
    }

    @Test
    fun `fully loan-linked split row drops out`() {
        val row = TransactionWithSplits(
            tx(loanId = 1L),
            listOf(TransactionSplitEntity(transactionId = 7, category = "Food", amount = BigDecimal("100")))
        )
        assertNull(row.forTotals())
    }
    @Test
    fun `a purchase counts less what came back for it, once`() {
        // #1525: ₹1,000 with ₹450 back counts ₹550; the cut copy isn't cut again.
        val counted = tx(amount = "1000").copy(refundedTotal = BigDecimal("450")).forTotals()!!
        assertEquals(BigDecimal("550"), counted.amount)
        assertNull(counted.refundedTotal)
        assertEquals(BigDecimal("550"), counted.forTotals()!!.amount)
        assertNull(tx(amount = "300").copy(refundedTotal = BigDecimal("300")).forTotals())
    }

    @Test
    fun `money in counts only what isn't linked as money back`() {
        val refund = tx(amount = "900").copy(transactionType = TransactionType.INCOME, refundLinkedTotal = BigDecimal("700"))
        assertEquals(BigDecimal("200"), refund.countedAmount())
        assertNull(refund.copy(refundLinkedTotal = BigDecimal("900")).forTotals())
    }

    @Test
    fun `a split row with money back shrinks each part in proportion`() {
        val row = TransactionWithSplits(
            tx(amount = "1000").copy(refundedTotal = BigDecimal("500")),
            listOf(
                TransactionSplitEntity(transactionId = 7, category = "Food", amount = BigDecimal("600")),
                TransactionSplitEntity(transactionId = 7, category = "Travel", amount = BigDecimal("400")),
            )
        )
        assertEquals(listOf(BigDecimal("300.00"), BigDecimal("200.00")), row.forTotals()!!.splits.map { it.amount })
    }

    private fun emi(pairId: String? = null) = tx(amount = "5000").copy(
        transactionType = TransactionType.TRANSFER, countsAsSpending = true, transferPairId = pairId,
        fromBankName = "Bank", fromAccount = "0001", toBankName = "Bank", toAccount = "0002"
    )

    @Test
    fun `a transfer into a loan account counts as an expense, once`() {
        // #1830: the EMI stays a transfer stored, keeps its currency, and is spending in totals.
        val counted = emi().copy(currency = "USD").forTotals()!!
        assertEquals(TransactionType.EXPENSE, counted.transactionType)
        assertEquals(BigDecimal("5000"), counted.amount)
        assertEquals("USD", counted.currency)
        assertEquals(counted, counted.forTotals())
    }

    @Test
    fun `an unflagged transfer and a flagged paired leg stay transfers`() {
        val plain = emi().copy(countsAsSpending = false)
        assertSame(plain, plain.forTotals())
        val leg = emi(pairId = "pair")
        assertSame(leg, leg.forTotals())
    }

    @Test
    fun `a flagged transfer with splits keeps them and turns expense`() {
        val row = TransactionWithSplits(emi(), listOf(
            TransactionSplitEntity(transactionId = 7, category = "Loan", amount = BigDecimal("5000"))
        ))
        val counted = row.forTotals()!!
        assertEquals(TransactionType.EXPENSE, counted.transaction.transactionType)
        assertEquals(listOf(BigDecimal("5000")), counted.splits.map { it.amount })
    }

    @Test
    fun `Home's spent counts a flagged transfer and not an unflagged one`() {
        val coffee = tx(amount = "100")
        assertEquals(BigDecimal("5100"), breakdownByCurrency(listOf(coffee, emi()))["INR"]!!.expenses)
        assertEquals(
            BigDecimal("100"),
            breakdownByCurrency(listOf(coffee, emi().copy(countsAsSpending = false)))["INR"]!!.expenses
        )
    }

    @Test
    fun `a flagged transfer in another currency stays in its own bucket`() {
        val totals = breakdownByCurrency(listOf(tx(amount = "100"), emi().copy(currency = "USD")))
        assertEquals(BigDecimal("100"), totals["INR"]!!.expenses)
        assertEquals(BigDecimal("5000"), totals["USD"]!!.expenses)
    }

    @Test
    fun `a transfer into an investment account counts as invested, never as spent`() {
        val sip = emi().copy(countsAsSpending = false, countsAsInvestment = true)
        assertEquals(TransactionType.INVESTMENT, sip.forTotals()!!.transactionType)
        val totals = breakdownByCurrency(listOf(tx(amount = "100"), sip))["INR"]!!
        assertEquals(BigDecimal("100"), totals.expenses)
        assertSame(sip.copy(transferPairId = "pair").let { it.forTotals() }?.transactionType, TransactionType.TRANSFER)
    }
}
