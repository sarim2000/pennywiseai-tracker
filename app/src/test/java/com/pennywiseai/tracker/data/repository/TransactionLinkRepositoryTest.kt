package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionLinkDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransactionLinkRepositoryTest {

    private val transactionLinkDao = mockk<TransactionLinkDao>(relaxed = true)
    private val transactionDao = mockk<TransactionDao>(relaxed = true)
    private val currencyConversionService = mockk<CurrencyConversionService>(relaxed = true)
    private val transactionSplitDao = mockk<TransactionSplitDao>(relaxed = true)

    private val repository = TransactionLinkRepository(
        transactionLinkDao,
        transactionDao,
        currencyConversionService,
        transactionSplitDao = transactionSplitDao
    )

    private fun txn(
        id: Long,
        amount: String,
        type: TransactionType = TransactionType.EXPENSE,
        currency: String = "INR",
        dateTime: LocalDateTime = LocalDateTime.now()
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal(amount),
        merchantName = "Merchant $id",
        category = "Category",
        transactionType = type,
        dateTime = dateTime,
        transactionHash = "hash_$id",
        currency = currency
    )

    @Test
    fun summaryCalculatesNetExpenseCorrectly() {
        val summary = LinkedTransactionSummary(
            transactionId = 1,
            totalExpenseOffset = BigDecimal("7000.00"),
            totalIncomeOffset = BigDecimal.ZERO,
            linkCount = 4
        )
        val originalAmount = BigDecimal("10250.00")

        assertEquals(BigDecimal("3250.00"), summary.netExpense(originalAmount))
        assertFalse(summary.isReimbursementEarnings(originalAmount))
        assertEquals(BigDecimal.ZERO, summary.reimbursementEarnings(originalAmount))
    }

    @Test
    fun summaryCalculatesReimbursementEarningsWhenOffsetExceedsExpense() {
        val summary = LinkedTransactionSummary(
            transactionId = 1,
            totalExpenseOffset = BigDecimal("110.00"),
            totalIncomeOffset = BigDecimal.ZERO,
            linkCount = 1
        )
        val originalAmount = BigDecimal("100.00")

        assertEquals(BigDecimal("-10.00"), summary.netExpense(originalAmount))
        assertTrue(summary.isReimbursementEarnings(originalAmount))
        assertEquals(BigDecimal("10.00"), summary.reimbursementEarnings(originalAmount))
    }

    @Test
    fun summaryCalculatesRemainingUnspentIncome() {
        val summary = LinkedTransactionSummary(
            transactionId = 2,
            totalExpenseOffset = BigDecimal.ZERO,
            totalIncomeOffset = BigDecimal("25000.00"),
            linkCount = 2
        )
        val originalLoan = BigDecimal("50000.00")

        assertEquals(BigDecimal("25000.00"), summary.netIncome(originalLoan))
    }

    @Test
    fun observeLinkedSummaryMapAggregatesOffsets() = runTest {
        val link1 = TransactionLinkEntity(id = 1, expenseId = 10, incomeId = 20, expenseAmount = BigDecimal("100"), incomeAmount = BigDecimal("100"))
        val link2 = TransactionLinkEntity(id = 2, expenseId = 10, incomeId = 21, expenseAmount = BigDecimal("150"), incomeAmount = BigDecimal("150"))
        val link3 = TransactionLinkEntity(id = 3, expenseId = 11, incomeId = 20, expenseAmount = BigDecimal("50"), incomeAmount = BigDecimal("50"))

        every { transactionLinkDao.getAllLinks() } returns flowOf(listOf(link1, link2, link3))

        val map = repository.observeLinkedSummaryMap().first()

        // Expense 10 has 2 links (100 + 150 = 250)
        assertEquals(2, map[10]?.linkCount)
        assertEquals(BigDecimal("250"), map[10]?.totalExpenseOffset)

        // Expense 11 has 1 link (50)
        assertEquals(1, map[11]?.linkCount)
        assertEquals(BigDecimal("50"), map[11]?.totalExpenseOffset)

        // Income 20 has 2 links (100 + 50 = 150)
        assertEquals(2, map[20]?.linkCount)
        assertEquals(BigDecimal("150"), map[20]?.totalIncomeOffset)

        // Income 21 has 1 link (150)
        assertEquals(1, map[21]?.linkCount)
        assertEquals(BigDecimal("150"), map[21]?.totalIncomeOffset)
    }

    @Test
    fun calculateSuggestedAmountsSameCurrency() = runTest {
        val expense = txn(1, "1000", TransactionType.EXPENSE)
        val income = txn(2, "400", TransactionType.INCOME)

        val (expAmt, incAmt) = repository.calculateSuggestedAmounts(expense, income)

        assertEquals(BigDecimal("400"), expAmt)
        assertEquals(BigDecimal("400"), incAmt)
    }

    @Test
    fun calculateSuggestedAmountsWithExistingDepletion() = runTest {
        val expense1 = txn(1, "1000", TransactionType.EXPENSE)
        val expense2 = txn(2, "500", TransactionType.EXPENSE)
        val income = txn(3, "600", TransactionType.INCOME)

        // Income 3 was already partially used by expense 1 (400 allocated)
        val link1 = TransactionLinkEntity(id = 1, expenseId = 1, incomeId = 3, expenseAmount = BigDecimal("400"), incomeAmount = BigDecimal("400"))
        coEvery { transactionLinkDao.getLinksForExpenseSync(2) } returns emptyList()
        coEvery { transactionLinkDao.getLinksForIncomeSync(3) } returns listOf(link1)

        val (expAmt, incAmt) = repository.calculateSuggestedAmounts(expense2, income)

        // Remaining income is 600 - 400 = 200. Expense 2 needs 500. So suggestion is 200.
        assertEquals(BigDecimal("200"), expAmt)
        assertEquals(BigDecimal("200"), incAmt)
    }

    @Test
    fun linkTransactionsClampsToRemainingAmounts() = runTest {
        val expense = txn(10, "500", TransactionType.EXPENSE)
        val income = txn(20, "200", TransactionType.INCOME)

        coEvery { transactionDao.getTransactionById(10) } returns expense
        coEvery { transactionDao.getTransactionById(20) } returns income
        coEvery { transactionLinkDao.getLinksForExpenseSync(10) } returns emptyList()
        coEvery { transactionLinkDao.getLinksForIncomeSync(20) } returns emptyList()

        val captured = mutableListOf<TransactionLinkEntity>()
        coEvery { transactionLinkDao.insertLink(capture(captured)) } returns 1L

        // Attempt to link 300, but income only has 200!
        repository.linkTransactions(10, 20, BigDecimal("300"), BigDecimal("300"))

        assertEquals(1, captured.size)
        assertEquals(BigDecimal("200"), captured[0].expenseAmount)
        assertEquals(BigDecimal("200"), captured[0].incomeAmount)
    }

    @Test
    fun adjustSplitsProportionallyScalesDownAndUpAccurately() = runTest {
        val initialSplits = listOf(
            TransactionSplitEntity(id = 1, transactionId = 10, category = "Food", amount = BigDecimal("600.00")),
            TransactionSplitEntity(id = 2, transactionId = 10, category = "Travel", amount = BigDecimal("400.00"))
        )

        val capturedSplits = mutableListOf<List<TransactionSplitEntity>>()
        coEvery { transactionSplitDao.getSplitsForTransactionSync(10) } returns initialSplits
        coEvery { transactionSplitDao.deleteSplitsForTransaction(10) } returns Unit
        coEvery { transactionSplitDao.insertSplits(capture(capturedSplits)) } returns Unit

        // 1. Scale down from 1000 to 750
        repository.adjustSplitsProportionally(10, BigDecimal("1000.00"), BigDecimal("750.00"))

        assertEquals(1, capturedSplits.size)
        val scaledDown = capturedSplits[0]
        assertEquals(2, scaledDown.size)
        assertEquals(BigDecimal("450.00"), scaledDown[0].amount)
        assertEquals(BigDecimal("300.00"), scaledDown[1].amount)
        assertEquals(BigDecimal("750.00"), scaledDown.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount })

        // 2. Scale back up from 750 to 1000
        coEvery { transactionSplitDao.getSplitsForTransactionSync(10) } returns scaledDown
        repository.adjustSplitsProportionally(10, BigDecimal("750.00"), BigDecimal("1000.00"))

        assertEquals(2, capturedSplits.size)
        val scaledUp = capturedSplits[1]
        assertEquals(BigDecimal("600.00"), scaledUp[0].amount)
        assertEquals(BigDecimal("400.00"), scaledUp[1].amount)
        assertEquals(BigDecimal("1000.00"), scaledUp.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount })
    }

    @Test
    fun linkTransactionsProportionallyAdjustsSplitsOnExpense() = runTest {
        val expense = txn(10, "1000", TransactionType.EXPENSE)
        val income = txn(20, "250", TransactionType.INCOME)

        val initialSplits = listOf(
            TransactionSplitEntity(id = 1, transactionId = 10, category = "Food", amount = BigDecimal("600.00")),
            TransactionSplitEntity(id = 2, transactionId = 10, category = "Travel", amount = BigDecimal("400.00"))
        )

        coEvery { transactionDao.getTransactionById(10) } returns expense
        coEvery { transactionDao.getTransactionById(20) } returns income
        coEvery { transactionLinkDao.getLinksForExpenseSync(10) } returns emptyList()
        coEvery { transactionLinkDao.getLinksForIncomeSync(20) } returns emptyList()
        coEvery { transactionSplitDao.getSplitsForTransactionSync(10) } returns initialSplits
        coEvery { transactionSplitDao.getSplitsForTransactionSync(20) } returns emptyList()

        val capturedSplits = mutableListOf<List<TransactionSplitEntity>>()
        coEvery { transactionSplitDao.deleteSplitsForTransaction(10) } returns Unit
        coEvery { transactionSplitDao.insertSplits(capture(capturedSplits)) } returns Unit

        repository.linkTransactions(10, 20, BigDecimal("250.00"), BigDecimal("250.00"))

        assertEquals(1, capturedSplits.size)
        val adjusted = capturedSplits[0]
        assertEquals(BigDecimal("450.00"), adjusted[0].amount)
        assertEquals(BigDecimal("300.00"), adjusted[1].amount)
        assertEquals(BigDecimal("750.00"), adjusted.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount })
    }
}
