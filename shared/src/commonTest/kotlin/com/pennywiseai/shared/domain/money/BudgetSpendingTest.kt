package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import kotlin.test.Test
import kotlin.test.assertEquals

class BudgetSpendingTest {
    private val period = SpendingPeriod(10, 20)
    private val typed = limit("Investments", BudgetSpending.INVESTMENT)
    private val literal = limit("Investments")
    private val typeKey = BudgetBucketKey.of(typed.categoryName, typed.matchType)
    private val literalKey = BudgetBucketKey.of(literal.categoryName, literal.matchType)

    @Test
    fun sameNameCategoryAndTypeTrackDisjointAmountsAtOriginalCurrency() {
        val investment = row(400, "INVESTMENT", category = "Unrelated category").copy(
            splits = listOf(SharedTransactionSplit("Investments", 100), SharedTransactionSplit("Other", 300))
        )
        val rows = listOf(
            investment,
            row(100, "EXPENSE"),
            row(25, "INCOME", refund = true),
            row(99, "CREDIT"),
            row(50, "TRANSFER"),
            row(50, "INCOME"),
            row(50, "EXPENSE", category = "Other"),
            row(500, "INVESTMENT", currency = "USD"),
            row(600, "INVESTMENT", excluded = true),
            row(100, "INVESTMENT", occurred = 9),
            row(200, "INVESTMENT", occurred = 20),
            row(10, "INVESTMENT", currency = "jod", occurred = 10)
        )
        val combined = spending(listOf(literal, typed), rows)
        assertEquals(75L, combined.byBucket[literalKey])
        assertEquals(410L, combined.byBucket[typeKey])
        assertEquals(485L, combined.totalMinor)
        assertEquals(410L, spending(listOf(typed), rows).totalMinor)
        assertEquals(75L, spending(listOf(literal), rows).totalMinor)
        assertEquals(125L, spending(emptyList(), rows).totalMinor)
        // A localized label is still the same transaction type, even in a defensive read.
        assertEquals(410L, spending(listOf(typed, typed.copy(categoryName = "Broker contributions")), rows).totalMinor)
    }

    @Test
    fun categorySplitsKeepChildPrecedenceAndNetRefundsInsideTheirOwnLines() {
        val parent = limit("Household")
        val child = limit("Essentials")
        val rows = listOf(
            row(200, "EXPENSE", category = "Household").copy(
                splits = listOf(SharedTransactionSplit("Essentials", 75), SharedTransactionSplit("Repairs", 125))
            ),
            row(100, "INCOME", category = "Essentials", refund = true),
            row(65, "EXPENSE", category = "Repairs").copy(billShareMinor = 30),
            row(500, "INVESTMENT", category = "Essentials")
        )
        val parents = mapOf("Essentials" to "Household", "Repairs" to "Household")
        val amounts = spending(listOf(parent, child, typed), rows, parents)
        assertEquals(0L, amounts.byBucket[BudgetBucketKey.Category("Essentials")])
        assertEquals(160L, amounts.byBucket[BudgetBucketKey.Category("Household")])
        assertEquals(500L, amounts.byBucket[typeKey])
        assertEquals(660L, amounts.totalMinor)
        assertEquals(135L, spending(listOf(parent), rows, parents).totalMinor)
    }

    @Test
    fun floorsSignedRefundsAndSaturatesOnlyAtTheRepresentableLimit() {
        val refund = row(Long.MAX_VALUE, "INCOME", refund = true)
        val spend = row(Long.MAX_VALUE, "EXPENSE")
        val extra = row(40, "EXPENSE")
        val investment = row(Long.MAX_VALUE, "INVESTMENT")
        assertEquals(40L, spending(listOf(literal), listOf(spend, extra, refund)).totalMinor)
        assertEquals(40L, spending(listOf(literal), listOf(refund, spend, extra)).totalMinor)
        assertEquals(0L, spending(listOf(literal), listOf(refund, refund)).totalMinor)
        assertEquals(Long.MAX_VALUE, spending(listOf(typed), listOf(investment, investment)).totalMinor)
        assertEquals(Long.MAX_VALUE, spending(listOf(literal, typed), listOf(spend, investment)).totalMinor)
    }

    @Test
    fun rolloverScopeFollowsTheTypeAcrossDisplayLabels() {
        val original = SharedBudgetEntity(
            name = "Fixture budget", limitMinor = 1000, periodType = "monthly", startEpochMillis = 1,
            endEpochMillis = 2, groupType = "LIMIT", currency = "JOD", createdAtEpochMillis = 1,
            updatedAtEpochMillis = 1, repeatAnchor = 1, rolloverSinceEpochMillis = 1
        )
        val updated = original.copy(updatedAtEpochMillis = 30)
        val before = mapOf(typeKey to 100L, literalKey to 50L)
        val renamedType = BudgetBucketKey.of("Broker contributions", BudgetSpending.INVESTMENT)
        assertEquals(1L, BudgetCycles.rolloverSince(original, updated, before, mapOf(renamedType to 100L, literalKey to 50L), true))
        assertEquals(30L, BudgetCycles.rolloverSince(original, updated, before, mapOf(literalKey to 150L), true))
    }

    private fun spending(
        limits: List<SharedBudgetCategoryEntity>,
        rows: List<SharedRecentTransactionItem>,
        parents: Map<String, String> = emptyMap()
    ) = BudgetSpending.calculate("JOD", limits, rows, parents, period)

    private fun limit(name: String, matchType: String = "") =
        SharedBudgetCategoryEntity(budgetId = 1, categoryName = name, budgetAmountMinor = 1000, matchType = matchType)

    private fun row(
        amount: Long, type: String, category: String = "Investments", currency: String = "JOD",
        occurred: Long = 15, refund: Boolean = false, excluded: Boolean = false
    ) = SharedRecentTransactionItem(
        transactionId = 1, merchantName = "Fixture", category = category, amountMinor = amount,
        currency = currency, transactionType = type, occurredAtEpochMillis = occurred,
        note = null, bankName = null, accountLast4 = null, isRefund = refund, excludedFromAnalytics = excluded
    )
}
