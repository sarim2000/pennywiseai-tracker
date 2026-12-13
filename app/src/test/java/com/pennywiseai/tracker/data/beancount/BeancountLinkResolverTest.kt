package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class BeancountLinkResolverTest {

    private val categoryDao = mockk<CategoryDao>(relaxed = true)
    private val categoryResolver = BeancountCategoryResolver(categoryDao)
    private val linkResolver = BeancountLinkResolver(categoryResolver)

    @Test
    fun testResolveReceivableLinks() = runBlocking {
        coEvery { categoryDao.getAllCategoriesList() } returns emptyList()

        val dt = LocalDateTime.of(2026, 11, 15, 12, 0)
        val parentEntity = TransactionEntity(
            id = 1001,
            amount = BigDecimal("1000.00"),
            merchantName = "Amazon",
            category = "Electronics",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            transactionHash = "h1"
        )

        val childEntity = TransactionEntity(
            id = 1002,
            amount = BigDecimal("300.00"),
            merchantName = "Amazon Refund",
            category = "Refund",
            transactionType = TransactionType.INCOME,
            dateTime = dt.plusDays(3),
            transactionHash = "h2"
        )

        val parentBeancount = BeancountTransaction(
            date = LocalDate.of(2026, 11, 15),
            payee = "Amazon",
            links = setOf("pw-1001"),
            postings = listOf(
                BeancountPosting("Expenses:Needs:Electronics", BigDecimal("700.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("300.00"), "INR"),
                BeancountPosting("Assets:Bank:HDFC:1234", BigDecimal("-1000.00"), "INR")
            )
        )

        val childBeancount = BeancountTransaction(
            date = LocalDate.of(2026, 11, 18),
            payee = "Amazon Refund",
            links = setOf("pw-1001"),
            postings = listOf(
                BeancountPosting("Assets:Bank:HDFC:1234", BigDecimal("300.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("-300.00"), "INR")
            )
        )

        val contexts = listOf(
            BeancountLinkResolver.TransactionContext(parentBeancount, parentEntity),
            BeancountLinkResolver.TransactionContext(childBeancount, childEntity)
        )

        val result = linkResolver.resolveLinks(contexts)
        assertEquals(1, result.linksToInsert.size)

        val link = result.linksToInsert[0]
        assertEquals(1001L, link.expenseId)
        assertEquals(1002L, link.incomeId)
        assertEquals(BigDecimal("300.00"), link.expenseAmount)
        assertEquals(BigDecimal("300.00"), link.incomeAmount)
    }

    @Test
    fun testResolveMultiLegSplits() = runBlocking {
        coEvery { categoryDao.getAllCategoriesList() } returns emptyList()

        val dt = LocalDateTime.of(2026, 11, 20, 15, 0)
        val entity = TransactionEntity(
            id = 2001,
            amount = BigDecimal("500.00"),
            merchantName = "Supermarket",
            category = "General",
            transactionType = TransactionType.EXPENSE,
            dateTime = dt,
            transactionHash = "hSplit"
        )

        val beancountTx = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            payee = "Supermarket",
            postings = listOf(
                BeancountPosting("Expenses:Needs:Groceries", BigDecimal("350.00"), "INR"),
                BeancountPosting("Expenses:Wants:Stationery", BigDecimal("150.00"), "INR"),
                BeancountPosting("Assets:Bank:HDFC:1234", BigDecimal("-500.00"), "INR")
            )
        )

        val contexts = listOf(
            BeancountLinkResolver.TransactionContext(beancountTx, entity)
        )

        val result = linkResolver.resolveLinks(contexts)
        assertEquals(2, result.splitsToInsert.size)
        assertEquals("Groceries", result.splitsToInsert[0].category)
        assertEquals(BigDecimal("350.00"), result.splitsToInsert[0].amount)
        assertEquals("Stationery", result.splitsToInsert[1].category)
        assertEquals(BigDecimal("150.00"), result.splitsToInsert[1].amount)
    }

    @Test
    fun testResolveMultipleExpensesLinkedToOneIncomeAccurateAmounts() = runBlocking {
        coEvery { categoryDao.getAllCategoriesList() } returns emptyList()

        val dt = LocalDateTime.of(2026, 11, 19, 12, 0)
        val exp1 = TransactionEntity(id = 1, amount = BigDecimal("105.00"), merchantName = "Bharat", category = "Bills & Utilities", transactionType = TransactionType.EXPENSE, dateTime = dt, transactionHash = "h1")
        val exp2 = TransactionEntity(id = 2, amount = BigDecimal("80.00"), merchantName = "Merchant2", category = "Others", transactionType = TransactionType.EXPENSE, dateTime = dt, transactionHash = "h2")
        val inc = TransactionEntity(id = 3, amount = BigDecimal("8010.00"), merchantName = "Employer", category = "Income", transactionType = TransactionType.INCOME, dateTime = dt.minusDays(5), transactionHash = "h3")

        val exp1Bc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 19),
            payee = "Bharat",
            links = setOf("pw-exp1"),
            postings = listOf(
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("105.00"), "INR"),
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("-105.00"), "INR")
            )
        )
        val exp2Bc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 19),
            payee = "Merchant2",
            links = setOf("pw-exp2"),
            postings = listOf(
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("80.00"), "INR"),
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("-80.00"), "INR")
            )
        )
        val incBc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 14),
            payee = "Employer",
            links = setOf("pw-exp1", "pw-exp2"),
            postings = listOf(
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("8010.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("-185.00"), "INR"),
                BeancountPosting("Income:Income", BigDecimal("-7825.00"), "INR")
            )
        )

        val contexts = listOf(
            BeancountLinkResolver.TransactionContext(exp1Bc, exp1),
            BeancountLinkResolver.TransactionContext(exp2Bc, exp2),
            BeancountLinkResolver.TransactionContext(incBc, inc)
        )

        val result = linkResolver.resolveLinks(contexts)
        assertEquals(2, result.linksToInsert.size)

        val linkExp1 = result.linksToInsert.first { it.expenseId == 1L }
        assertEquals(3L, linkExp1.incomeId)
        assertEquals(BigDecimal("105.00"), linkExp1.expenseAmount)
        assertEquals(BigDecimal("105.00"), linkExp1.incomeAmount)

        val linkExp2 = result.linksToInsert.first { it.expenseId == 2L }
        assertEquals(3L, linkExp2.incomeId)
        // Must be exactly 80.00, NOT 185.00!
        assertEquals(BigDecimal("80.00"), linkExp2.expenseAmount)
        assertEquals(BigDecimal("80.00"), linkExp2.incomeAmount)
    }

    @Test
    fun testResolveMultiLegIncomeSplits() = runBlocking {
        coEvery { categoryDao.getAllCategoriesList() } returns emptyList()

        val dt = LocalDateTime.of(2026, 11, 14, 10, 0)
        val inc = TransactionEntity(id = 3, amount = BigDecimal("8010.00"), merchantName = "Employer", category = "Income", transactionType = TransactionType.INCOME, dateTime = dt, transactionHash = "h3")

        val incBc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 14),
            payee = "Employer",
            postings = listOf(
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("8010.00"), "INR"),
                BeancountPosting("Income:Salary", BigDecimal("-4005.00"), "INR"),
                BeancountPosting("Income:Bonus", BigDecimal("-4005.00"), "INR")
            )
        )

        val contexts = listOf(BeancountLinkResolver.TransactionContext(incBc, inc))
        val result = linkResolver.resolveLinks(contexts)
        assertEquals(2, result.splitsToInsert.size)
        assertEquals("Salary", result.splitsToInsert[0].category)
        assertEquals(BigDecimal("4005.00"), result.splitsToInsert[0].amount)
        assertEquals("Bonus", result.splitsToInsert[1].category)
        assertEquals(BigDecimal("4005.00"), result.splitsToInsert[1].amount)
    }

    @Test
    fun testResolveMultiLinkWithExplicitMetadata() = runBlocking {
        coEvery { categoryDao.getAllCategoriesList() } returns emptyList()

        val dt = LocalDateTime.of(2026, 11, 3, 10, 0)
        val exp1 = TransactionEntity(id = 51, amount = BigDecimal("100.00"), merchantName = "M1", category = "Food", transactionType = TransactionType.EXPENSE, dateTime = dt, transactionHash = "hash5852")
        val exp2 = TransactionEntity(id = 52, amount = BigDecimal("4000.00"), merchantName = "M2", category = "Rent", transactionType = TransactionType.EXPENSE, dateTime = dt, transactionHash = "hash3cdc")
        val inc = TransactionEntity(id = 53, amount = BigDecimal("11405.00"), merchantName = "Emp", category = "Income", transactionType = TransactionType.INCOME, dateTime = dt, transactionHash = "hashInc")

        val exp1Bc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 3),
            payee = "M1",
            links = setOf("pw-58523129"),
            postings = listOf(
                BeancountPosting("Expenses:Needs:Food", BigDecimal("38.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("62.00"), "INR"),
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("-100.00"), "INR")
            )
        )
        val exp2Bc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 3),
            payee = "M2",
            links = setOf("pw-3cdcf0ba"),
            postings = listOf(
                BeancountPosting("Expenses:Needs:Rent", BigDecimal("667.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("3333.00"), "INR"),
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("-4000.00"), "INR")
            )
        )
        val incBc = BeancountTransaction(
            date = LocalDate.of(2026, 11, 3),
            payee = "Emp",
            links = linkedSetOf("pw-58523129", "pw-3cdcf0ba"),
            metadata = mapOf("links" to "pw-58523129:62.00 | pw-3cdcf0ba:3333.00"),
            postings = listOf(
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("11405.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("-62.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("-3333.00"), "INR"),
                BeancountPosting("Income:Income", BigDecimal("-8010.00"), "INR")
            )
        )

        val contexts = listOf(
            BeancountLinkResolver.TransactionContext(exp1Bc, exp1),
            BeancountLinkResolver.TransactionContext(exp2Bc, exp2),
            BeancountLinkResolver.TransactionContext(incBc, inc)
        )

        val result = linkResolver.resolveLinks(contexts)
        assertEquals(2, result.linksToInsert.size)

        val link1 = result.linksToInsert.first { it.expenseId == 51L }
        assertEquals(BigDecimal("62.00"), link1.expenseAmount)
        assertEquals(BigDecimal("62.00"), link1.incomeAmount)

        val link2 = result.linksToInsert.first { it.expenseId == 52L }
        assertEquals(BigDecimal("3333.00"), link2.expenseAmount)
        assertEquals(BigDecimal("3333.00"), link2.incomeAmount)
    }
}
