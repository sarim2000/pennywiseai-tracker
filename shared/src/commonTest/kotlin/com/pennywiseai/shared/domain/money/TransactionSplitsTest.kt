package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Split accounting: parts for category figures, the row once for totals. Synthetic values. */
class TransactionSplitsTest {

    private fun row(
        amountMinor: Long,
        type: String = "EXPENSE",
        currency: String = "INR",
        category: String = "Others",
        refund: Boolean = false,
        splits: List<SharedTransactionSplit> = emptyList(),
    ) = SharedRecentTransactionItem(
        transactionId = 7L, merchantName = "Test Market", category = category, amountMinor = amountMinor,
        currency = currency, transactionType = type, occurredAtEpochMillis = 1L, note = null,
        bankName = null, accountLast4 = null, isRefund = refund, splits = splits
    )

    private fun part(category: String, amountMinor: Long) = SharedTransactionSplit(category, amountMinor)

    private fun byCategory(rows: List<SharedRecentTransactionItem>): Map<String, Long> =
        PeriodSpending.categoryRows(rows).groupBy { it.category }
            .mapValues { (_, parts) -> parts.sumOf { PeriodSpending.spendMinor(it) ?: 0L } }

    @Test
    fun aThirtySeventySplitCountsEachPartInItsCategoryAndTheRowOnceInTheTotal() {
        val split = row(10_000, category = "Shopping", splits = listOf(part("Groceries", 3_000), part("Household", 7_000)))
        val plain = row(2_500, category = "Groceries")

        assertEquals(mapOf("Groceries" to 5_500L, "Household" to 7_000L), byCategory(listOf(split, plain)))
        // The parent category gets nothing: its amount is all in the parts.
        assertNull(byCategory(listOf(split, plain))["Shopping"])

        val totals = PeriodSpending.totals(listOf(split, plain))
        assertEquals(listOf(CurrencyTotal("INR", 12_500)), totals.spent)
        assertEquals(2, totals.spendRows.size)
    }

    @Test
    fun aPartKeepsTheRowsIdCurrencyTypeAndRefund() {
        val refund = row(
            2_000, type = "INCOME", currency = "JOD", refund = true,
            splits = listOf(part("Groceries", 500), part("Household", 1_500))
        )
        val parts = PeriodSpending.categoryRows(listOf(refund))
        assertEquals(listOf(7L, 7L), parts.map { it.transactionId })
        assertEquals(listOf("JOD", "JOD"), parts.map { it.currency })
        // A split refund gives each part back to its own category.
        assertEquals(mapOf("Groceries" to -500L, "Household" to -1_500L), byCategory(listOf(refund)))
        assertEquals(listOf(CurrencyTotal("JOD", -2_000)), PeriodSpending.totals(listOf(refund)).spent)
    }

    @Test
    fun partsMustAddUpExactlyInMinorUnits_threeDecimals() {
        // 10.005 JOD is 10005 minor units.
        assertNull(TransactionSplits.problem(10_005, listOf(part("Groceries", 3_001), part("Household", 7_004))))
        assertNotNull(TransactionSplits.problem(10_005, listOf(part("Groceries", 3_001), part("Household", 7_003))))
        assertNotNull(TransactionSplits.problem(10_005, listOf(part("Groceries", 3_001), part("Household", 7_005))))
    }

    @Test
    fun aSplitNeedsTwoPositivePartsInDistinctCategories() {
        assertNull(TransactionSplits.problem(1_000, emptyList()))
        assertNotNull(TransactionSplits.problem(1_000, listOf(part("Groceries", 1_000))))
        assertNotNull(TransactionSplits.problem(1_000, listOf(part("Groceries", 1_000), part("Household", 0))))
        assertNotNull(TransactionSplits.problem(1_000, listOf(part("Groceries", 1_500), part("Household", -500))))
        assertNotNull(TransactionSplits.problem(1_000, listOf(part("Groceries", 500), part(" ", 500))))
        assertNotNull(TransactionSplits.problem(1_000, listOf(part("Groceries", 500), part("groceries ", 500))))
    }

    @Test
    fun partsThatOverflowAreRefusedNotWrapped() {
        val huge = listOf(part("Groceries", Long.MAX_VALUE), part("Household", Long.MAX_VALUE), part("Fuel", 2))
        // MAX + MAX + 2 wraps to 0.
        assertNotNull(TransactionSplits.problem(0, huge))
    }
}
