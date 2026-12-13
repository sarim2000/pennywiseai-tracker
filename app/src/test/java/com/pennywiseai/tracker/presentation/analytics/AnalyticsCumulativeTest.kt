package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class AnalyticsCumulativeTest {

    private fun tx(
        id: Long,
        type: TransactionType,
        amount: String,
        dateTime: LocalDateTime,
        category: String = "Investments",
        currency: String = "INR",
        bankName: String = "HDFC",
        accountNumber: String = "1234",
        excluded: Boolean = false,
        loanId: Long? = null,
        loanContribution: String? = null,
        transferPairId: String? = null,
        impact: BudgetImpactType? = null,
        budgetCategory: String? = null,
        splits: List<TransactionSplitEntity> = emptyList()
    ) = TransactionWithSplits(
        transaction = TransactionEntity(
            id = id,
            amount = BigDecimal(amount),
            merchantName = "Test",
            category = category,
            transactionType = type,
            dateTime = dateTime,
            bankName = bankName,
            accountNumber = accountNumber,
            transactionHash = "hash_$id",
            currency = currency,
            excludedFromAnalytics = excluded,
            loanId = loanId,
            loanContribution = loanContribution?.let(::BigDecimal),
            transferPairId = transferPairId,
            budgetImpactType = impact,
            budgetCategory = budgetCategory
        ),
        splits = splits
    )

    private val defaultCategories = listOf(
        CategoryEntity(name = "Food", color = "#FF0000", isIncome = false, isInvestment = false),
        CategoryEntity(name = "Salary", color = "#00FF00", isIncome = true, isInvestment = false),
        CategoryEntity(name = "Investments", color = "#0000FF", isIncome = false, isInvestment = true)
    )

    private val now = LocalDateTime.of(2026, 11, 28, 18, 0)

    private fun compute(
        rows: List<TransactionWithSplits>,
        period: TimePeriod = TimePeriod.ALL,
        range: Pair<LocalDate, LocalDate> = LocalDate.of(2016, 11, 28) to LocalDate.of(2026, 11, 28),
        typesFilter: Set<TransactionTypeFilter> = setOf(TransactionTypeFilter.INVESTMENT),
        currency: String = "INR",
        isUnified: Boolean = false,
        accountsFilter: Set<String>? = null,
        tagsFilter: Set<String>? = null,
        categoriesFilter: Set<String>? = null,
        profileId: Long? = null,
        balances: List<AccountBalanceEntity> = emptyList(),
        tagMap: Map<Long, List<String>> = emptyMap(),
        hiddenAccounts: Set<String> = emptySet(),
        isIncomeMasked: Boolean = false,
        convert: suspend (BigDecimal, String, String) -> BigDecimal? = { amt, _, _ -> amt }
    ): CumulativeSeriesState = runBlocking {
        buildCumulativeSeries(
            rows = rows,
            period = period,
            activeRange = range,
            typesFilter = typesFilter,
            selectedCurrency = currency,
            isUnified = isUnified,
            accountsFilter = accountsFilter,
            tagsFilter = tagsFilter,
            categoriesFilter = categoriesFilter,
            profileId = profileId,
            balances = balances,
            linkMap = emptyMap(),
            tagMap = tagMap,
            allCategories = defaultCategories,
            hiddenAccountKeys = hiddenAccounts,
            isIncomeMasked = isIncomeMasked,
            convertAmountOrNull = convert,
            today = now
        )
    }

    @Test
    fun `all-time cumulative adds individual transactions from 0 to today`() {
        val rows = listOf(
            tx(1, TransactionType.INVESTMENT, "10000", LocalDateTime.of(2024, 1, 10, 9, 30)),
            tx(2, TransactionType.INVESTMENT, "5000", LocalDateTime.of(2025, 6, 15, 14, 15)),
            tx(3, TransactionType.INVESTMENT, "15000", LocalDateTime.of(2026, 11, 20, 11, 0))
        )

        val state = compute(rows = rows)
        assertFalse(state.isPrivacyLocked)
        assertEquals(1, state.series.size)
        val pts = state.series.first().points

        // Anchor 0 at first tx day start, 3 tx points, trailing anchor at today
        assertEquals(5, pts.size)
        assertEquals(BigDecimal.ZERO, pts[0].balance)
        assertEquals(LocalDateTime.of(2024, 1, 10, 0, 0), pts[0].timestamp)

        assertEquals(BigDecimal("10000"), pts[1].balance)
        assertEquals(LocalDateTime.of(2024, 1, 10, 9, 30), pts[1].timestamp)

        assertEquals(BigDecimal("15000"), pts[2].balance)
        assertEquals(BigDecimal("30000"), pts[3].balance)

        assertEquals(BigDecimal("30000"), pts[4].balance)
        assertEquals(now, pts[4].timestamp)
    }

    @Test
    fun `negative adjustment or refund reduces cumulative running total`() {
        val rows = listOf(
            tx(1, TransactionType.INVESTMENT, "10000", LocalDateTime.of(2026, 11, 5, 10, 0)),
            tx(2, TransactionType.INVESTMENT, "-2500", LocalDateTime.of(2026, 11, 10, 12, 0))
        )

        val state = compute(rows = rows)
        val pts = state.series.first().points
        assertEquals(BigDecimal("10000"), pts[1].balance)
        assertEquals(BigDecimal("7500"), pts[2].balance)

        val spendRows = listOf(
            tx(3, TransactionType.EXPENSE, "1000", LocalDateTime.of(2026, 11, 5, 10, 0), category = "Food"),
            tx(
                4, TransactionType.INCOME, "300", LocalDateTime.of(2026, 11, 6, 11, 0),
                category = "Salary", impact = BudgetImpactType.DEDUCT_SPENT, budgetCategory = "Food"
            )
        )
        val spendState = compute(rows = spendRows, typesFilter = setOf(TransactionTypeFilter.EXPENSE))
        val spendPts = spendState.series.first().points
        assertEquals(BigDecimal("1000"), spendPts[1].balance)
        assertEquals(BigDecimal("700"), spendPts[2].balance)
    }

    @Test
    fun `narrower timeframe carries over prior transactions into baseline`() {
        val rows = listOf(
            tx(1, TransactionType.INVESTMENT, "50000", LocalDateTime.of(2025, 3, 1, 9, 0)),
            tx(2, TransactionType.INVESTMENT, "25000", LocalDateTime.of(2026, 10, 15, 10, 0)),
            tx(3, TransactionType.INVESTMENT, "10000", LocalDateTime.of(2026, 11, 12, 16, 45))
        )

        val state = compute(
            rows = rows,
            period = TimePeriod.THIS_MONTH,
            range = LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 30)
        )
        val pts = state.series.first().points
        assertEquals(3, pts.size)
        // Baseline at Nov 1 00:00 = 50000 + 25000
        assertEquals(LocalDateTime.of(2026, 11, 1, 0, 0), pts[0].timestamp)
        assertEquals(BigDecimal("75000"), pts[0].balance)
        // Nov 12 transaction adds 10000
        assertEquals(LocalDateTime.of(2026, 11, 12, 16, 45), pts[1].timestamp)
        assertEquals(BigDecimal("85000"), pts[1].balance)
        // Trailing anchor at today (Nov 28 18:00)
        assertEquals(now, pts[2].timestamp)
        assertEquals(BigDecimal("85000"), pts[2].balance)
    }

    @Test
    fun `narrower timeframe with prior history and zero window transactions shows flat carried-over line`() {
        val rows = listOf(
            tx(1, TransactionType.INVESTMENT, "40000", LocalDateTime.of(2026, 8, 1, 10, 0))
        )

        val state = compute(
            rows = rows,
            period = TimePeriod.THIS_MONTH,
            range = LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 30)
        )
        val pts = state.series.first().points
        assertEquals(2, pts.size)
        assertEquals(BigDecimal("40000"), pts[0].balance)
        assertEquals(BigDecimal("40000"), pts[1].balance)
    }

    @Test
    fun `privacy lock hides sensitive-only selection and strips income and investments from ALL`() {
        val rows = listOf(
            tx(1, TransactionType.EXPENSE, "500", LocalDateTime.of(2026, 11, 1, 10, 0), category = "Food"),
            tx(2, TransactionType.INCOME, "5000", LocalDateTime.of(2026, 11, 2, 10, 0), category = "Salary"),
            tx(3, TransactionType.INVESTMENT, "2000", LocalDateTime.of(2026, 11, 3, 10, 0), category = "Investments")
        )

        val lockedSensitive = compute(
            rows = rows,
            typesFilter = setOf(TransactionTypeFilter.INVESTMENT),
            isIncomeMasked = true
        )
        assertTrue(lockedSensitive.isPrivacyLocked)
        assertTrue(lockedSensitive.series.isEmpty())

        val lockedAll = compute(
            rows = rows,
            typesFilter = emptySet(),
            isIncomeMasked = true
        )
        assertFalse(lockedAll.isPrivacyLocked)
        assertEquals(listOf("Expense", "Spending"), lockedAll.series.map { it.label })
    }

    @Test
    fun `honors excluded accounts, transfer pairs, loan exclusions, and category splits`() {
        val rows = listOf(
            tx(1, TransactionType.EXPENSE, "1000", LocalDateTime.of(2026, 11, 1, 10, 0), category = "Food", excluded = true),
            tx(2, TransactionType.EXPENSE, "1000", LocalDateTime.of(2026, 11, 2, 10, 0), category = "Food", loanId = 5, loanContribution = "400"),
            tx(3, TransactionType.EXPENSE, "500", LocalDateTime.of(2026, 11, 3, 10, 0), category = "Food", bankName = "Hidden", accountNumber = "9999"),
            tx(
                id = 4,
                type = TransactionType.EXPENSE,
                amount = "1000",
                dateTime = LocalDateTime.of(2026, 11, 4, 10, 0),
                category = "Food",
                splits = listOf(
                    TransactionSplitEntity(id = 1, transactionId = 4, category = "Food", amount = BigDecimal("250")),
                    TransactionSplitEntity(id = 2, transactionId = 4, category = "Shopping", amount = BigDecimal("750"))
                )
            )
        )

        val state = compute(
            rows = rows,
            typesFilter = setOf(TransactionTypeFilter.EXPENSE),
            categoriesFilter = setOf("Food"),
            hiddenAccounts = setOf("Hidden_9999")
        )
        val pts = state.series.first().points
        // Tx 1 excluded, Tx 2 counts 600 (1000 - 400 loan), Tx 3 hidden account, Tx 4 split Food=250 -> total 850
        assertEquals(BigDecimal("600"), pts[1].balance)
        assertEquals(BigDecimal("850"), pts[2].balance)
    }

    @Test
    fun `returns empty series when no transactions match`() {
        val state = compute(rows = emptyList(), typesFilter = setOf(TransactionTypeFilter.INVESTMENT))
        assertFalse(state.isPrivacyLocked)
        assertTrue(state.series.isEmpty())
    }
}
