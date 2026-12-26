package com.pennywiseai.tracker.data.repository

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.BudgetCategoryEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.model.BudgetScopes
import com.pennywiseai.tracker.presentation.budgetgroups.BudgetGroupEditUiState
import com.pennywiseai.tracker.presentation.budgetgroups.BudgetGroupEditViewModel
import com.pennywiseai.tracker.utils.inAppLanguage
import com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * A budget is marked incomplete only for its own spending that had no rate (#670), and
 * a new budget's limit reads as the figure its form showed (#1417).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetSummaryProviderTest {

    private val today = LocalDate.of(2026, 11, 16)
    private val window = BudgetWindow(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 30)

    private fun budget(id: Long, name: String, vararg categories: String, rollover: Boolean = false) = BudgetWithCategories(
        BudgetEntity(
            id = id, name = name, limitAmount = BigDecimal("500"), periodType = BudgetPeriodType.MONTHLY,
            startDate = window.start, endDate = window.end, groupType = BudgetGroupType.LIMIT,
            rolloverEnabled = rollover, rolloverSince = window.start
        ),
        categories.map { BudgetCategoryEntity(budgetId = id, categoryName = it) }
    )

    private fun tx(id: Long, amount: String, category: String, currency: String, type: TransactionType = TransactionType.EXPENSE) =
        TransactionWithSplits(
            TransactionEntity(
                id = id, amount = BigDecimal(amount), merchantName = "M", category = category,
                transactionType = type, dateTime = today.atTime(12, 0), currency = currency,
                transactionHash = "h$id"
            ),
            emptyList()
        )

    private fun provider(
        unified: Boolean,
        budgets: List<BudgetWithCategories>,
        transactions: List<TransactionWithSplits>,
        parentOf: Map<String, String> = emptyMap(),
        // USD converts 1:1; XYZ has never had a rate.
        rate: (amount: BigDecimal, from: String) -> BigDecimal? = { amount, from -> amount.takeIf { from != "XYZ" } },
        base: String = "JOD",
        display: String = "JOD"
    ): BudgetSummaryProvider {
        val prefs = mockk<CurrencyPreferences> {
            every { baseCurrency } returns flowOf(base)
            every { unifiedCurrencyMode } returns flowOf(unified)
            every { displayCurrency } returns flowOf(display)
        }
        val raw = BudgetGroupSpendingRaw(
            budgetsWithCategories = budgets,
            windowedSpend = budgets.map { WindowSpending(it.budget.id, window, transactions) },
            daysElapsed = 16,
            daysRemaining = 15,
            today = today,
            globalStartDay = 1,
            isCurrentMonth = true,
            currentWindows = budgets.associate { it.budget.id to window },
            parentOf = parentOf
        )
        // The base-currency path's own figures; only the flag is under test here.
        val baseSummary = BudgetOverallSummary(
            groups = budgets.map {
                BudgetGroupSpending(
                    group = it, categorySpending = emptyList(), totalBudget = BigDecimal("500"),
                    totalActual = BigDecimal.ZERO, remaining = BigDecimal("500"), percentageUsed = 0f,
                    dailyAllowance = BigDecimal.ZERO, daysRemaining = 15, daysElapsed = 16,
                    windowStart = window.start, windowEnd = window.end, windowDays = window.days
                )
            },
            totalIncome = BigDecimal.ZERO, totalLimitBudget = BigDecimal.ZERO, totalLimitSpent = BigDecimal.ZERO,
            totalTargetGoal = BigDecimal.ZERO, totalTargetActual = BigDecimal.ZERO,
            totalExpectedBudget = BigDecimal.ZERO, totalExpectedActual = BigDecimal.ZERO,
            netSavings = BigDecimal.ZERO, savingsRate = 0f, dailyAllowance = BigDecimal.ZERO,
            daysRemaining = 15, currency = "JOD"
        )
        val repo = mockk<BudgetGroupRepository> {
            every { getGroupSpendingAllCurrencies(any(), any(), any()) } returns flowOf(raw)
            every { getGroupSpending(any(), any(), base, any()) } returns flowOf(baseSummary)
            coEvery { parentOf() } returns parentOf
        }
        val conversion = mockk<CurrencyConversionService> {
            coEvery { convertAmountOrNull(any(), any(), any(), any()) } answers { rate(firstArg(), secondArg()) }
            every { getAllRatesFlow() } returns flowOf(emptyList())
        }
        return BudgetSummaryProvider(repo, prefs, conversion)
    }

    private fun flags(provider: BudgetSummaryProvider) = runBlocking {
        provider.summary(YearMonth.from(today), flagUncounted = true).first()
            .groups.associate { it.group.budget.name to it.hasUnconvertedSpend }
    }

    @Test
    fun `unified - only the budget whose category had no rate is incomplete`() {
        val flags = flags(
            provider(
                unified = true,
                budgets = listOf(budget(1, "Food", "Food"), budget(2, "Fun", "Fun")),
                transactions = listOf(tx(1, "10", "Food", "XYZ"), tx(2, "20", "Fun", "USD"))
            )
        )
        assertEquals(mapOf("Food" to true, "Fun" to false), flags)
    }

    @Test
    fun `unified - a budget with no categories is incomplete for card spend with no rate`() {
        // It counts card spend as its native card does, so leaving one out reads low.
        val all = budget(1, "Everything")
        assertEquals(
            mapOf("Everything" to true),
            flags(provider(true, listOf(all), listOf(tx(1, "10", "Others", "XYZ", TransactionType.CREDIT))))
        )
        assertEquals(
            mapOf("Everything" to true),
            flags(provider(true, listOf(all), listOf(tx(1, "10", "Others", "XYZ"))))
        )
        assertEquals(
            mapOf("Everything" to false),
            flags(provider(true, listOf(all), listOf(tx(1, "10", "Others", "XYZ", TransactionType.TRANSFER))))
        )
    }

    @Test
    fun `base currency only - this budget's spending in another currency is incomplete`() {
        // The base-currency figures leave USD out, though it would convert in unified mode.
        val flags = flags(
            provider(
                unified = false,
                budgets = listOf(budget(1, "Food", "Food"), budget(2, "Fun", "Fun")),
                transactions = listOf(tx(1, "10", "Food", "USD"), tx(2, "20", "Fun", "JOD"))
            )
        )
        assertEquals(mapOf("Food" to true, "Fun" to false), flags)
    }

    @Test
    fun `base currency only - a parent-only budget is incomplete for its sub-category's other currency`() {
        // The base-currency total counts Groceries under Food, so leaving out its USD reads low.
        val flags = flags(
            provider(
                unified = false,
                budgets = listOf(budget(1, "Food", "Food"), budget(2, "Fun", "Fun")),
                transactions = listOf(tx(1, "10", "Groceries", "USD")),
                parentOf = mapOf("Groceries" to "Food")
            )
        )
        assertEquals(mapOf("Food" to true, "Fun" to false), flags)
    }

    @Test
    fun `unified - a rate that turns up after the total was worked out still marks it incomplete`() {
        // The first fetch fails and the next succeeds: the total left the row out, so the flag says so.
        var calls = 0
        val flags = flags(
            provider(
                unified = true,
                budgets = listOf(budget(1, "Food", "Food")),
                transactions = listOf(tx(1, "10", "Food", "USD")),
                rate = { amount, _ -> amount.takeIf { calls++ > 0 } }
            )
        )
        assertEquals(mapOf("Food" to true), flags)
    }

    @Test
    fun `unified - a rate that turns up later doesn't add the row back to the total`() {
        var calls = 0
        val food = runBlocking {
            provider(
                unified = true,
                budgets = listOf(budget(1, "Food", "Food")),
                transactions = listOf(tx(1, "10", "Food", "USD")),
                rate = { amount, _ -> amount.takeIf { calls++ > 0 } }
            ).summary(YearMonth.from(today), flagUncounted = true).first().groups.single()
        }
        // The flag and the total come from the same pass: left out of one, left out of both.
        assertEquals(0, food.totalActual.signum())
        assertTrue(food.hasUnconvertedSpend)
    }

    @Test
    fun `base currency only - a budget with no categories is incomplete for a card charge in another currency`() {
        // The base-currency total counts every non-income, non-transfer row, credit included.
        val all = budget(1, "Everything")
        assertEquals(
            mapOf("Everything" to true),
            flags(provider(false, listOf(all), listOf(tx(1, "10", "Others", "USD", TransactionType.CREDIT))))
        )
        assertEquals(
            mapOf("Everything" to false),
            flags(provider(false, listOf(all), listOf(tx(1, "10", "Others", "USD", TransactionType.INCOME))))
        )
    }

    @Test
    fun `unified - a rollover budget is incomplete for its sub-category's spending with no rate`() {
        // Rollover credits Groceries to Food, so its total leaves the row out and says so.
        val food = runBlocking {
            provider(
                unified = true,
                budgets = listOf(budget(1, "Food", "Food", rollover = true)),
                transactions = listOf(tx(1, "10", "Groceries", "XYZ"), tx(2, "20", "Groceries", "USD")),
                parentOf = mapOf("Groceries" to "Food")
            ).summary(YearMonth.from(today), flagUncounted = true).first().groups.single()
        }
        assertEquals(0, BigDecimal("20").compareTo(food.totalActual))
        assertTrue(food.hasUnconvertedSpend)
    }

    // 1 USD = 80 INR; XYZ has never had a rate.
    private fun fx(amount: BigDecimal, from: String, to: String): BigDecimal? = when {
        from == to -> amount
        from == "INR" && to == "USD" -> amount.divide(BigDecimal(80))
        from == "USD" && to == "INR" -> amount * BigDecimal(80)
        else -> null
    }

    /** The New Budget form, base INR and display USD, saving a 1000 limit on Food: the form's state and what it stored. */
    private fun newBudgetFromForm(unified: Boolean, transactions: List<TransactionWithSplits>): Pair<BudgetGroupEditUiState, BudgetEntity> {
        val currency = slot<String>()
        val limit = slot<BigDecimal>()
        val repo = mockk<BudgetGroupRepository> {
            every { scopes() } returns flowOf(BudgetScopes())
            coEvery {
                createGroup(any(), any(), any(), capture(currency), any(), any(), capture(limit), any(), any(), any(), any(), any(), any())
            } returns 1L
        }
        val prefs = mockk<UserPreferencesRepository> {
            every { baseCurrency } returns flowOf("INR")
            every { unifiedCurrencyMode } returns flowOf(unified)
            every { displayCurrency } returns flowOf("USD")
            coEvery { getBudgetCycleStartDay() } returns 1
        }
        val txs = mockk<TransactionRepository> {
            every { getTransactionsWithSplitsFiltered(any(), any()) } returns flowOf(transactions)
            every { getTransactionsWithSplitsFiltered(any(), any(), any()) } returns flowOf(transactions)
        }
        val conversion = mockk<CurrencyConversionService> {
            coEvery { convertAmountOrNull(any(), any(), any(), any()) } answers { fx(firstArg(), secondArg(), thirdArg()) }
        }
        val categories = mockk<CategoryRepository> { every { getExpenseCategories() } returns flowOf(emptyList()) }
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic("com.pennywiseai.tracker.utils.AppLanguageKt")
        mockkObject(BudgetWidgetUpdateWorker.Companion)
        try {
            every { any<Context>().inAppLanguage() } returns mockk(relaxed = true)
            every { BudgetWidgetUpdateWorker.enqueueOneShot(any()) } just Runs
            val form = BudgetGroupEditViewModel(mockk(relaxed = true), SavedStateHandle(), repo, categories, prefs, txs, conversion)
            form.updateName("Food")
            form.updateOverallAmount("1000")
            form.save()
            val stored = BudgetEntity(
                id = 1, name = "Food", limitAmount = limit.captured, periodType = BudgetPeriodType.MONTHLY,
                startDate = window.start, endDate = window.end, currency = currency.captured, groupType = BudgetGroupType.LIMIT
            )
            return form.uiState.value to stored
        } finally {
            unmockkObject(BudgetWidgetUpdateWorker.Companion)
            unmockkStatic("com.pennywiseai.tracker.utils.AppLanguageKt")
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `unified - a new budget's limit reads as the figure its form showed (#1417)`() {
        val (form, stored) = newBudgetFromForm(
            unified = true,
            transactions = listOf(tx(1, "100", "Food", "INR"), tx(2, "10", "Food", "USD"), tx(3, "5", "Food", "XYZ"))
        )
        val food = runBlocking {
            provider(
                unified = true, budgets = listOf(BudgetWithCategories(stored, emptyList())), transactions = emptyList(),
                rate = { amount, from -> fx(amount, from, "USD") }, base = "INR", display = "USD"
            ).summary(YearMonth.from(today)).first().groups.single()
        }
        // The card shows the form's 1000, in the form's currency, converted: not 1000 of another currency.
        assertEquals(
            fx(BigDecimal("1000"), form.currency, "USD")?.stripTrailingZeros()?.toPlainString(),
            food.totalBudget.stripTrailingZeros().toPlainString()
        )
        // ₹1,000 is $12.50.
        assertEquals(0, BigDecimal("12.5").compareTo(food.totalBudget))
        assertEquals("INR", form.currency)
        assertEquals("INR", stored.currency)
        // Spent, in the form's currency: ₹100 + $10 as ₹800; XYZ has no rate and is left out.
        assertEquals(0, BigDecimal("900").compareTo(form.categorySpending["Food"]))
    }

    @Test
    fun `base currency only - a new budget's form and limit stay in the base currency`() {
        val (form, stored) = newBudgetFromForm(unified = false, transactions = listOf(tx(1, "100", "Food", "INR")))
        assertEquals("INR", form.currency)
        assertEquals("INR", stored.currency)
        assertEquals(0, BigDecimal("1000").compareTo(stored.limitAmount))
        assertEquals(0, BigDecimal("100").compareTo(form.categorySpending["Food"]))
    }

    @Test
    fun `base currency only - a rollover budget is incomplete for its sub-category's other currency`() {
        val flags = flags(
            provider(
                unified = false,
                budgets = listOf(budget(1, "Food", "Food", rollover = true), budget(2, "Fun", "Fun", rollover = true)),
                transactions = listOf(tx(1, "10", "Groceries", "USD"), tx(2, "20", "Fun", "JOD")),
                parentOf = mapOf("Groceries" to "Food")
            )
        )
        assertEquals(mapOf("Food" to true, "Fun" to false), flags)
    }
}
