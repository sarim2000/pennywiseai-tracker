package com.pennywiseai.tracker.presentation.transactions

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.presentation.common.TimePeriod
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** A review's category that fell to zero: Travel spent in September, only Shopping in October. */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionsViewModelPinTest {
    private val october = LocalDate.of(2026, 10, 1) to LocalDate.of(2026, 10, 31)
    private val september = row(1, "Travel", LocalDate.of(2026, 9, 2))
    private val shopping = row(2, "Shopping", LocalDate.of(2026, 10, 3))
    // A day with only another currency's spending.
    private val euroDay = LocalDate.of(2026, 11, 5)
    private val euroShopping = row(3, "Shopping", euroDay, currency = "EUR")

    private fun row(id: Long, category: String, date: LocalDate, currency: String = "USD") = TransactionEntity(
        id = id,
        amount = BigDecimal.TEN,
        merchantName = "Test Shop",
        category = category,
        currency = currency,
        transactionType = TransactionType.EXPENSE,
        dateTime = date.atTime(12, 0),
        transactionHash = "pin-$id",
    )

    private lateinit var viewModel: TransactionsViewModel
    private lateinit var open: (SavedStateHandle) -> TransactionsViewModel
    private var saved = SavedStateHandle()

    // Main and the ViewModel's background work share this one thread and virtual clock.
    private val dispatcher = UnconfinedTestDispatcher()

    // The screen sets its filters and its pin in one go on the main thread. Here Main is unconfined, so
    // the auto-clear could run between the two: rows wait until the test has done both.
    private val filtersSet = MutableStateFlow(false)
    private fun <T> afterFiltersSet(value: () -> T) = filtersSet.filter { it }.map { value() }

    // The profile Home has selected.
    private val homeProfile = MutableStateFlow<Long?>(null)

    private val unified = MutableStateFlow(true)
    private val display = MutableStateFlow("USD")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val rows = listOf(september, shopping, euroShopping)
        val transactions = mockk<TransactionRepository> {
            every { getAllTransactions() } returns afterFiltersSet { rows }
            every { getTransactionsBetweenDates(any<LocalDateTime>(), any<LocalDateTime>()) } answers {
                val range = firstArg<LocalDateTime>()..secondArg<LocalDateTime>()
                afterFiltersSet { rows.filter { it.dateTime in range } }
            }
            every { observeSplitsForActiveTransactions() } returns flowOf(emptyList())
            every { getAllCurrencies() } returns flowOf(listOf("USD"))
            every { observeRecentCategoryUsage() } returns flowOf(emptyList())
            every { getCurrenciesForPeriod(any(), any()) } returns flowOf(listOf("USD"))
        }
        val categories = mockk<CategoryRepository> {
            every { getAllCategories() } returns flowOf(
                listOf(CategoryEntity(name = "Travel", color = "#000000"), CategoryEntity(name = "Shopping", color = "#000000"))
            )
        }
        val tags = mockk<TagRepository> {
            every { observeTransactionTagNames() } returns flowOf(emptyMap())
            every { observeAllTagNames() } returns flowOf(emptyList())
        }
        val aliases = mockk<MerchantAliasRepository> { every { getAllAliases() } returns flowOf(emptyList()) }
        val prefs = mockk<UserPreferencesRepository> {
            every { baseCurrency } returns flowOf("USD")
            every { displayCurrency } returns display
            every { unifiedCurrencyMode } returns unified
            every { selectedProfileId } returns homeProfile
            every { budgetCycleStartDay } returns flowOf(1)
            coEvery { getBudgetCycleStartDay() } returns 1
        }
        val accounts = mockk<AccountBalanceRepository> {
            every { getAllLatestBalances() } returns flowOf(emptyList())
            every { profileAccountKeys() } returns flowOf(emptyMap())
        }
        val cards = mockk<CardRepository> { every { getAllCards() } returns flowOf(emptyList()) }
        val ignored = mockk<IgnoredAccountsStore> { every { keysFlow } returns flowOf(emptySet()) }
        val profiles = mockk<ProfileRepository> { every { observeAllProfiles() } returns flowOf(emptyList()) }
        val groups = mockk<TransactionGroupRepository> { every { getAllGroups() } returns flowOf(emptyList()) }
        open = { handle -> TransactionsViewModel(
            transactions, categories, tags, aliases, prefs, mockk(relaxed = true), accounts, cards, ignored,
            profiles, groups, mockk(relaxed = true), mockk(relaxed = true), handle, mockk<Context>(relaxed = true), dispatcher,
        ) }
        viewModel = open(saved)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    /** Android closes the app in the background; the reopened screen applies what it was opened on again. */
    private fun restart(openScreen: () -> Unit) {
        viewModel.viewModelScope.cancel()
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        viewModel = open(saved)
        openScreen()
    }

    private fun openPlainList() = viewModel.applyInitialFilters(null, null, null, null)

    @Test
    fun `a picked date range is still the one shown after a restart`() = runTest(dispatcher) {
        openPlainList()
        viewModel.setCustomDateRange(october.first, october.second)
        restart(::openPlainList)

        assertEquals(TimePeriod.CUSTOM, viewModel.selectedPeriod.value)
        assertEquals(october, viewModel.customDateRange.value)

        // Only the restart brings it back: a reset goes to this month, and stays there.
        viewModel.resetFilters()
        openPlainList()
        assertEquals(TimePeriod.THIS_MONTH, viewModel.selectedPeriod.value)
    }

    @Test
    fun `a range picked over the one a list opened on survives a restart`() = runTest(dispatcher) {
        openTravelInOctober()
        viewModel.setCustomDateRange(euroDay, euroDay)
        restart(::openTravelInOctober)

        assertEquals(TimePeriod.CUSTOM, viewModel.selectedPeriod.value)
        assertEquals(euroDay to euroDay, viewModel.customDateRange.value)
        assertEquals("Travel", viewModel.categoryFilter.value)
    }

    @Test
    fun `a period only a search widened goes back with the search`() = runTest(dispatcher) {
        openPlainList()
        viewModel.search("coffee")
        assertEquals(TimePeriod.ALL, viewModel.selectedPeriod.value)
        restart(::openPlainList)

        assertEquals(TimePeriod.THIS_MONTH, viewModel.selectedPeriod.value)
    }

    @Test
    fun `a search after a restart keeps to the This Month the user picked`() = runTest(dispatcher) {
        openPlainList()
        viewModel.pickPeriod(TimePeriod.THIS_MONTH)
        restart(::openPlainList)
        viewModel.search("coffee")

        assertEquals(TimePeriod.THIS_MONTH, viewModel.selectedPeriod.value)
    }

    private fun openTravelInOctober() = viewModel.applyInitialFilters(
        "Travel", null, "CUSTOM", "USD", october.first.toEpochDay(), october.second.toEpochDay(),
    )

    @Test
    fun `a pinned list keeps a category with no rows and shows nothing`() = runTest(dispatcher) {
        openTravelInOctober()
        viewModel.pinCurrency("USD")
        filtersSet.value = true

        withTimeout(10_000) { viewModel.availableCategories.first { "Shopping" in it } }
        // Idle: an auto-clear, and the list after it, would have landed by now.
        advanceUntilIdle()
        assertEquals("Travel", viewModel.categoryFilter.value)
        assertTrue(!viewModel.uiState.value.isLoading && viewModel.uiState.value.transactions.isEmpty())
        assertEquals("USD", viewModel.selectedCurrency.value)
    }

    @Test
    fun `a category name opens as written, a percent or plus sign in it too`() = runTest(dispatcher) {
        listOf("Savings 10%", "Food + Drinks").forEach { name ->
            viewModel.applyNavigationFilters(name, null, "CUSTOM", "USD", october.first.toEpochDay(), october.second.toEpochDay())
            assertEquals(name, viewModel.categoryFilter.value)
        }
    }

    @Test
    fun `a list pinned to a figure's profile keeps it while Home switches`() = runTest(dispatcher) {
        homeProfile.value = ProfileEntity.BUSINESS_ID
        assertEquals(ProfileEntity.BUSINESS_ID, viewModel.selectedProfileId.value)
        // The figure counted every profile: the list does too, Business still selected on Home.
        viewModel.pinProfile(null)
        assertEquals(null, viewModel.selectedProfileId.value)
        homeProfile.value = ProfileEntity.PERSONAL_ID
        assertEquals(null, viewModel.selectedProfileId.value)
        // The screen pins again on every return: only the first counts.
        viewModel.pinProfile(ProfileEntity.BUSINESS_ID)
        assertEquals(null, viewModel.selectedProfileId.value)
    }

    @Test
    fun `a related list keeps to its row's profile only while one profile is selected`() = runTest(dispatcher) {
        // Personal selected, a Business row's "More from": the Business row must be listed.
        homeProfile.value = ProfileEntity.PERSONAL_ID
        viewModel.keepRowProfile(ProfileEntity.BUSINESS_ID)
        assertEquals(ProfileEntity.BUSINESS_ID, viewModel.selectedProfileId.value)
        homeProfile.value = null
        assertEquals(ProfileEntity.BUSINESS_ID, viewModel.selectedProfileId.value)
    }

    @Test
    fun `a related list stays on every profile when Home shows them all`() = runTest(dispatcher) {
        viewModel.keepRowProfile(ProfileEntity.BUSINESS_ID)
        assertEquals(null, viewModel.selectedProfileId.value)
        homeProfile.value = ProfileEntity.PERSONAL_ID
        assertEquals(null, viewModel.selectedProfileId.value)
    }

    @Test
    fun `a limited budget's list shows only what it counts until that filter is removed`() = runTest(dispatcher) {
        viewModel.applyInitialFilters(null, null, "CUSTOM", "USD", october.first.toEpochDay(), october.second.toEpochDay())
        // These rows name no account, so a profile budget on Personal counts them and one on accounts doesn't.
        viewModel.limitToBudget(BudgetScope(accountKeys = setOf("Test Bank_0001")))
        filtersSet.value = true
        advanceUntilIdle()
        assertTrue(!viewModel.uiState.value.isLoading && viewModel.uiState.value.transactions.isEmpty())

        viewModel.clearBudgetScope()
        // The screen limits it again on every return: only the first counts.
        viewModel.limitToBudget(BudgetScope(accountKeys = setOf("Test Bank_0001")))
        val shown = withTimeout(10_000) { viewModel.uiState.first { it.transactions.isNotEmpty() } }
        assertTrue(shopping.id in shown.transactions.map { it.id })
    }

    @Test
    fun `any other list still drops a category the period no longer has`() = runTest(dispatcher) {
        openTravelInOctober()
        filtersSet.value = true

        withTimeout(10_000) { viewModel.categoryFilter.first { it == null } }
        val shown = withTimeout(10_000) { viewModel.uiState.first { it.transactions.isNotEmpty() } }
        assertEquals(listOf(shopping.id), shown.transactions.map { it.id })
    }

    private fun openTravelOn(day: LocalDate) = viewModel.applyInitialFilters(
        "Travel", null, "CUSTOM", "USD", day.toEpochDay(), day.toEpochDay(),
    )

    @Test
    fun `an Analytics day with nothing in its category lists nothing, still unified`() = runTest(dispatcher) {
        // Analytics under a Travel filter, in unified mode: a day with only Shopping on it.
        openTravelOn(shopping.dateTime.toLocalDate())
        viewModel.pinCategory("Travel")
        filtersSet.value = true

        withTimeout(10_000) { viewModel.availableCategories.first { "Shopping" in it } }
        advanceUntilIdle()
        assertEquals("Travel", viewModel.categoryFilter.value)
        assertTrue(viewModel.isUnifiedMode.value)
        assertTrue(!viewModel.uiState.value.isLoading && viewModel.uiState.value.transactions.isEmpty())
    }

    @Test
    fun `a list keeps the source figure's unified mode and currency after preferences change`() = runTest(dispatcher) {
        viewModel.pinCurrency("JOD", unified = true)
        unified.value = false
        display.value = "EUR"
        filtersSet.value = true
        advanceUntilIdle()

        assertTrue(viewModel.isUnifiedMode.value)
        assertEquals("JOD", viewModel.selectedCurrency.value)
    }

    @Test
    fun `an Analytics day in native mode keeps its currency and category with no rows in either`() = runTest(dispatcher) {
        unified.value = false
        // USD and Travel in Analytics; the day only has EUR Shopping.
        openTravelOn(euroDay)
        viewModel.pinCurrency("USD")
        viewModel.pinCategory("Travel")
        filtersSet.value = true

        withTimeout(10_000) { viewModel.availableCategories.first { "Shopping" in it } }
        advanceUntilIdle()
        assertEquals("Travel", viewModel.categoryFilter.value)
        assertEquals("USD", viewModel.selectedCurrency.value)
        assertTrue(!viewModel.isUnifiedMode.value)
        assertTrue(!viewModel.uiState.value.isLoading && viewModel.uiState.value.transactions.isEmpty())
    }
}
