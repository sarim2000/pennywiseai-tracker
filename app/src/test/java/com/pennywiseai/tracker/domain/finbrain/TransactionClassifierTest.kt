package com.pennywiseai.tracker.domain.finbrain

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class TransactionClassifierTest {

    @Test
    fun `mandatory NEEDS and WANTS tags drive classification with category fallback`() {
        val month = YearMonth.of(2026, 3)
        val txns = listOf(
            NormalizedTransaction(
                id = 1L,
                amount = 1000.0,
                merchantName = "Metro Rent",
                category = "Rent & Housing",
                categoryDefaultTag = "NEEDS",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(2),
                tags = setOf("NEEDS")
            ),
            NormalizedTransaction(
                id = 2L,
                amount = 400.0,
                merchantName = "Cinema",
                category = "Entertainment",
                categoryDefaultTag = "WANTS",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(5),
                tags = setOf("WANTS")
            ),
            // Defensive: if a legacy tx has both tags, NEEDS wins.
            NormalizedTransaction(
                id = 3L,
                amount = 200.0,
                merchantName = "Mixed",
                category = "Groceries",
                categoryDefaultTag = "NEEDS",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(8),
                tags = setOf("NEEDS", "WANTS")
            ),
            // Defensive: no explicit tag uses categoryDefaultTag -> WANTS
            NormalizedTransaction(
                id = 4L,
                amount = 150.0,
                merchantName = "Pharmacy",
                category = "Healthcare",
                categoryDefaultTag = "NEEDS",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(10),
                tags = emptySet()
            ),
            NormalizedTransaction(
                id = 5L,
                amount = 50.0,
                merchantName = "Misc",
                category = "Others",
                categoryDefaultTag = null,
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(11),
                tags = emptySet()
            )
        )

        val agg = TransactionClassifier.aggregateByMonth(
            transactions = txns,
            countCreditCardAsExpense = false,
            ceilingMapping = CeilingCategoryMapping(housingCategories = setOf("Rent & Housing"))
        ).getValue(month)

        assertEquals(1350.0, agg.needs, 1e-6)
        assertEquals(450.0, agg.wants, 1e-6)
        assertEquals(1000.0, agg.housing, 1e-6)
    }

    @Test
    fun `respects credit card accounting mode and ignores transfers`() {
        val month = YearMonth.of(2026, 4)
        val txns = listOf(
            NormalizedTransaction(
                id = 1L,
                amount = 500.0,
                merchantName = "Cafe",
                category = "Food & Dining",
                type = NormalizedTxnType.CREDIT,
                date = month.atDay(3),
                tags = setOf("WANTS")
            ),
            NormalizedTransaction(
                id = 2L,
                amount = 500.0,
                merchantName = "Card Autopay",
                category = "Credit Card Payment",
                categoryBuiltinKey = "Credit Card Payment",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(20),
                tags = setOf("NEEDS")
            ),
            NormalizedTransaction(
                id = 3L,
                amount = 2000.0,
                merchantName = "Self Transfer",
                category = "Transfer",
                type = NormalizedTxnType.TRANSFER,
                date = month.atDay(15)
            ),
            NormalizedTransaction(
                id = 4L,
                amount = 1200.0,
                merchantName = "Index SIP",
                category = "Investments",
                type = NormalizedTxnType.INVESTMENT,
                date = month.atDay(16)
            )
        )

        val ccOn = TransactionClassifier.aggregateByMonth(txns, true, CeilingCategoryMapping()).getValue(month)
        assertEquals(500.0, ccOn.wants, 1e-6)
        assertEquals(0.0, ccOn.needs, 1e-6)
        assertEquals(1200.0, ccOn.investments, 1e-6)

        val ccOff = TransactionClassifier.aggregateByMonth(txns, false, CeilingCategoryMapping()).getValue(month)
        assertEquals(0.0, ccOff.wants, 1e-6)
        assertEquals(500.0, ccOff.needs, 1e-6)
        assertEquals(1200.0, ccOff.investments, 1e-6)
    }

    @Test
    fun `nets linked reimbursements and unlinked deduct-spent income`() {
        val month = YearMonth.of(2026, 5)
        val txns = listOf(
            NormalizedTransaction(
                id = 1L,
                amount = 1000.0,
                merchantName = "Client Dinner",
                category = "Food & Dining",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(4),
                tags = setOf("WANTS"),
                linkedExpenseOffset = 600.0
            ),
            NormalizedTransaction(
                id = 2L,
                amount = 600.0,
                merchantName = "Reimbursement",
                category = "Reimbursement",
                type = NormalizedTxnType.INCOME,
                date = month.atDay(6),
                linkedIncomeOffset = 600.0
            ),
            NormalizedTransaction(
                id = 3L,
                amount = 600.0,
                merchantName = "Office Snacks",
                category = "Groceries",
                type = NormalizedTxnType.EXPENSE,
                date = month.atDay(8),
                tags = setOf("NEEDS")
            ),
            NormalizedTransaction(
                id = 4L,
                amount = 200.0,
                merchantName = "Cashback",
                category = "Rewards",
                type = NormalizedTxnType.INCOME,
                date = month.atDay(12),
                deductSpent = true
            )
        )

        val agg = TransactionClassifier.aggregateByMonth(txns, false, CeilingCategoryMapping()).getValue(month)
        // Net spend before DEDUCT_SPENT: Wants = 400, Needs = 600 (total 1000). DEDUCT_SPENT = 200 reduces 20%.
        assertEquals(480.0, agg.needs, 1e-6)
        assertEquals(320.0, agg.wants, 1e-6)
        assertEquals(0.0, agg.income, 1e-6)
    }
}
