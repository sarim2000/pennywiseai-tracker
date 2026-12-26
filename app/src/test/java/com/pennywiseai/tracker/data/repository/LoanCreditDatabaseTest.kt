package com.pennywiseai.tracker.data.repository

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.loan.SplitShare
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * #1757 on a real Room database (in-memory, bundled SQLite): the SQL of
 * [com.pennywiseai.tracker.data.database.dao.LoanDao.getPaymentsWithLoanCredit], which
 * [LoanSplitTest] fakes, and a real transaction's rollback.
 */
class LoanCreditDatabaseTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val loanDao = db.loanDao()
    private val transactionDao = db.transactionDao()
    private val repo = LoanRepository(loanDao, transactionDao, db)
    private var minute = 0L

    @After
    fun close() = db.close()

    private suspend fun tx(
        amount: String,
        type: TransactionType = TransactionType.INCOME,
        loanId: Long? = null,
        credit: String? = null,
        deleted: Boolean = false,
        currency: String = "INR",
    ): Long = transactionDao.insertTransaction(
        TransactionEntity(
            amount = BigDecimal(amount), merchantName = "Example", category = "Other", transactionType = type,
            dateTime = LocalDateTime.of(2026, 10, 1, 20, 0).plusMinutes(minute++), transactionHash = "h$minute",
            currency = currency, loanId = loanId, loanCredit = credit?.let(::BigDecimal), isDeleted = deleted
        )
    )

    private suspend fun settledLoan(person: String, currency: String = "INR"): Long = loanDao.insertLoan(
        LoanEntity(
            personName = person, direction = LoanDirection.LENT, originalAmount = BigDecimal.TEN,
            remainingAmount = BigDecimal.ZERO, currency = currency, status = LoanStatus.SETTLED
        )
    )

    /** Sam owes 5,000 of a split bill and pays 6,000: the app caps it and marks 1,000. Returns (bill, loan, payment). */
    private suspend fun samOverpaid(): Triple<Long, Long, Long> {
        val bill = tx("10000", TransactionType.EXPENSE)
        repo.saveSplit(bill, listOf(SplitShare("Sam", BigDecimal("5000"))))
        val sam = loanDao.getSharesForTransaction(bill).single().loanId
        val pay = tx("6000")
        repo.recordRepayment(sam, pay)
        return Triple(bill, sam, pay)
    }

    private suspend fun offered(person: String = "Sam", currency: String = "INR") =
        loanDao.getPaymentsWithLoanCredit(person, currency).map { it.id }

    @Test
    fun `the credit query matches the fake's rules`() = runBlocking {
        val (_, sam, pay) = samOverpaid()
        assertEquals(0, BigDecimal("1000").compareTo(transactionDao.getTransactionById(pay)!!.loanCredit))
        assertEquals(listOf(pay), offered())

        tx("100", loanId = sam, credit = "0") // nothing left: out (TEXT "0" compared as a number)
        tx("100", loanId = sam, credit = "50", deleted = true) // deleted: out
        val later = tx("100", loanId = sam, credit = "10.5") // later: first
        tx("100", loanId = settledLoan("Sam", "USD"), credit = "5", currency = "USD") // other currency
        val kim = tx("100", loanId = settledLoan("Kim"), credit = "5") // other person

        assertEquals(listOf(later, pay), offered())
        assertEquals(listOf(kim), offered("Kim"))
        assertEquals(1, offered("Sam", "USD").size)

        repo.reopenLoan(sam) // an open loan: out
        assertTrue(offered().isEmpty())
    }

    @Test
    fun `a failed save keeps a credit the user chose to keep separate`() = runBlocking {
        val (bill, _, pay) = samOverpaid()

        // Keep separate clears the mark, then marking the split bill as a loan fails: all rolled back.
        val error = runCatching {
            repo.lendToPerson("Sam", LoanDirection.LENT, BigDecimal("1000"), "INR", null, bill, CreditChoice(pay, use = false))
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertEquals(0, BigDecimal("1000").compareTo(transactionDao.getTransactionById(pay)!!.loanCredit))
        assertEquals(listOf(pay), offered())
    }
}
