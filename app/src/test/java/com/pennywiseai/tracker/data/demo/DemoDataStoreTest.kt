package com.pennywiseai.tracker.data.demo

import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class DemoDataStoreTest {

    private lateinit var demoDataStore: DemoDataStore

    @Before
    fun setUp() {
        demoDataStore = DemoDataStore()
        demoDataStore.initDemoData("USD")
    }

    @Test
    fun `demo store provides realistic demo accounts`() = runTest {
        val accounts = demoDataStore.accounts.first()
        assertEquals(5, accounts.size)

        // Verifies accounts cover checking, savings, credit, investment, cash
        val accountTypes = accounts.map { it.accountType }.toSet()
        assertTrue(accountTypes.contains("CURRENT"))
        assertTrue(accountTypes.contains("SAVINGS"))
        assertTrue(accountTypes.contains("CREDIT"))
        assertTrue(accountTypes.contains("INVESTMENT"))
        assertTrue(accountTypes.contains("CASH"))

        // Investment account exists and has positive balance
        val investmentAccount = accounts.find { it.accountType == "INVESTMENT" }
        assertNotNull(investmentAccount)
        assertTrue(investmentAccount!!.balance > BigDecimal.ZERO)
    }

    @Test
    fun `demo store provides transactions covering all transaction types`() = runTest {
        val txns = demoDataStore.transactions.first()
        assertTrue(txns.size >= 15)

        val types = txns.map { it.transactionType }.toSet()
        assertTrue(types.contains(TransactionType.EXPENSE))
        assertTrue(types.contains(TransactionType.INCOME))
        assertTrue(types.contains(TransactionType.TRANSFER))
        assertTrue(types.contains(TransactionType.CREDIT))
        assertTrue(types.contains(TransactionType.INVESTMENT))
    }

    @Test
    fun `demo store includes split transaction with multiple category splits`() = runTest {
        val txns = demoDataStore.transactions.first()
        val splitTxn = txns.find { it.id == 9002L }
        assertNotNull(splitTxn)

        val splits = demoDataStore.splits.first()[9002L]
        assertNotNull(splits)
        assertEquals(3, splits!!.size)
        val splitTotal = splits.fold(BigDecimal.ZERO) { acc, s -> acc.add(s.amount) }
        assertEquals(splitTxn!!.amount, splitTotal)
    }

    @Test
    fun `demo store includes linked transactions and summary flow`() = runTest {
        val links = demoDataStore.links.first()
        assertTrue(links.isNotEmpty())

        val link = links.first()
        assertEquals(9006L, link.expenseId)
        assertEquals(9007L, link.incomeId)

        val summaryMap = demoDataStore.observeLinkedSummaryMap().first()
        val expenseSummary = summaryMap[9006L]
        assertNotNull(expenseSummary)
        assertTrue(expenseSummary!!.linkCount > 0)
        assertEquals(link.expenseAmount, expenseSummary.totalExpenseOffset)

        val incomeSummary = summaryMap[9007L]
        assertNotNull(incomeSummary)
        assertTrue(incomeSummary!!.linkCount > 0)
        assertEquals(link.incomeAmount, incomeSummary.totalIncomeOffset)
    }

    @Test
    fun `demo store includes excluded from analytics transaction`() = runTest {
        val txns = demoDataStore.transactions.first()
        val excludedTxn = txns.find { it.excludedFromAnalytics }
        assertNotNull(excludedTxn)
        assertEquals(9013L, excludedTxn!!.id)
    }

    @Test
    fun `demo store supports adding updating and deleting transactions`() = runTest {
        val newTxn = TransactionEntity(
            id = 9999L,
            amount = BigDecimal("49.99"),
            merchantName = "Demo Bookstore",
            category = "Education",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            currency = "USD",
            accountNumber = "4321",
            bankName = "Chase Total Checking",
            transactionHash = "hash_9999"
        )

        // Insert
        val generatedId = demoDataStore.insertTransaction(newTxn)
        var txns = demoDataStore.transactions.first()
        val inserted = txns.find { it.id == generatedId }
        assertNotNull(inserted)

        // Update
        demoDataStore.updateTransaction(inserted!!.copy(merchantName = "Updated Bookstore"))
        txns = demoDataStore.transactions.first()
        assertEquals("Updated Bookstore", txns.find { it.id == generatedId }?.merchantName)

        // Delete
        demoDataStore.deleteTransaction(generatedId)
        txns = demoDataStore.transactions.first()
        val deleted = txns.find { it.id == generatedId }
        assertTrue(deleted == null || deleted.isDeleted)
    }

    @Test
    fun `demo store provides subscriptions and tags`() = runTest {
        val subs = demoDataStore.subscriptions.first()
        assertEquals(3, subs.size)
        assertTrue(subs.any { it.merchantName.contains("Netflix") })

        val tagsMap = demoDataStore.tags.first()
        assertTrue(tagsMap.isNotEmpty())
        assertTrue(tagsMap.values.flatten().contains("Business"))
    }

    @Test
    fun `demo store initializes with specified currency`() = runTest {
        demoDataStore.initDemoData("INR")
        val txns = demoDataStore.transactions.first()
        assertTrue(txns.isNotEmpty())
        assertTrue(txns.filter { it.id != 9049L }.all { it.currency == "INR" })
        assertEquals("EUR", txns.first { it.id == 9049L }.currency)

        val accounts = demoDataStore.accounts.first()
        assertTrue(accounts.all { it.currency == "INR" })
    }

    @Test
    fun `repository returns demo transaction by id and splits while bypassDemo reads dao`() = runTest {
        val dao = mockk<TransactionDao>(relaxed = true) {
            coEvery { getTransactionById(any()) } returns null
        }
        val splitDao = mockk<TransactionSplitDao>(relaxed = true) {
            coEvery { hasSplits(any()) } returns false
        }
        val demoManager = mockk<DemoModeManager> {
            every { isDemoActive } returns true
        }
        val repo = TransactionRepository(
            transactionDao = dao,
            transactionSplitDao = splitDao,
            userPreferencesRepository = mockk(relaxed = true),
            categoryDao = mockk(relaxed = true),
            goalRepository = mockk(relaxed = true),
            demoModeManager = demoManager,
            demoDataStore = demoDataStore
        )

        // Demo transaction 9001 and split transaction 9002 must be served from DemoDataStore
        val demoTxn = repo.getTransactionById(9001L)
        assertNotNull(demoTxn)
        assertEquals("Sweetgreen", demoTxn!!.merchantName)
        assertTrue(repo.hasSplits(9002L))
        assertFalse(repo.hasSplits(9001L))

        // bypassDemo = true still hits the real DAO
        assertNull(repo.getTransactionById(9001L, bypassDemo = true))

        // Deleting a demo transaction updates DemoDataStore without hitting the real DAO
        repo.deleteTransaction(demoTxn)
        val afterDelete = repo.getTransactionById(9001L)
        assertTrue(afterDelete == null || afterDelete.isDeleted)
        coVerify(exactly = 0) { dao.softDeleteTransaction(9001L) }
    }

    @Test
    fun `demo store includes multi-linked transaction and newly added income categories`() = runTest {
        val txns = demoDataStore.transactions.first()
        val multiLinkedTxn = txns.find { it.id == 9016L }
        assertNotNull(multiLinkedTxn)

        val summaryMap = demoDataStore.observeLinkedSummaryMap().first()
        val expenseSummary = summaryMap[9016L]
        assertNotNull(expenseSummary)
        assertEquals(2, expenseSummary!!.linkCount)
        assertEquals(BigDecimal("250.00"), expenseSummary.totalExpenseOffset)

        val categories = txns.map { it.category }.toSet()
        assertTrue(categories.contains("Interest"))
        assertTrue(categories.contains("Refund"))
        assertTrue(categories.contains("Reimbursement"))
        assertTrue(categories.contains("Rewards"))

        val excludedCount = txns.count { it.excludedFromAnalytics }
        assertTrue(excludedCount >= 2)
    }
}
