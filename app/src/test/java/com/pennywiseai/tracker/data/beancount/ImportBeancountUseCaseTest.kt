package com.pennywiseai.tracker.data.beancount

import android.content.Context
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class ImportBeancountUseCaseTest {

    private val context = mockk<Context>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>(relaxed = true)
    private val beancountParser = mockk<BeancountParser>(relaxed = true)
    private val categoryResolver = mockk<BeancountCategoryResolver>(relaxed = true)
    private val accountResolver = mockk<BeancountAccountResolver>(relaxed = true)
    private val deduplicator = mockk<BeancountDeduplicator>(relaxed = true)
    private val linkResolver = mockk<BeancountLinkResolver>(relaxed = true)

    private val useCase = ImportBeancountUseCase(
        context = context,
        database = database,
        beancountParser = beancountParser,
        categoryResolver = categoryResolver,
        accountResolver = accountResolver,
        deduplicator = deduplicator,
        linkResolver = linkResolver
    )

    @Test
    fun testInferTransactionDetails_linkedIncome_withoutExplicitAmount() {
        // Income of 95 linked to an expense of 66 exported as:
        // Assets:Bank:ICICIBank:XXXX 95.00 INR
        // Assets:Receivables:Pending -66.00 INR
        // Income:Income -29.00 INR
        val tx = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Employer",
            narration = "Salary reimbursement",
            postings = listOf(
                BeancountPosting("Assets:Bank:ICICIBank:XXXX", BigDecimal("95.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("-66.00"), "INR"),
                BeancountPosting("Income:Income", BigDecimal("-29.00"), "INR")
            )
        )

        val details = useCase.inferTransactionDetails(tx)
        assertEquals(TransactionType.INCOME, details.type)
        assertEquals(BigDecimal("95.00"), details.amount)
        assertEquals("Assets:Bank:ICICIBank:XXXX", details.bankAccount)
        assertEquals("Income:Income", details.categoryAccount)
    }

    @Test
    fun testInferTransactionDetails_linkedIncome_withExplicitAmountMetadata() {
        val tx = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Employer",
            narration = "Salary reimbursement",
            metadata = mapOf("amount" to "95.00"),
            postings = listOf(
                BeancountPosting("Assets:Bank:ICICIBank:XXXX", BigDecimal("95.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("-66.00"), "INR"),
                BeancountPosting("Income:Income", BigDecimal("-29.00"), "INR")
            )
        )

        val details = useCase.inferTransactionDetails(tx)
        assertEquals(TransactionType.INCOME, details.type)
        assertEquals(BigDecimal("95.00"), details.amount)
    }

    @Test
    fun testInferTransactionDetails_linkedExpense_splitsReceivable() {
        val tx = BeancountTransaction(
            date = LocalDate.of(2026, 11, 15),
            flag = "*",
            payee = "Decathlon",
            narration = "Sports Gear",
            postings = listOf(
                BeancountPosting("Expenses:Needs:Shopping", BigDecimal("700.00"), "INR"),
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("300.00"), "INR"),
                BeancountPosting("Assets:Bank:HDFC:1234", BigDecimal("-1000.00"), "INR")
            )
        )

        val details = useCase.inferTransactionDetails(tx)
        assertEquals(TransactionType.EXPENSE, details.type)
        assertEquals(BigDecimal("1000.00"), details.amount)
        assertEquals("Assets:Bank:HDFC:1234", details.bankAccount)
        assertEquals("Expenses:Needs:Shopping", details.categoryAccount)
    }

    @Test
    fun testReconstructExcludedCustomDirective() {
        val custom = BeancountCustom(
            date = LocalDate.of(2026, 11, 20),
            type = "custom",
            values = listOf("pennywise-excluded-transaction", "Coffee Shop", "Food & Dining"),
            tags = setOf("Needs", "Coffee"),
            links = setOf("pw-12345678"),
            metadata = mapOf(
                "bank_account" to "Assets:Bank:HDFC:1234",
                "category_account" to "Expenses:Needs:FoodAndDining",
                "amount" to "150.00",
                "currency" to "INR",
                "status" to "recurring",
                "classification" to "business"
            )
        )

        val ledger = BeancountLedger(listOf(custom))
        org.junit.Assert.assertEquals(1, ledger.transactions.size)
        val tx = ledger.transactions[0]
        org.junit.Assert.assertEquals("Coffee Shop", tx.payee)
        org.junit.Assert.assertEquals("Food & Dining", tx.narration)
        org.junit.Assert.assertTrue(tx.tags.contains("Needs"))
        org.junit.Assert.assertTrue(tx.tags.contains("Coffee"))
        org.junit.Assert.assertTrue(tx.links.contains("pw-12345678"))
        org.junit.Assert.assertEquals("true", tx.metadata["excluded_from_analytics"])
        org.junit.Assert.assertEquals("recurring", tx.metadata["status"])
        org.junit.Assert.assertEquals("business", tx.metadata["classification"])

        val details = useCase.inferTransactionDetails(tx)
        org.junit.Assert.assertEquals(BigDecimal("150.00"), details.amount)
        org.junit.Assert.assertEquals("Assets:Bank:HDFC:1234", details.bankAccount)
        org.junit.Assert.assertEquals("Expenses:Needs:FoodAndDining", details.categoryAccount)
    }

    @Test
    fun testInferTransactionDetails_fullyRefundedExpense_usesNarrationCategory() {
        val tx = BeancountTransaction(
            date = LocalDate.of(2026, 11, 19),
            flag = "*",
            payee = "Bharat",
            narration = "Bills & Utilities",
            links = setOf("pw-xxxxxx"),
            postings = listOf(
                BeancountPosting("Assets:Receivables:Pending", BigDecimal("105.00"), "INR"),
                BeancountPosting("Assets:Bank:IndusindBank:1234", BigDecimal("-105.00"), "INR")
            )
        )

        val details = useCase.inferTransactionDetails(tx)
        assertEquals(TransactionType.EXPENSE, details.type)
        assertEquals(BigDecimal("105.00"), details.amount)
        assertEquals("Assets:Bank:IndusindBank:1234", details.bankAccount)
        assertEquals("Expenses:Wants:Bills & Utilities", details.categoryAccount)
        assertEquals(false, details.hasNeedsPrefix)
        assertEquals(true, details.hasWantsPrefix)
    }

    @Test
    fun testInferTransactionDetails_needsAndWantsBuckets() {
        val txNeeds = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Nature's Basket",
            narration = "Groceries",
            postings = listOf(
                BeancountPosting("Expenses:Needs:Groceries", BigDecimal("500.00"), "INR"),
                BeancountPosting("Assets:Bank:HDFC:1234", BigDecimal("-500.00"), "INR")
            )
        )
        val detailsNeeds = useCase.inferTransactionDetails(txNeeds)
        assertEquals(TransactionType.EXPENSE, detailsNeeds.type)
        assertEquals(true, detailsNeeds.hasNeedsPrefix)
        assertEquals(false, detailsNeeds.hasWantsPrefix)

        val txWants = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Zara",
            narration = "Shopping",
            postings = listOf(
                BeancountPosting("Expenses:Wants:Shopping", BigDecimal("1200.00"), "INR"),
                BeancountPosting("Liabilities:CreditCard:ICICI:5678", BigDecimal("-1200.00"), "INR")
            )
        )
        val detailsWants = useCase.inferTransactionDetails(txWants)
        assertEquals(TransactionType.CREDIT, detailsWants.type)
        assertEquals(false, detailsWants.hasNeedsPrefix)
        assertEquals(true, detailsWants.hasWantsPrefix)
    }

    @Test
    fun testInferTransactionDetails_noPrefix_standardExpensesAccount() {
        val tx = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Local Market",
            narration = "Groceries",
            postings = listOf(
                BeancountPosting("Expenses:Groceries", BigDecimal("350.00"), "INR"),
                BeancountPosting("Assets:Bank:HDFC:1234", BigDecimal("-350.00"), "INR")
            )
        )
        val details = useCase.inferTransactionDetails(tx)
        assertEquals(TransactionType.EXPENSE, details.type)
        assertEquals(false, details.hasNeedsPrefix)
        assertEquals(false, details.hasWantsPrefix)
        assertEquals("Expenses:Groceries", details.categoryAccount)
    }

    @Test
    fun testInferTransactionDetails_shortAccount_matchesNeedsAndWants() {
        val txNeeds = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Cash Withdrawal",
            narration = "General Need",
            postings = listOf(
                BeancountPosting("Expenses:Needs", BigDecimal("100.00"), "INR"),
                BeancountPosting("Assets:Cash", BigDecimal("-100.00"), "INR")
            )
        )
        val detailsNeeds = useCase.inferTransactionDetails(txNeeds)
        assertEquals(true, detailsNeeds.hasNeedsPrefix)
        assertEquals(false, detailsNeeds.hasWantsPrefix)

        val txWants = BeancountTransaction(
            date = LocalDate.of(2026, 11, 20),
            flag = "*",
            payee = "Cash Withdrawal",
            narration = "General Want",
            postings = listOf(
                BeancountPosting("Expenses:Wants", BigDecimal("200.00"), "INR"),
                BeancountPosting("Assets:Cash", BigDecimal("-200.00"), "INR")
            )
        )
        val detailsWants = useCase.inferTransactionDetails(txWants)
        assertEquals(false, detailsWants.hasNeedsPrefix)
        assertEquals(true, detailsWants.hasWantsPrefix)
    }
}
