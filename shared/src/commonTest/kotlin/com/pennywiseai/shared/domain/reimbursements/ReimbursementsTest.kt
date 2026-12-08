package com.pennywiseai.shared.domain.reimbursements

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.SpendingPeriod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReimbursementsTest {
    private fun row(
        id: Long,
        amountMinor: Long,
        type: String = "EXPENSE",
        currency: String = "JOD",
        status: String? = null,
        pairId: String? = null
    ) = SharedRecentTransactionItem(
        transactionId = id, merchantName = "Test Shop", category = "Travel", amountMinor = amountMinor,
        currency = currency, transactionType = type, occurredAtEpochMillis = 1_000L, note = null,
        bankName = null, accountLast4 = null, transferPairId = pairId, reimbursementStatus = status
    )

    @Test
    fun onlyMoneyOutWithNoStatusCanBeMarked() {
        assertTrue(Reimbursements.canMark(row(1, 100)))
        assertTrue(Reimbursements.canMark(row(2, 100, type = "CREDIT")))
        assertFalse(Reimbursements.canMark(row(3, 100, type = "INCOME")))
        assertFalse(Reimbursements.canMark(row(4, 100, type = "TRANSFER")))
        assertFalse(Reimbursements.canMark(row(5, 100, type = "TRANSFER", pairId = "pair-1")))
        assertFalse(Reimbursements.canMark(row(6, 100, type = "INVESTMENT")))
        assertFalse(Reimbursements.canMark(row(7, 100, status = Reimbursements.PENDING)))
        assertFalse(Reimbursements.canMark(row(8, 100, status = Reimbursements.REIMBURSED)))
    }

    @Test
    fun markAllSkipsTransfersIncomeAndRowsAlreadyMarked() {
        val rows = listOf(
            row(1, 100),
            row(2, 200, type = "TRANSFER", pairId = "pair-1"),
            row(3, 300, type = "INCOME"),
            row(4, 400, status = Reimbursements.REIMBURSED),
            row(5, 500, type = "CREDIT")
        )

        assertEquals(listOf(1L, 5L), Reimbursements.markable(rows).map { it.transactionId })
    }

    @Test
    fun whatIsOwedIsOneFigurePerCurrencyAndLeavesOutWhatWasPaidBack() {
        val pending = Reimbursements.pending(
            listOf(
                row(1, 10_005, currency = "JOD", status = Reimbursements.PENDING),
                row(2, 2_500, currency = "USD", status = Reimbursements.PENDING),
                row(3, 20_000, currency = "JOD", status = Reimbursements.PENDING),
                row(4, 99_000, currency = "JOD", status = Reimbursements.REIMBURSED),
                row(5, 77_000, currency = "JOD")
            )
        )

        assertEquals(listOf(CurrencyTotal("JOD", 30_005), CurrencyTotal("USD", 2_500)), pending)
    }

    @Test
    fun aStatusIsOneOfTwoNames() {
        assertEquals(Reimbursements.PENDING, Reimbursements.parse("pending"))
        assertEquals(Reimbursements.REIMBURSED, Reimbursements.parse(" REIMBURSED "))
        assertNull(Reimbursements.parse("PAID"))
        assertNull(Reimbursements.parse(null))
    }

    @Test
    fun spendingIsTheSameWhateverTheStatus() {
        // Home, budgets, analytics and chat all read PeriodSpending: a status must not move it.
        val period = SpendingPeriod(0L, 10_000L)
        fun withStatus(status: String?) = listOf(
            row(1, 10_005, status = status),
            row(2, 2_500, type = "CREDIT", currency = "USD", status = status),
            row(3, 5_000, type = "INCOME")
        )

        val none = PeriodSpending.totals(withStatus(null), period)
        val pending = PeriodSpending.totals(withStatus(Reimbursements.PENDING), period)
        val paid = PeriodSpending.totals(withStatus(Reimbursements.REIMBURSED), period)

        assertEquals(listOf(CurrencyTotal("JOD", 10_005)), none.spent)
        for (totals in listOf(pending, paid)) {
            assertEquals(none.spent, totals.spent)
            // Paid back adds no income: the money that came back is its own transaction, if recorded.
            assertEquals(none.income, totals.income)
            assertEquals(none.net, totals.net)
        }
    }
}
