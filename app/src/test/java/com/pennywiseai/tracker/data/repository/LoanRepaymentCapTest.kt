package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.LoanDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

private const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/** #831: a repayment never repays more than is still owed. */
class LoanRepaymentCapTest {
    private val loanDao = mockk<LoanDao>(relaxed = true)
    private val transactionDao = mockk<TransactionDao>(relaxed = true)
    private val database = mockk<PennyWiseDatabase> { every { refundLinkDao() } returns mockk(relaxed = true) }
    private val repo = LoanRepository(loanDao, transactionDao, database)

    // A repayment runs in one database transaction; here it just runs.
    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun loan(remaining: String) = LoanEntity(
        id = 2, personName = "Pal", direction = LoanDirection.LENT,
        originalAmount = BigDecimal("130"), remainingAmount = BigDecimal(remaining), currency = "INR"
    )

    private fun txn(amount: String, loanId: Long? = null, contribution: String? = null) = TransactionEntity(
        id = 9, amount = BigDecimal(amount), merchantName = "From Pal", category = "Income",
        transactionType = TransactionType.INCOME, dateTime = LocalDateTime.of(2026, 10, 12, 12, 0),
        transactionHash = "h", loanId = loanId, loanContribution = contribution?.let(::BigDecimal)
    )

    private fun savedContribution(remaining: String, txn: TransactionEntity, contribution: BigDecimal?): BigDecimal? {
        coEvery { loanDao.getLoanById(2) } returns loan(remaining)
        // What's owed is recomputed from the linked rows: one repayment leaves [remaining].
        repaid(BigDecimal("130") - BigDecimal(remaining))
        coEvery { transactionDao.getTransactionById(9) } returns txn
        val saved = slot<TransactionEntity>()
        coEvery { transactionDao.updateTransaction(capture(saved)) } returns Unit
        runBlocking { repo.recordRepayment(2, 9, contribution) }
        coVerify { loanDao.linkTransaction(9, 2) }
        return if (saved.isCaptured) saved.captured.loanContribution else null
    }

    @Test
    fun `overpayment is capped at what is owed`() {
        // ₹500 back on ₹130 owed: only ₹130 repays the loan.
        assertEquals(BigDecimal("130"), savedContribution("130", txn("500"), null))
    }

    @Test
    fun `an explicit contribution above what is owed is capped too`() {
        assertEquals(BigDecimal("130"), savedContribution("130", txn("500"), BigDecimal("500")))
    }

    @Test
    fun `a repayment within what is owed is left as the full amount`() {
        assertNull(savedContribution("300", txn("100"), null))
    }

    @Test
    fun `a partial contribution within what is owed is kept`() {
        assertEquals(BigDecimal("40"), savedContribution("300", txn("100"), BigDecimal("40")))
    }

    @Test
    fun `a payment on a loan with nothing left owed counts nothing toward it`() {
        // Reopened after being fully repaid: the whole payment stays ordinary income.
        assertEquals(0, BigDecimal.ZERO.compareTo(savedContribution("0", txn("100"), null)))
    }

    @Test
    fun `a manual repayment above what is owed is capped`() {
        coEvery { loanDao.getLoanById(2) } returns loan("130")
        val inserted = slot<TransactionEntity>()
        coEvery { transactionDao.insertTransaction(capture(inserted)) } returns 11L
        runBlocking { repo.recordManualRepayment(2, BigDecimal("500"), "Pal", "INR") }
        assertEquals(BigDecimal("130"), inserted.captured.loanContribution)
    }

    @Test
    fun `a manual repayment within what is owed keeps the full amount`() {
        coEvery { loanDao.getLoanById(2) } returns loan("130")
        val inserted = slot<TransactionEntity>()
        coEvery { transactionDao.insertTransaction(capture(inserted)) } returns 11L
        runBlocking { repo.recordManualRepayment(2, BigDecimal("100"), "Pal", "INR") }
        assertNull(inserted.captured.loanContribution)
    }

    private fun repaid(amount: BigDecimal) {
        coEvery { loanDao.getLinkedTransactions(2) } returns
            if (amount.signum() > 0) listOf(txn(amount.toPlainString(), loanId = 2).copy(id = 7)) else emptyList()
    }

    @Test
    fun `a stale stored remainder can't let a repayment over-repay`() {
        // Stored ₹130 owed, but ₹100 is already repaid: a ₹50 payment repays only ₹30.
        coEvery { loanDao.getLoanById(2) } returns loan("130")
        repaid(BigDecimal("100"))
        coEvery { transactionDao.getTransactionById(9) } returns txn("50")
        val saved = slot<TransactionEntity>()
        coEvery { transactionDao.updateTransaction(capture(saved)) } returns Unit
        runBlocking { repo.recordRepayment(2, 9) }
        assertEquals(BigDecimal("30"), saved.captured.loanContribution)
    }

    // #876: a borrowed ₹500 repaid by a ₹220 UPI payment the parser typed CREDIT.
    private val borrowed = LoanEntity(
        id = 2, personName = "Pal", direction = LoanDirection.BORROWED,
        originalAmount = BigDecimal("500"), remainingAmount = BigDecimal("500"), currency = "INR"
    )
    private val borrowedFrom = txn("500", loanId = 2).copy(id = 8)
    private val upiCredit = txn("220").copy(transactionType = TransactionType.CREDIT, merchantName = "UPI")

    @Test
    fun `a CREDIT payment linked to a borrowed loan repays it`() {
        coEvery { loanDao.getLoanById(2) } returns borrowed
        coEvery { transactionDao.getTransactionById(9) } returns upiCredit
        coEvery { loanDao.getLinkedTransactions(2) } returns listOf(borrowedFrom, upiCredit.copy(loanId = 2))
        val saved = slot<LoanEntity>()
        coEvery { loanDao.updateLoan(capture(saved)) } returns Unit
        runBlocking { repo.recordRepayment(2, 9) }
        assertEquals(0, BigDecimal("280").compareTo(saved.captured.remainingAmount))
        assertEquals(LoanStatus.ACTIVE, saved.captured.status)
    }

    @Test
    fun `opening Loans corrects a remainder saved before CREDIT repayments counted`() {
        coEvery { loanDao.getActiveLoans() } returns flowOf(listOf(borrowed))
        coEvery { loanDao.getLoanById(2) } returns borrowed
        coEvery { loanDao.getLinkedTransactions(2) } returns listOf(borrowedFrom, upiCredit.copy(loanId = 2))
        val saved = slot<LoanEntity>()
        coEvery { loanDao.updateLoan(capture(saved)) } returns Unit
        runBlocking { repo.refreshActiveLoans() }
        assertEquals(0, BigDecimal("280").compareTo(saved.captured.remainingAmount))
    }

    @Test
    fun `the refresh moves only the remainder and never settles`() {
        // The borrowed ₹500 row retyped CREDIT before the type lock: it now reads as a repayment of itself.
        coEvery { loanDao.getActiveLoans() } returns flowOf(listOf(borrowed))
        coEvery { loanDao.getLoanById(2) } returns borrowed
        coEvery { loanDao.getLinkedTransactions(2) } returns listOf(borrowedFrom.copy(transactionType = TransactionType.CREDIT))
        val saved = slot<LoanEntity>()
        coEvery { loanDao.updateLoan(capture(saved)) } returns Unit
        runBlocking { repo.refreshActiveLoans() }
        assertEquals(0, BigDecimal.ZERO.compareTo(saved.captured.remainingAmount))
        assertEquals(LoanStatus.ACTIVE, saved.captured.status)
        assertNull(saved.captured.settledAt)
    }

    @Test
    fun `the refresh skips a loan settled since the list was read`() {
        coEvery { loanDao.getActiveLoans() } returns flowOf(listOf(borrowed))
        coEvery { loanDao.getLoanById(2) } returns borrowed.copy(status = LoanStatus.SETTLED, remainingAmount = BigDecimal.ZERO)
        coEvery { loanDao.getLinkedTransactions(2) } returns listOf(borrowedFrom)
        runBlocking { repo.refreshActiveLoans() }
        coVerify(exactly = 0) { loanDao.updateLoan(any()) }
    }

    @Test
    fun `record payment offers every money-out type for a borrowed loan, income for a lent one`() {
        repo.getRecentUnlinkedRepayments(LoanDirection.BORROWED, "INR")
        repo.getRecentUnlinkedRepayments(LoanDirection.LENT, "INR")
        coVerify { loanDao.getRecentUnlinkedTransactions(moneyIn = false, currency = "INR", limit = 100) }
        coVerify { loanDao.getRecentUnlinkedTransactions(moneyIn = true, currency = "INR", limit = 100) }
    }

    @Test
    fun `a loan already right is not rewritten`() {
        coEvery { loanDao.getActiveLoans() } returns flowOf(listOf(borrowed))
        coEvery { loanDao.getLoanById(2) } returns borrowed
        coEvery { loanDao.getLinkedTransactions(2) } returns listOf(borrowedFrom)
        runBlocking { repo.refreshActiveLoans() }
        coVerify(exactly = 0) { loanDao.updateLoan(any()) }
    }

    @Test
    fun `a note given with a repayment is kept on that transaction`() {
        coEvery { loanDao.getLoanById(2) } returns borrowed
        coEvery { transactionDao.getTransactionById(9) } returns upiCredit
        val saved = slot<TransactionEntity>()
        coEvery { transactionDao.updateTransaction(capture(saved)) } returns Unit
        runBlocking { repo.recordRepayment(2, 9, note = " first part ") }
        assertEquals("first part", saved.captured.description)
    }

    @Test
    fun `a note never overwrites the transaction's own description`() {
        coEvery { loanDao.getLoanById(2) } returns borrowed
        coEvery { transactionDao.getTransactionById(9) } returns upiCredit.copy(description = "groceries")
        val saved = slot<TransactionEntity>()
        coEvery { transactionDao.updateTransaction(capture(saved)) } returns Unit
        runBlocking { repo.recordRepayment(2, 9, note = "first part") }
        assertEquals("groceries · first part", saved.captured.description)
    }

    @Test
    fun `relinking a row already on the loan counts its own share as still owed`() {
        // ₹50 left after this row's ₹80; re-recording it may repay up to ₹130.
        assertEquals(BigDecimal("130"), savedContribution("50", txn("200", loanId = 2, contribution = "80"), null))
    }
}
