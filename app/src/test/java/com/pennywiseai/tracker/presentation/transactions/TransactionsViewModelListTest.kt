package com.pennywiseai.tracker.presentation.transactions

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.MerchantAliasEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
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
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.widget.WidgetRefresher
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

/**
 * That the list's filter, sort, grouping and totals steps are wired to the ViewModel's live state.
 * The steps themselves are covered without a ViewModel; this catches a step fed the wrong value
 * or one read too early, which a test of the pure functions can't.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionsViewModelListTest {
    // Three days ago is This Week and thirty is Earlier on either side of a midnight mid-test.
    private val thisWeek = LocalDate.now().minusDays(3)
    private val earlier = LocalDate.now().minusDays(30)

    private fun row(
        id: Long,
        amount: String = "10",
        merchant: String = "Synthetic Shop",
        category: String = "Food",
        currency: String = "USD",
        type: TransactionType = TransactionType.EXPENSE,
        date: LocalDate = thisWeek,
        last4: String = "1234",
        profileId: Long? = null,
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal(amount),
        merchantName = merchant,
        category = category,
        currency = currency,
        transactionType = type,
        dateTime = date.atTime(12, 0),
        transactionHash = "list-$id",
        bankName = "Test Bank",
        accountNumber = last4,
        profileId = profileId,
    )

    private lateinit var viewModel: TransactionsViewModel
    private lateinit var repo: TransactionRepository

    // Main and the ViewModel's background work share this one thread and virtual clock, so
    // the test decides when work runs and the debounce and every wait use virtual time.
    private val dispatcher = UnconfinedTestDispatcher()

    // Rows wait until the test has set every filter.
    private val filtersSet = MutableStateFlow(false)
    private fun <T> afterFiltersSet(value: () -> T) = filtersSet.filter { it }.map { value() }

    private val tagsById = MutableStateFlow<Map<Long, List<String>>>(emptyMap())
    private val ledgerRows = MutableStateFlow<List<TransactionEntity>>(emptyList())
    private val ledgerSplits = MutableStateFlow<List<TransactionSplitEntity>>(emptyList())

    // Room starts observing on collection, not on the DAO call, so count collections.
    private var ledgerCollections = 0
    private var splitCollections = 0

    private fun start(
        rows: List<TransactionEntity>,
        tagNames: List<String> = emptyList(),
        aliases: List<MerchantAliasEntity> = emptyList(),
        splits: List<TransactionSplitEntity> = emptyList(),
        categories: List<CategoryEntity> = listOf(CategoryEntity(name = "Food", color = "#000000")),
        ignoredKeys: Set<String> = emptySet(),
        profileId: Long? = null,
        unified: Boolean = false,
        conversions: CurrencyConversionService = mockk(relaxed = true),
        period: TimePeriod = TimePeriod.ALL,
        background: CoroutineDispatcher = dispatcher,
    ) {
        ledgerRows.value = rows
        ledgerSplits.value = splits
        val transactions = mockk<TransactionRepository> {
            every { getAllTransactions() } returns filtersSet.combine(ledgerRows) { ready, latest -> latest.takeIf { ready } }
                .filterNotNull()
                .onStart { ledgerCollections++ }
            // Only for the VM's first run, on its default period, which selectPeriod below replaces.
            every { getTransactionsBetweenDates(any<LocalDateTime>(), any<LocalDateTime>()) } returns afterFiltersSet { rows }
            every { observeSplitsForActiveTransactions() } returns ledgerSplits.onStart { splitCollections++ }
            every { getAllCurrencies() } returns flowOf(rows.map { it.currency }.distinct())
            every { observeRecentCategoryUsage() } returns flowOf(emptyList())
            every { getCurrenciesForPeriod(any(), any()) } returns flowOf(rows.map { it.currency }.distinct())
        }
        repo = transactions
        val categoryRepo = mockk<CategoryRepository> { every { getAllCategories() } returns flowOf(categories) }
        val tags = mockk<TagRepository> {
            every { observeTransactionTagNames() } returns tagsById
            every { observeAllTagNames() } returns flowOf(tagNames)
        }
        val aliasRepo = mockk<MerchantAliasRepository> { every { getAllAliases() } returns flowOf(aliases) }
        val prefs = mockk<UserPreferencesRepository> {
            every { baseCurrency } returns flowOf("USD")
            every { displayCurrency } returns flowOf("USD")
            every { unifiedCurrencyMode } returns flowOf(unified)
            every { selectedProfileId } returns flowOf(profileId)
            every { budgetCycleStartDay } returns flowOf(1)
            coEvery { getBudgetCycleStartDay() } returns 1
        }
        val accounts = mockk<AccountBalanceRepository> {
            every { getAllLatestBalances() } returns flowOf(emptyList())
            every { profileAccountKeys() } returns flowOf(emptyMap())
        }
        val cards = mockk<CardRepository> { every { getAllCards() } returns flowOf(emptyList()) }
        val ignored = mockk<IgnoredAccountsStore> { every { keysFlow } returns flowOf(ignoredKeys) }
        val profiles = mockk<ProfileRepository> { every { observeAllProfiles() } returns flowOf(emptyList()) }
        val groups = mockk<TransactionGroupRepository> { every { getAllGroups() } returns flowOf(emptyList()) }
        viewModel = TransactionsViewModel(
            transactions, categoryRepo, tags, aliasRepo, prefs, conversions, accounts, cards, ignored,
            profiles, groups, mockk(relaxed = true), mockk(relaxed = true), SavedStateHandle(), mockk<Context>(relaxed = true), background,
        )
        viewModel.selectPeriod(period)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    // Idle means every trigger has been handled, so the list shown is the final one.
    private fun TestScope.assertListed(expected: List<Long>) {
        filtersSet.value = true
        advanceUntilIdle()
        assertTrue(!viewModel.uiState.value.isLoading)
        assertEquals(expected, viewModel.uiState.value.transactions.map { it.id })
    }

    private fun assertSameAmount(expected: String, actual: BigDecimal) =
        assertEquals("$actual", 0, BigDecimal(expected).compareTo(actual))

    @Test
    fun `every filter narrows the same list`() = runTest(dispatcher) {
        val raw = "SYNTHETIC RAW 01"
        start(
            rows = listOf(
                row(1, merchant = raw),
                row(2, merchant = "Other Shop"), // no alias, so the search misses it
                row(3, merchant = raw), // not tagged
                row(5, merchant = raw, profileId = 2), // another profile
                row(6, merchant = raw, type = TransactionType.INCOME), // type filter
                row(7, merchant = raw, last4 = "5678"), // account filter
                row(8, merchant = raw, currency = "INR"), // another currency
                row(9, merchant = raw, category = "Travel"), // category filter
            ),
            tagNames = listOf("Work Trip"),
            aliases = listOf(MerchantAliasEntity(merchantName = raw, alias = "Morning Cafe")),
            profileId = ProfileEntity.PERSONAL_ID,
        )
        tagsById.value = (1L..9L).filter { it != 3L }.associateWith { listOf("Work Trip") }

        viewModel.updateSearchQuery("morning")
        viewModel.setTagFilter("work trip")
        viewModel.setTransactionTypeFilter(TransactionTypeFilter.EXPENSE)
        viewModel.setAccountFilter("Test Bank_1234")
        viewModel.setCategoryFilter("Food")

        assertListed(listOf(1L))
    }

    @Test
    fun `accounts are left out one by one, and a single-account pick replaces them`() = runTest(dispatcher) {
        start(rows = listOf(row(1), row(2, last4 = "5678"), row(3, last4 = "9999")))
        viewModel.setSortOption(SortOption.DATE_OLDEST)
        viewModel.toggleLeftOutAccount("Test Bank_1234")
        assertListed(listOf(2L, 3L))
        viewModel.toggleLeftOutAccount("Test Bank_9999")
        assertListed(listOf(2L))
        viewModel.setAccountFilter("Test Bank_1234")
        assertListed(listOf(1L))
        viewModel.toggleLeftOutAccount("Test Bank_1234")
        assertListed(listOf(2L, 3L))
        viewModel.toggleLeftOutAccount("Test Bank_1234")
        assertListed(listOf(1L, 2L, 3L))
    }

    @Test
    fun `an Insights figure's account lists no transfers from a left-out one`() = runTest(dispatcher) {
        val transferIn = row(2, type = TransactionType.TRANSFER, last4 = "9999")
            .copy(fromBankName = "Test Bank", fromAccount = "9999", toBankName = "Test Bank", toAccount = "1234")
        start(rows = listOf(row(1), transferIn))
        viewModel.setSortOption(SortOption.DATE_OLDEST)
        viewModel.setAccountFilter("Test Bank_1234")
        assertListed(listOf(1L, 2L))

        viewModel.applyNavigationFilters(
            category = null, merchant = null, period = "ALL", currency = null,
            account = "Test Bank_1234", leftOutAccounts = setOf("Test Bank_9999")
        )
        assertListed(listOf(1L))
        viewModel.setAccountFilter(viewModel.accountFilter.value) // the left-out chip's ×
        assertListed(listOf(1L, 2L))
    }

    @Test
    fun `unpicking an Insights figure's account keeps the others left out`() = runTest(dispatcher) {
        start(rows = listOf(row(1), row(2, last4 = "5678"), row(3, last4 = "9999")))
        viewModel.applyNavigationFilters(
            category = null, merchant = null, period = "ALL", currency = null,
            account = "Test Bank_1234", leftOutAccounts = setOf("Test Bank_9999")
        )
        viewModel.setSortOption(SortOption.DATE_OLDEST)
        assertListed(listOf(1L))
        viewModel.removePickedAccount()
        assertListed(listOf(1L, 2L))
    }

    // Apart from the list above: a row the account filter keeps can't also be on an ignored account.
    @Test
    fun `an ignored account's rows stay out`() = runTest(dispatcher) {
        start(rows = listOf(row(1), row(2, last4 = "0000")), ignoredKeys = setOf("Test Bank_0000"))
        viewModel.setSortOption(SortOption.DATE_OLDEST)

        assertListed(listOf(1L))
    }

    @Test
    fun `a search from the default month looks through all time and clearing it brings the month back`() = runTest(dispatcher) {
        start(rows = listOf(row(1)))
        viewModel.selectPeriod(TimePeriod.THIS_MONTH)
        viewModel.search("s")
        assertEquals(TimePeriod.ALL, viewModel.selectedPeriod.value)
        viewModel.search("synthetic")
        viewModel.search("")
        assertEquals(TimePeriod.THIS_MONTH, viewModel.selectedPeriod.value)

        // This month picked during the search stays, as does a period picked before it.
        viewModel.search("s")
        viewModel.pickPeriod(TimePeriod.THIS_MONTH)
        viewModel.search("sy")
        assertEquals(TimePeriod.THIS_MONTH, viewModel.selectedPeriod.value)
        viewModel.search("")
        viewModel.search("s")
        assertEquals(TimePeriod.THIS_MONTH, viewModel.selectedPeriod.value)
        viewModel.search("")
        viewModel.pickPeriod(TimePeriod.LAST_MONTH)
        viewModel.search("s")
        viewModel.search("")
        assertEquals(TimePeriod.LAST_MONTH, viewModel.selectedPeriod.value)
    }

    @Test
    fun `tags arriving later re-filter the list`() = runTest(dispatcher) {
        start(rows = listOf(row(1), row(2)))
        viewModel.updateSearchQuery("trip")
        viewModel.setSortOption(SortOption.DATE_OLDEST) // re-triggers with the query
        assertListed(emptyList<Long>())

        tagsById.value = mapOf(2L to listOf("Work Trip"))

        val listed = withTimeout(10_000) { viewModel.uiState.first { it.transactions.isNotEmpty() } }
        assertEquals(listOf(2L), listed.transactions.map { it.id })
    }

    @Test
    fun `filter changes share one live ledger query with category options`() = runTest(dispatcher) {
        val earlierRow = row(1, merchant = "Sample Cafe", date = earlier)
        val newerRow = row(2)
        start(rows = listOf(earlierRow, newerRow))
        assertListed(listOf(2L, 1L))

        viewModel.setSortOption(SortOption.DATE_OLDEST)
        assertListed(listOf(1L, 2L))
        viewModel.updateSearchQuery("Cafe")
        assertListed(listOf(1L))

        val added = row(3, merchant = "Example Cafe", category = "Others")
        ledgerRows.value = listOf(added, earlierRow, newerRow)
        ledgerSplits.value = listOf(TransactionSplitEntity(transactionId = 3, category = "Groceries", amount = BigDecimal.TEN))
        assertListed(listOf(1L, 3L))
        assertTrue("Groceries" in viewModel.availableCategories.value)

        viewModel.setCategoryFilter("Groceries")
        assertListed(listOf(3L))
        assertEquals(1, ledgerCollections)
        assertEquals(1, splitCollections)
    }

    @Test
    fun `a category found only in a split filters the list and stays available`() = runTest(dispatcher) {
        val living = CategoryEntity(id = 10, name = "Living", color = "#000000")
        val rent = CategoryEntity(id = 11, name = "Rent", color = "#000000", parentId = 10)
        start(
            rows = listOf(row(1), row(2), row(3, category = "Rent")),
            splits = listOf(TransactionSplitEntity(transactionId = 1, category = "Groceries", amount = BigDecimal.TEN)),
            categories = listOf(CategoryEntity(name = "Food", color = "#000000"), living, rent),
        )
        viewModel.setCategoryFilter("Groceries")

        assertListed(listOf(1L))
        val available = withTimeout(10_000) { viewModel.availableCategories.first { it.isNotEmpty() } }
        assertEquals(listOf("Food", "Groceries", "Living", "Rent"), available)
        assertEquals("Groceries", viewModel.categoryFilter.value)
    }

    // A navigation sets the period and the currency or category in one go. Main runs ahead of
    // the background here, as on a device, so those filters reach the list before the new
    // period's rows: matched against the old period's rows they'd be lost.
    private val thisMonth = LocalDate.now()
    private val lastMonth = thisMonth.withDayOfMonth(1).minusDays(1)

    @Test
    fun `a navigated currency found only in the navigated period is kept`() = runTest(dispatcher) {
        start(
            // Last month has both currencies, so a wrong fallback to INR would stick.
            rows = listOf(
                row(1, currency = "INR", date = thisMonth),
                row(2, currency = "EUR", date = lastMonth),
                row(3, currency = "INR", date = lastMonth),
            ),
            period = TimePeriod.THIS_MONTH,
            background = StandardTestDispatcher(testScheduler),
        )
        assertListed(listOf(1L))
        assertEquals("INR", viewModel.selectedCurrency.value)

        viewModel.applyNavigationFilters(category = null, merchant = null, period = "LAST_MONTH", currency = "EUR")
        assertListed(listOf(2L))
        assertEquals("EUR", viewModel.selectedCurrency.value)

        // A currency the period doesn't have still falls back once that period's rows load.
        viewModel.selectPeriod(TimePeriod.THIS_MONTH)
        assertListed(listOf(1L))
        assertEquals("INR", viewModel.selectedCurrency.value)
    }

    @Test
    fun `a navigated category found only in the navigated period is kept`() = runTest(dispatcher) {
        start(
            rows = listOf(row(1, date = thisMonth), row(2, category = "Travel", date = lastMonth), row(3, date = lastMonth)),
            categories = listOf(CategoryEntity(name = "Food", color = "#000000"), CategoryEntity(name = "Travel", color = "#000000")),
            period = TimePeriod.THIS_MONTH,
            background = StandardTestDispatcher(testScheduler),
        )
        // A budget line's list: navigating away drops its leftOut, which refreshes the chips.
        viewModel.setCategoryFilter("Food")
        viewModel.leaveOutOf("Food", listOf("Groceries"))
        assertListed(listOf(1L))

        viewModel.applyNavigationFilters(category = "Travel", merchant = null, period = "LAST_MONTH", currency = null)
        assertListed(listOf(2L))
        assertEquals("Travel", viewModel.categoryFilter.value)
    }

    @Test
    fun `sort and totals follow the listed rows`() = runTest(dispatcher) {
        start(
            rows = listOf(
                row(1, amount = "10"),
                row(2, amount = "30", date = earlier),
                row(3, amount = "20"),
                row(4, amount = "999", currency = "INR"),
            ),
        )
        viewModel.setSortOption(SortOption.AMOUNT_HIGHEST)

        assertListed(listOf(2L, 3L, 1L))
        val totals = withTimeout(10_000) { viewModel.filteredTotals.first { it.transactionCount > 0 } }
        assertSameAmount("60", totals.expenses)
        assertEquals(3, totals.transactionCount)
    }

    @Test
    fun `unified totals convert each currency into the display currency`() = runTest(dispatcher) {
        val conversions = mockk<CurrencyConversionService> {
            // The one pair this list needs: a swapped from/to would convert nothing and fail below.
            coEvery { convertAmountOrNull(any(), any(), any(), any()) } answers {
                val fromRupees = secondArg<String>() == "INR" && thirdArg<String>() == "USD"
                if (fromRupees) firstArg<BigDecimal>().divide(BigDecimal(83)) else null
            }
        }
        start(
            rows = listOf(row(1, amount = "5"), row(2, amount = "8300", currency = "INR")),
            unified = true,
            conversions = conversions,
        )
        viewModel.setSortOption(SortOption.AMOUNT_LOWEST)

        assertListed(listOf(1L, 2L))
        val totals = withTimeout(10_000) { viewModel.filteredTotals.first { it.transactionCount > 0 } }
        assertSameAmount("105", totals.expenses)
        assertEquals(2, totals.transactionCount)
        val converted = withTimeout(10_000) { viewModel.convertedAmounts.first { it.isNotEmpty() } }
        assertSameAmount("100", converted.getValue(2L))
        assertTrue(1L !in converted)
    }

    @Test
    fun `undoing a transfer pair brings a pending reimbursement back`() = runTest(dispatcher) {
        // The list's copy is stale: the mark was written just before the pairing.
        val expense = row(1)
        val income = row(2, type = TransactionType.INCOME)
        start(rows = listOf(expense, income))
        var stored = mapOf(1L to expense.copy(reimbursementStatus = ReimbursementStatus.PENDING), 2L to income)
        coEvery { repo.getTransactionById(any()) } answers { stored[firstArg()] }
        // Becoming a transfer clears the mark; the rows also leave an Expense-filtered list.
        coEvery { repo.markAsTransferPair(any(), any()) } answers {
            stored = stored.mapValues { (_, t) -> t.copy(transactionType = TransactionType.TRANSFER, reimbursementStatus = null) }
            true
        }
        coEvery { repo.restoreTransaction(any(), any(), any()) } answers { }
        mockkObject(WidgetRefresher)
        every { WidgetRefresher.refreshTransactionWidgets(any()) } returns Unit
        assertListed(listOf(1, 2))

        viewModel.markPairAsTransfer(1, 2)
        advanceUntilIdle()
        viewModel.bulkSnack.value!!.undo!!.invoke()
        advanceUntilIdle()

        coVerify { repo.restoreTransaction(match { it.id == 1L && it.transactionType == TransactionType.EXPENSE }, ReimbursementStatus.PENDING, null) }
        coVerify { repo.restoreTransaction(match { it.id == 2L && it.transactionType == TransactionType.INCOME }, null, null) }
        unmockkObject(WidgetRefresher)
    }
}
