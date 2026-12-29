package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.LoanDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.LoanShareEntity
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.countedAmount
import com.pennywiseai.tracker.domain.loan.SplitShare
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * #346: a split bill's shares land on each person's loan, and editing or
 * removing the split undoes exactly what it added. The DAOs are backed by
 * in-memory maps so the repository's real bookkeeping runs.
 */
class LoanSplitTest {
    private val loans = linkedMapOf<Long, LoanEntity>()
    private val shares = mutableListOf<LoanShareEntity>()
    private val txns = linkedMapOf<Long, TransactionEntity>()
    private var nextLoanId = 1L
    private var nextShareId = 1L

    private val loanDao = mockk<LoanDao>(relaxed = true)
    private val transactionDao = mockk<TransactionDao>(relaxed = true)
    private val database = mockk<PennyWiseDatabase> {
        every { refundLinkDao() } returns mockk(relaxed = true)
        every { accountBalanceDao() } returns mockk { coEvery { getAllLatestBalancesOnce() } returns emptyList() }
        every { cardDao() } returns mockk { every { getAllCards() } returns kotlinx.coroutines.flow.flowOf(emptyList()) }
    }
    private val repo = LoanRepository(loanDao, transactionDao, database)

    private fun d(v: String) = BigDecimal(v)

    private fun txn(id: Long, amount: String, type: TransactionType = TransactionType.EXPENSE, loanId: Long? = null) =
        TransactionEntity(
            id = id, amount = d(amount), merchantName = "Dinner", category = "Food",
            transactionType = type, dateTime = LocalDateTime.of(2026, 10, 1, 20, 0).plusMinutes(id), // later ids are later
            transactionHash = "h$id", currency = "INR", loanId = loanId
        ).also { txns[id] = it }

    private fun loanOf(name: String) = loans.values.single { it.personName == name }

    @Before
    fun setUp() {
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }

        coEvery { loanDao.getLoanById(any()) } answers { loans[firstArg()] }
        coEvery { loanDao.insertLoan(any()) } answers {
            val id = nextLoanId++
            loans[id] = firstArg<LoanEntity>().copy(id = id)
            id
        }
        coEvery { loanDao.updateLoan(any()) } answers { firstArg<LoanEntity>().let { loans[it.id] = it } }
        coEvery { loanDao.deleteLoan(any()) } answers { loans.remove(firstArg<LoanEntity>().id) }
        coEvery { loanDao.getActiveLoanByPersonAndDirection(any(), any(), any()) } answers {
            loans.values.firstOrNull {
                it.personName == firstArg() && it.direction.name == secondArg() && it.currency == thirdArg() && it.status == LoanStatus.ACTIVE
            }
        }
        coEvery { loanDao.insertShare(any()) } answers {
            val s = firstArg<LoanShareEntity>()
            if (shares.any { it.transactionId == s.transactionId && it.loanId == s.loanId }) -1L
            else (nextShareId++).also { shares += s.copy(id = it) }
        }
        coEvery { loanDao.updateShare(any()) } answers {
            val s = firstArg<LoanShareEntity>()
            shares.replaceAll { if (it.id == s.id) s else it }
        }
        coEvery { loanDao.deleteShare(any()) } answers { shares.removeAll { it.id == firstArg<LoanShareEntity>().id } }
        coEvery { loanDao.getSharesForTransaction(any()) } answers { shares.filter { it.transactionId == firstArg<Long>() } }
        coEvery { loanDao.getSharesForLoan(any()) } answers { shares.filter { it.loanId == firstArg<Long>() } }
        coEvery { loanDao.deleteSharesForLoan(any()) } answers { shares.removeAll { it.loanId == firstArg<Long>() } }
        coEvery { loanDao.getLinkedTransactions(any()) } answers {
            txns.values.filter { it.loanId == firstArg<Long>() && !it.isDeleted }
        }
        coEvery { transactionDao.syncLentSharesTotal(any()) } answers {
            val id = firstArg<Long>()
            val amounts = shares.filter { it.transactionId == id }.map { it.amount }
            txns[id] = txns.getValue(id).copy(lentSharesTotal = amounts.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO, BigDecimal::add))
        }
        coEvery { loanDao.unlinkTransaction(any()) } answers {
            val id = firstArg<Long>()
            txns[id] = txns.getValue(id).copy(loanId = null, loanContribution = null, loanCredit = null)
        }
        coEvery { loanDao.unlinkAllTransactions(any()) } answers {
            val loanId = firstArg<Long>()
            txns.replaceAll { _, t -> if (t.loanId == loanId) t.copy(loanId = null, loanContribution = null, loanCredit = null) else t }
        }
        coEvery { transactionDao.getTransactionById(any()) } answers { txns[firstArg()] }
        coEvery { transactionDao.updateTransaction(any()) } answers { firstArg<TransactionEntity>().let { txns[it.id] = it } }
        coEvery { loanDao.linkTransaction(any(), any()) } answers {
            val id = firstArg<Long>()
            txns[id] = txns.getValue(id).copy(loanId = secondArg())
        }
        // As LoanDao.getPaymentsWithLoanCredit's SQL.
        coEvery { loanDao.getPaymentsWithLoanCredit(any(), any()) } answers {
            txns.values.filter { t ->
                val loan = t.loanId?.let { loans[it] }
                loan != null && loan.personName == firstArg() && loan.direction == LoanDirection.LENT &&
                    loan.currency == secondArg() && loan.status == LoanStatus.SETTLED && !t.isDeleted &&
                    (t.loanCredit?.signum() ?: 0) > 0
            }.sortedWith(compareByDescending<TransactionEntity> { it.dateTime }.thenByDescending { it.id })
        }
        // As LoanDao.settleLoans: settles and clears the loans' payment credits.
        coEvery { loanDao.settleLoans(any(), any()) } answers {
            val ids = firstArg<List<Long>>()
            ids.forEach { id -> loans[id]?.let { loans[id] = it.copy(status = LoanStatus.SETTLED, remainingAmount = BigDecimal.ZERO, settledAt = secondArg()) } }
            txns.replaceAll { _, t -> if (t.loanId in ids) t.copy(loanCredit = null) else t }
        }
        coEvery { transactionDao.insertTransaction(any()) } answers {
            val id = (txns.keys.maxOrNull() ?: 0L) + 1
            txns[id] = firstArg<TransactionEntity>().copy(id = id)
            id
        }
    }

    @After
    fun tearDown() = unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")

    @Test
    fun `each share becomes money owed on its own loan and the bill counts only your part`() = runBlocking {
        txn(1, "1000")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("333.33")), SplitShare("Sam", d("333.33"))))

        listOf("Alex", "Sam").forEach { name ->
            with(loanOf(name)) {
                assertEquals(LoanDirection.LENT, direction)
                assertEquals("INR", currency)
                assertEquals(d("333.33"), originalAmount)
                assertEquals(d("333.33"), remainingAmount)
            }
        }
        assertEquals(2, shares.size)
        assertEquals(d("666.66"), txns.getValue(1).lentSharesTotal)
        assertEquals(d("333.34"), txns.getValue(1).countedAmount())
    }

    @Test
    fun `a share joins the person's open loan`() = runBlocking {
        txn(1, "1000")
        val existing = repo.createLoan("Alex", LoanDirection.LENT, d("200"), "INR", null, sourceTransactionId = txn(2, "200").id)
        txns[2] = txns.getValue(2).copy(loanId = existing)

        repo.saveSplit(1, listOf(SplitShare("Alex", d("500"))))

        assertEquals(1, loans.size)
        assertEquals(d("700"), loanOf("Alex").originalAmount)
        assertEquals(d("700"), loanOf("Alex").remainingAmount)
    }

    @Test
    fun `editing a share moves its loan by the difference and keeps repayments`() = runBlocking {
        txn(1, "1000")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("500"))))
        val alex = loanOf("Alex").id
        // Alex paid back 100 (an incoming SMS, marked as repaid).
        txn(3, "100", TransactionType.INCOME, loanId = alex)
        loans[alex] = loans.getValue(alex).copy(remainingAmount = d("400"))

        repo.saveSplit(1, listOf(SplitShare("Alex", d("600"))))

        assertEquals(d("600"), loanOf("Alex").originalAmount)
        assertEquals(d("500"), loanOf("Alex").remainingAmount)
        assertEquals(alex, txns.getValue(3).loanId)
        assertEquals(d("600"), shares.single().amount)
        assertEquals(d("600"), txns.getValue(1).lentSharesTotal)
    }

    @Test
    fun `removing people and then the split undoes it cleanly`() = runBlocking {
        txn(1, "1000")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300")), SplitShare("Sam", d("300"))))

        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))
        assertEquals(listOf("Alex"), loans.values.map { it.personName })
        assertEquals(d("300"), txns.getValue(1).lentSharesTotal)

        repo.saveSplit(1, emptyList())
        assertTrue(loans.isEmpty())
        assertTrue(shares.isEmpty())
        assertNull(txns.getValue(1).lentSharesTotal)
        assertEquals(d("1000"), txns.getValue(1).countedAmount())
    }

    @Test
    fun `removing a share keeps a loan that has other money in it`() = runBlocking {
        txn(1, "1000")
        val existing = repo.createLoan("Alex", LoanDirection.LENT, d("200"), "INR", null, sourceTransactionId = txn(2, "200").id)
        txns[2] = txns.getValue(2).copy(loanId = existing)
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))

        repo.saveSplit(1, emptyList())

        assertEquals(d("200"), loanOf("Alex").originalAmount)
        assertEquals(d("200"), loanOf("Alex").remainingAmount)
        assertTrue(shares.isEmpty())
    }

    @Test
    fun `unlinking another transaction keeps the shares in the loan`() = runBlocking {
        txn(1, "1000")
        val existing = repo.createLoan("Alex", LoanDirection.LENT, d("200"), "INR", null, sourceTransactionId = txn(2, "200").id)
        txns[2] = txns.getValue(2).copy(loanId = existing)
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))

        repo.unlinkTransaction(2, existing)

        // Before #346 the recount saw no linked transactions and deleted the loan.
        assertEquals(d("300"), loanOf("Alex").originalAmount)
        assertEquals(1, shares.size)
    }

    @Test
    fun `a deleted bill's share still holds the loan up when another split is removed`() = runBlocking {
        txn(1, "1000")
        txn(2, "500")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))
        repo.saveSplit(2, listOf(SplitShare("Alex", d("200"))))
        txns[1] = txns.getValue(1).copy(isDeleted = true) // soft delete keeps the debt, as for loans

        repo.saveSplit(2, emptyList())

        assertEquals(d("300"), loanOf("Alex").originalAmount)
        assertEquals(1, shares.size)
    }

    @Test
    fun `debt kept without a bill survives removing the last split`() = runBlocking {
        // A restored loan: ₹500 owed, but only the ₹200 bill came back (the ₹300 one was deleted).
        txn(2, "500")
        repo.saveSplit(2, listOf(SplitShare("Alex", d("200"))))
        val alex = loanOf("Alex")
        loans[alex.id] = alex.copy(originalAmount = d("500"), remainingAmount = d("500"))

        repo.saveSplit(2, emptyList())

        assertEquals(d("300"), loanOf("Alex").originalAmount)
        assertEquals(d("300"), loanOf("Alex").remainingAmount)
    }

    private fun settle(name: String) {
        val loan = loanOf(name)
        loans[loan.id] = loan.copy(status = LoanStatus.SETTLED, remainingAmount = BigDecimal.ZERO, settledAt = LocalDateTime.now())
    }

    @Test
    fun `removing a share from a settled loan keeps it settled`() = runBlocking {
        // Alex owes 300 + 200, then Settle up (no repayment recorded).
        txn(1, "1000"); txn(2, "500")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))
        repo.saveSplit(2, listOf(SplitShare("Alex", d("200"))))
        settle("Alex")

        repo.saveSplit(1, emptyList())

        with(loanOf("Alex")) {
            assertEquals(LoanStatus.SETTLED, status)
            assertEquals(d("200"), originalAmount)
            assertEquals(BigDecimal.ZERO, remainingAmount)
        }
    }

    @Test
    fun `a share on a settled loan can't change amount`() = runBlocking {
        // Settle up or repaid in full: either way the share is closed until the loan is reopened.
        txn(1, "1000"); txn(2, "500")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))
        repo.saveSplit(2, listOf(SplitShare("Alex", d("200"))))
        settle("Alex")

        val error = runCatching { repo.saveSplit(1, listOf(SplitShare("Alex", d("301")))) }.exceptionOrNull()

        assertTrue(error is com.pennywiseai.tracker.domain.loan.SettledShareException)
        with(loanOf("Alex")) {
            assertEquals(LoanStatus.SETTLED, status)
            assertEquals(d("500"), originalAmount)
        }
        assertEquals(d("300"), shares.single { it.transactionId == 1L }.amount)
    }

    @Test
    fun `a split bill can't also be marked as a loan or a repayment`() = runBlocking {
        txn(1, "1000")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300"))))
        val alex = loanOf("Alex").id
        listOf<suspend () -> Unit>(
            { repo.createLoan("Kim", LoanDirection.LENT, d("100"), "INR", null, 1) },
            { repo.addToExistingLoan(alex, d("100"), 1) },
            { repo.recordRepayment(alex, 1) },
        ).forEach { call -> assertTrue(runCatching { call() }.exceptionOrNull() is IllegalStateException) }
        assertEquals(1, loans.size)
        assertNull(txns.getValue(1).loanId)
    }

    @Test
    fun `deleting a loan takes its share off the bill`() = runBlocking {
        txn(1, "1000")
        repo.saveSplit(1, listOf(SplitShare("Alex", d("300")), SplitShare("Sam", d("200"))))

        repo.deleteLoan(loanOf("Alex").id)

        assertEquals(d("200"), txns.getValue(1).lentSharesTotal)
        assertEquals(d("800"), txns.getValue(1).countedAmount())
    }

    @Test
    fun `a card purchase splits like an expense`() = runBlocking {
        txn(1, "1000", TransactionType.CREDIT)
        repo.saveSplit(1, listOf(SplitShare("Alex", d("600"))))
        assertEquals(0, d("600").compareTo(loanOf("Alex").remainingAmount))
        assertEquals(0, d("400").compareTo(txns.getValue(1).countedAmount()))
    }

    @Test
    fun `only a valid split of an expense not marked as a loan saves`() = runBlocking {
        txn(1, "1000", TransactionType.INCOME)
        txn(2, "1000", loanId = 99)
        txn(3, "1000")
        listOf(
            1L to listOf(SplitShare("Alex", d("10"))),
            2L to listOf(SplitShare("Alex", d("10"))),
            3L to listOf(SplitShare("Alex", d("1000.01"))),
            3L to listOf(SplitShare("Alex", d("10")), SplitShare("Alex", d("10"))),
        ).forEach { (id, s) ->
            assertTrue(runCatching { repo.saveSplit(id, s) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(loans.isEmpty())
        assertTrue(shares.isEmpty())
    }

    // #1757: Sam owes 5,000 for a split bill and pays 6,000, the extra for the next bill.
    // The app caps the payment at 5,000 and marks the other 1,000 as credit it may offer.
    private fun samOverpaid(paid: String = "6000"): Long = runBlocking {
        txn(1, "10000")
        repo.saveSplit(1, listOf(SplitShare("Sam", d("5000"))))
        val sam = shares.single { it.transactionId == 1L }.loanId
        txn(2, paid, TransactionType.INCOME)
        repo.recordRepayment(sam, 2)
        assertEquals(LoanStatus.SETTLED, loans.getValue(sam).status)
        assertEquals(d(paid) - d("5000"), txns.getValue(2).countedAmount())
        assertEquals(d(paid) - d("5000"), txns.getValue(2).loanCredit)
        sam
    }

    private fun use(paymentId: Long = 2) = mapOf("Sam" to CreditChoice(paymentId, use = true))

    @Test
    fun `the issue's steps with Use it cover the later bill`() = runBlocking {
        val sam = samOverpaid()
        txn(3, "2000")
        val offer = repo.unusedCreditFor("Sam", "INR", 3)!!
        assertEquals(2L, offer.paymentId)
        assertEquals(sam, offer.loanId)
        assertEquals(0, d("1000").compareTo(offer.amount))

        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), use())

        assertEquals(1, loans.size)
        with(loanOf("Sam")) {
            assertEquals(sam, id)
            assertEquals(LoanStatus.SETTLED, status)
            assertEquals(0, d("6000").compareTo(originalAmount))
            assertEquals(0, BigDecimal.ZERO.compareTo(remainingAmount))
        }
        // The whole payment now repays Sam's bills: none of it is income, and nothing is left to offer.
        assertEquals(0, BigDecimal.ZERO.compareTo(txns.getValue(2).countedAmount()))
        assertEquals(0, BigDecimal.ZERO.compareTo(txns.getValue(2).loanCredit))
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(4, "500").id))
    }

    @Test
    fun `a later bill bigger than the unused part leaves the rest owed`() = runBlocking {
        val sam = samOverpaid()
        txn(3, "4000")

        repo.saveSplit(3, listOf(SplitShare("Sam", d("3000"))), use())

        with(loanOf("Sam")) {
            assertEquals(sam, id)
            assertEquals(LoanStatus.ACTIVE, status)
            assertEquals(0, d("2000").compareTo(remainingAmount))
        }
        assertEquals(0, BigDecimal.ZERO.compareTo(txns.getValue(2).countedAmount()))
    }

    @Test
    fun `Keep separate starts a new balance and is not asked again`() = runBlocking {
        samOverpaid()
        txn(3, "2000")

        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), mapOf("Sam" to CreditChoice(2, use = false)))

        assertEquals(2, loans.size)
        assertEquals(0, d("1000").compareTo(loans.values.last().remainingAmount))
        assertEquals(d("1000"), txns.getValue(2).countedAmount())
        assertNull(txns.getValue(2).loanCredit)
        repo.settleLoan(loans.values.last().id)
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(4, "500").id))
    }

    @Test
    fun `without an answer a later bill starts a new balance and keeps the offer`() = runBlocking {
        samOverpaid()
        txn(3, "2000")

        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))))

        assertEquals(2, loans.size)
        assertEquals(d("1000"), txns.getValue(2).countedAmount())
        assertEquals(d("1000"), txns.getValue(2).loanCredit)
        // While Sam has an open balance, a new bill joins it and nothing is offered.
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(4, "500").id))
    }

    @Test
    fun `a plain full repayment has nothing to offer`() = runBlocking {
        txn(1, "10000")
        repo.saveSplit(1, listOf(SplitShare("Sam", d("5000"))))
        repo.recordRepayment(loanOf("Sam").id, txn(2, "5000", TransactionType.INCOME).id)

        assertNull(txns.getValue(2).loanCredit)
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(3, "2000").id))
    }

    @Test
    fun `a smaller amount typed for a repayment is never offered`() = runBlocking {
        txn(1, "10000")
        repo.saveSplit(1, listOf(SplitShare("Sam", d("5000"))))
        val sam = loanOf("Sam").id
        // Of a 6,000 payment only 3,000 is marked as repaying Sam; another payment closes the loan.
        repo.recordRepayment(sam, txn(2, "6000", TransactionType.INCOME).id, contribution = d("3000"))
        repo.recordRepayment(sam, txn(3, "2000", TransactionType.INCOME).id)

        assertEquals(LoanStatus.SETTLED, loanOf("Sam").status)
        assertNull(txns.getValue(2).loanCredit)
        assertNull(txns.getValue(3).loanCredit)
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(4, "2000").id))
        assertEquals(d("3000"), txns.getValue(2).countedAmount())
    }

    @Test
    fun `only the part the app capped off a typed amount is offered`() = runBlocking {
        txn(1, "10000")
        repo.saveSplit(1, listOf(SplitShare("Sam", d("5000"))))
        // 5,500 of 6,000 typed as the repayment; 5,000 was owed. The user kept 500, the app capped 500.
        repo.recordRepayment(loanOf("Sam").id, txn(2, "6000", TransactionType.INCOME).id, contribution = d("5500"))

        assertEquals(d("500"), txns.getValue(2).loanCredit)
        assertEquals(0, d("500").compareTo(repo.unusedCreditFor("Sam", "INR", txn(3, "2000").id)!!.amount))
    }

    @Test
    fun `a repayment typed on the loan screen is capped and offered the same way`() = runBlocking {
        txn(1, "10000")
        repo.saveSplit(1, listOf(SplitShare("Sam", d("5000"))))

        val paid = repo.recordManualRepayment(loanOf("Sam").id, d("6000"), "Sam", "INR")!!

        assertTrue(paid.paidOff)
        assertEquals(d("1000"), txns.getValue(paid.transactionId).loanCredit)
        assertEquals(paid.transactionId, repo.unusedCreditFor("Sam", "INR", txn(3, "2000").id)!!.paymentId)
    }

    @Test
    fun `Settle up is never offered, even after reopening`() = runBlocking {
        val sam = samOverpaid()
        repo.reopenLoan(sam)

        repo.settleLoan(sam)

        assertNull(txns.getValue(2).loanCredit)
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(3, "2000").id))
    }

    @Test
    fun `removing a share from a forgiven balance offers nothing`() = runBlocking {
        // Sam owes 3,000 + 2,000, pays 3,000, the rest is forgiven.
        txn(1, "10000"); txn(4, "10000")
        repo.saveSplit(1, listOf(SplitShare("Sam", d("3000"))))
        repo.saveSplit(4, listOf(SplitShare("Sam", d("2000"))))
        val sam = loanOf("Sam").id
        repo.recordRepayment(sam, txn(2, "3000", TransactionType.INCOME).id)
        repo.settleLoan(sam)

        repo.saveSplit(1, emptyList())

        assertEquals(LoanStatus.SETTLED, loanOf("Sam").status)
        assertNull(txns.getValue(2).loanCredit)
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(3, "2000").id))
    }

    @Test
    fun `a payment in another profile is not offered`() = runBlocking {
        samOverpaid()
        txns[2] = txns.getValue(2).copy(profileId = com.pennywiseai.tracker.data.database.entity.ProfileEntity.BUSINESS_ID)
        txn(3, "2000")

        assertNull(repo.unusedCreditFor("Sam", "INR", 3))
        // Even a stale "Use it" can't reach it.
        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), use())
        assertEquals(2, loans.size)
        assertEquals(d("1000"), txns.getValue(2).countedAmount())
    }

    @Test
    fun `credit used between the prompt and the answer starts a new balance`() = runBlocking {
        val sam = samOverpaid()
        txn(3, "2000"); txn(4, "2000")
        assertEquals(2L, repo.unusedCreditFor("Sam", "INR", 3)?.paymentId)
        // Meanwhile another bill takes all of it.
        repo.saveSplit(4, listOf(SplitShare("Sam", d("1000"))), use())

        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), use())

        assertEquals(0, d("6000").compareTo(loans.getValue(sam).originalAmount))
        assertEquals(LoanStatus.SETTLED, loans.getValue(sam).status)
        val newer = loans.values.last()
        assertTrue(newer.id != sam)
        assertEquals(LoanStatus.ACTIVE, newer.status)
        assertEquals(0, d("1000").compareTo(newer.remainingAmount))
    }

    @Test
    fun `Mark as loan uses the credit, or starts a new loan once it is gone`() = runBlocking {
        val sam = samOverpaid("5500")
        txn(3, "500"); txn(4, "800")

        val first = repo.lendToPerson("Sam", LoanDirection.LENT, d("500"), "INR", null, 3, CreditChoice(2, use = true))

        assertEquals(sam, first)
        assertEquals(LoanStatus.SETTLED, loans.getValue(sam).status)
        assertEquals(0, BigDecimal.ZERO.compareTo(txns.getValue(2).countedAmount()))

        val second = repo.lendToPerson("Sam", LoanDirection.LENT, d("800"), "INR", null, 4, CreditChoice(2, use = true))

        assertTrue(second != sam)
        assertEquals(0, d("5500").compareTo(loans.getValue(sam).originalAmount))
        assertEquals(LoanStatus.SETTLED, loans.getValue(sam).status)
        assertEquals(0, d("800").compareTo(loans.getValue(second).remainingAmount))
    }

    @Test
    fun `removing the later bill's split gives the extra back as income, to offer again`() = runBlocking {
        samOverpaid()
        txn(3, "4000")
        repo.saveSplit(3, listOf(SplitShare("Sam", d("3000"))), use())

        repo.saveSplit(3, emptyList())

        with(loanOf("Sam")) {
            assertEquals(LoanStatus.SETTLED, status)
            assertEquals(0, d("5000").compareTo(originalAmount))
            assertEquals(0, BigDecimal.ZERO.compareTo(remainingAmount))
        }
        assertEquals(d("5000"), txns.getValue(2).loanContribution)
        assertEquals(d("1000"), txns.getValue(2).countedAmount())
        assertEquals(d("4000"), txns.getValue(3).countedAmount())
        assertEquals(0, d("1000").compareTo(repo.unusedCreditFor("Sam", "INR", 3)!!.amount))
    }

    @Test
    fun `unlinking the payment afterwards leaves both bills owed`() = runBlocking {
        val sam = samOverpaid()
        txn(3, "2000")
        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), use())

        repo.unlinkTransaction(2, sam)

        with(loanOf("Sam")) {
            assertEquals(LoanStatus.ACTIVE, status)
            assertEquals(0, d("6000").compareTo(remainingAmount))
        }
        assertEquals(d("6000"), txns.getValue(2).countedAmount())
        assertNull(txns.getValue(2).loanCredit)
    }

    @Test
    fun `an overpaid loan without split shares has nothing to offer`() = runBlocking {
        // No shares: the extra was the user's call (the overflow prompt), so it stays theirs.
        val lent = repo.createLoan("Sam", LoanDirection.LENT, d("5000"), "INR", null, txn(1, "5000").id)
        repo.recordRepayment(lent, txn(2, "6000", TransactionType.INCOME).id)

        assertNull(txns.getValue(2).loanCredit)
        assertNull(repo.unusedCreditFor("Sam", "INR", txn(3, "1000").id))
    }

    @Test
    fun `a cover keeps the loan's settled date`() = runBlocking {
        val sam = samOverpaid("8000")
        val closed = LocalDateTime.now().minusDays(20)
        loans[sam] = loans.getValue(sam).copy(settledAt = closed)
        txn(3, "2000")
        txn(4, "2000")

        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), use())
        repo.saveSplit(4, listOf(SplitShare("Sam", d("1000"))), use())

        assertEquals(closed, loanOf("Sam").settledAt)
        assertEquals(d("1000"), txns.getValue(2).countedAmount())
    }

    @Test
    fun `a share an extra payment covered can still be edited, and owes the raise`() = runBlocking {
        val sam = samOverpaid()
        txn(3, "2000")
        repo.saveSplit(3, listOf(SplitShare("Sam", d("1000"))), use())
        assertEquals(LoanStatus.SETTLED, loans.getValue(sam).status)

        repo.saveSplit(3, listOf(SplitShare("Sam", d("1200"))))

        with(loans.getValue(sam)) {
            assertEquals(LoanStatus.ACTIVE, status)
            assertEquals(0, d("6200").compareTo(originalAmount))
            assertEquals(0, d("200").compareTo(remainingAmount))
        }

        repo.saveSplit(3, listOf(SplitShare("Sam", d("800"))))

        with(loans.getValue(sam)) {
            assertEquals(LoanStatus.SETTLED, status)
            assertEquals(0, BigDecimal.ZERO.compareTo(remainingAmount))
        }
        // Lowered below what the payment covers: the 200 beyond goes back to income, to offer again.
        assertEquals(d("200"), txns.getValue(2).countedAmount())
        assertEquals(0, d("200").compareTo(txns.getValue(2).loanCredit))
    }
}
