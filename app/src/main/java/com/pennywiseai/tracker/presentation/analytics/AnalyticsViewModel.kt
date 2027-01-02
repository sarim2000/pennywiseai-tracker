package com.pennywiseai.tracker.presentation.analytics

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.entity.expandWithChildren
import com.pennywiseai.tracker.data.database.entity.parentNameOf
import com.pennywiseai.tracker.data.ledger.forTotals
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.model.buildProfileAccountKeys
import com.pennywiseai.tracker.domain.model.filterTransactionsByProfile
import com.pennywiseai.tracker.domain.spending.PayeeHistory
import com.pennywiseai.tracker.domain.spending.Payment
import com.pennywiseai.tracker.domain.spending.SpendForecast
import com.pennywiseai.tracker.domain.spending.analyticsRowsFor
import com.pennywiseai.tracker.domain.spending.defaultTypeFilter
import com.pennywiseai.tracker.domain.spending.netOf
import com.pennywiseai.tracker.domain.spending.oneOffTotal
import com.pennywiseai.tracker.domain.spending.refundNetting
import com.pennywiseai.tracker.presentation.common.AccountOption
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.accountOptions
import com.pennywiseai.tracker.presentation.common.getCycleAwareDateRange
import com.pennywiseai.tracker.presentation.common.getDateRangeForPeriod
import com.pennywiseai.tracker.presentation.common.withoutAccounts
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.ui.components.PointSpan
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject

enum class ChartType {
    LINE,
    HEATMAP;

    companion object {
        internal fun fromSaved(value: String?): ChartType = entries.firstOrNull { it.name == value } ?: LINE
    }
}

/**
 * The Analytics type filter: follows the setting-based default (the screen
 * outlives a trip to Settings) until the user picks a type; Clear hands it back
 * to the default, which it then follows again.
 */
internal class TypeFilterSelection {
    private var chosen = false
    private var default = TransactionTypeFilter.EXPENSE
    private val _value = MutableStateFlow(default)
    val value: StateFlow<TransactionTypeFilter> = _value.asStateFlow()

    fun onDefaultChanged(newDefault: TransactionTypeFilter) {
        default = newDefault
        if (!chosen) _value.value = newDefault
    }

    fun pick(filter: TransactionTypeFilter) {
        chosen = true
        _value.value = filter
    }

    fun reset() {
        chosen = false
        _value.value = default
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AnalyticsViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
    private val transactionRepository: TransactionRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: CardRepository,
    private val profileRepository: ProfileRepository,
    private val categoryRepository: CategoryRepository,
    private val tagRepository: TagRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    entitlementGate: com.pennywiseai.tracker.billing.EntitlementGate,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle
) : ViewModel() {

    // The tag and day-of-week groupings are Pro (#422); basic tagging (create /
    // apply / filter-by-tag) stays free.
    val isProEntitled: StateFlow<Boolean> = entitlementGate.isProEntitled

    // Colors and the sub-category → parent map for the unfiltered overview (#374).
    private class CategoryIndex(
        val colors: Map<String, String>,
        val parentOf: Map<String, String>,
        val all: List<com.pennywiseai.tracker.data.database.entity.CategoryEntity>
    )
    private val categoryIndex: Flow<CategoryIndex> =
        categoryRepository.getAllCategories()
            .map { cats -> CategoryIndex(cats.associate { it.name to it.color }, cats.parentNameOf(), cats) }

    // Profile filter — reuses the global Home profile selection so the two stay in sync.
    val selectedProfileId: StateFlow<Long?> = userPreferencesRepository.selectedProfileId
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val profiles: StateFlow<List<ProfileEntity>> = profileRepository.observeAllProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectProfile(id: Long?) {
        viewModelScope.launch { userPreferencesRepository.updateSelectedProfileId(id) }
    }

    private val _selectedPeriod = savedStateHandle.getMutableStateFlow("selectedPeriod", TimePeriod.THIS_MONTH)
    val selectedPeriod: StateFlow<TimePeriod> = _selectedPeriod.asStateFlow()

    /** Drives the period chip's date label (#686). */
    val budgetCycleStartDay: StateFlow<Int> = userPreferencesRepository.budgetCycleStartDay
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1)

    private val typeFilter = TypeFilterSelection()
    val transactionTypeFilter: StateFlow<TransactionTypeFilter> = typeFilter.value

    /** The type view Analytics opens on and resets to; follows the card-spend setting. */
    val defaultTypeFilter: StateFlow<TransactionTypeFilter> = userPreferencesRepository.countCreditCardAsExpense
        .map { defaultTypeFilter(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TransactionTypeFilter.EXPENSE)

    private val nativeCurrency = MutableStateFlow("")
    internal val currencyScope: StateFlow<AnalyticsCurrencyScope> = combine(
        nativeCurrency,
        userPreferencesRepository.unifiedCurrencyMode,
        userPreferencesRepository.displayCurrency
    ) { selected, unified, display ->
        AnalyticsCurrencyScope(if (unified) display else selected, unified)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AnalyticsCurrencyScope("", false))

    private val _categoryFilter = MutableStateFlow<String?>(null)
    val categoryFilter: StateFlow<String?> = _categoryFilter.asStateFlow()

    // Account filter — null means "All accounts". Key is "bankName_accountLast4".
    private val _accountFilter = MutableStateFlow<String?>(null)
    val accountFilter: StateFlow<String?> = _accountFilter.asStateFlow()

    /** Accounts whose rows aren't shown; empty while [accountFilter] picks one. */
    private val _leftOutAccounts = MutableStateFlow<Set<String>>(emptySet())
    val leftOutAccounts: StateFlow<Set<String>> = _leftOutAccounts.asStateFlow()

    // Tag filter — null means "All tags". Held by name, like the tag breakdown.
    private val _tagFilter = MutableStateFlow<String?>(null)

    /** Every tag, in the order the app lists them elsewhere; the filter is hidden when empty. */
    val tagOptions: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The selected tag, or null for "All tags" (also when the selected tag was deleted). */
    val tagFilter: StateFlow<String?> = combine(_tagFilter, tagOptions, ::effectiveTagFilter)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        // A deleted tag clears the stored selection for good, so re-creating the name later
        // doesn't switch the filter back on. Reads the repository's list, not [tagOptions]'
        // initial empty one, which must not count as "deleted" at startup.
        viewModelScope.launch {
            tagRepository.observeAllTagNames().collect { names ->
                _tagFilter.value = effectiveTagFilter(_tagFilter.value, names)
            }
        }
    }

    // Pickable account options for the account filter dropdown (alias-preferred labels).
    val accountOptions: StateFlow<List<AccountOption>> =
        accountBalanceRepository.getAllLatestBalances()
            .map { accountOptions(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * The breakdown's grouping (#422), remembered like the chart type. A stored Pro
     * grouping shows as Category while the user isn't Pro (a lapsed subscription).
     */
    val groupBy: StateFlow<AnalyticsGroupBy> = combine(
        userPreferencesRepository.getAnalyticsGroupBy(),
        isProEntitled
    ) { saved, isPro -> AnalyticsGroupBy.fromSaved(saved).allowedFor(isPro) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AnalyticsGroupBy.CATEGORY)

    /** Picks a grouping. A Pro one without Pro is ignored; the screen shows the upgrade sheet instead. */
    fun setGroupBy(groupBy: AnalyticsGroupBy) {
        if (groupBy.allowedFor(isProEntitled.value) != groupBy) return
        viewModelScope.launch { userPreferencesRepository.saveAnalyticsGroupBy(groupBy.name) }
    }

    private val _selectedChartType = MutableStateFlow(ChartType.LINE)
    val selectedChartType: StateFlow<ChartType> = _selectedChartType.asStateFlow()

    init {
        viewModelScope.launch {
            defaultTypeFilter.collect { typeFilter.onDefaultChanged(it) }
        }

        viewModelScope.launch {
            userPreferencesRepository.getAnalyticsChartType().collect { saved ->
                _selectedChartType.value = ChartType.fromSaved(saved)
            }
        }

        viewModelScope.launch {
            nativeCurrency.compareAndSet("", userPreferencesRepository.baseCurrency.first())
        }
    }

    // Store custom date range as epoch days to survive process death
    // Stored as Pair<Long, Long> (startEpochDay, endEpochDay) in SavedStateHandle
    private val _customDateRangeEpochDays = savedStateHandle.getStateFlow<Pair<Long, Long>?>("customDateRange", null)

    // Expose as LocalDate pair for convenience
    val customDateRange: StateFlow<Pair<LocalDate, LocalDate>?> = _customDateRangeEpochDays
        .map { epochDays ->
            epochDays?.let { (startEpochDay, endEpochDay) ->
                LocalDate.ofEpochDay(startEpochDay) to LocalDate.ofEpochDay(endEpochDay)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    private val _availableCurrencies = MutableStateFlow<List<String>>(emptyList())
    val availableCurrencies: StateFlow<List<String>> = _availableCurrencies.asStateFlow()

    /** Whether the user has any transaction at all, so an empty period isn't mistaken for a new user. */
    val hasAnyTransactions: StateFlow<Boolean> = transactionRepository.observeActiveTransactionCount()
        .map { it > 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    // Reactive UI state that automatically updates when any filter changes
    // Uses flatMapLatest to cancel previous data loads when filters change (prevents race conditions)
    val uiState: StateFlow<AnalyticsUiState> = combine(
        // Re-emit the period when the cycle start day changes so the data
        // reloads along with the chip label (#686).
        combine(_selectedPeriod, budgetCycleStartDay) { period, _ -> period },
        customDateRange,
        transactionTypeFilter,
        currencyScope,
        combine(_categoryFilter, selectedProfileId, _accountFilter, _leftOutAccounts, tagFilter, ::GroupFilters)
    ) { period, customRange, typeFilter, currencyScope, filters ->
        FilterState(
            period,
            customRange,
            typeFilter,
            currencyScope.currency,
            currencyScope.unified,
            filters.categoryFilter,
            filters.profileId,
            filters.accountFilter,
            filters.leftOutAccounts,
            filters.tagFilter
        )
    }.combine(
        combine(
            accountBalanceRepository.getAllLatestBalances(),
            cardRepository.getAllCards(),
            ignoredAccountsStore.keysFlow,
            ::Triple
        )
    ) { fs, accounts ->
        fs to accounts
    }.combine(categoryIndex) { (fs, accounts), index ->
        Triple(fs, accounts, index)
    }.combine(tagRepository.observeTransactionTagNames()) { triple, tagMap ->
        triple to tagMap
    }.flatMapLatest { (triple, tagMap) ->
        val (filterState, accounts, catIndex) = triple
        val (balances, cards, ignoredKeys) = accounts
        val categoryColorMap = catIndex.colors
        // The filtered breakdown shows each category in the family separately.
        val categoryFilterSet = filterState.categoryFilter?.let { catIndex.all.expandWithChildren(listOf(it)) }
        val parentOf = if (categoryFilterSet == null) catIndex.parentOf else emptyMap()
        // Determine date range based on selected period. The two "month"
        // periods are special: they follow the user's custom budget cycle
        // (e.g. 25th → 24th) instead of the calendar month, so the analytics
        // range lines up with the home/cycle everywhere else in the app.
        val dateRange = if (filterState.period == TimePeriod.CUSTOM) {
            val customRange = filterState.customRange
            // Guard against invalid state: CUSTOM period must have a date range
            if (customRange == null) {
                android.util.Log.e("AnalyticsViewModel",
                    "CUSTOM period selected but no date range set - falling back to THIS_MONTH")
                // Auto-correct the invalid state
                _selectedPeriod.value = TimePeriod.THIS_MONTH
                getCycleRange(TimePeriod.THIS_MONTH)
            } else {
                customRange
            }
        } else if (filterState.period.followsBudgetCycle) {
            getCycleRange(filterState.period)
        } else {
            getDateRangeForPeriod(filterState.period)
        }

        if (filterState.currency.isBlank()) return@flatMapLatest emptyFlow()
        if (dateRange == null) {
            // No valid date range, return empty state
            flowOf(AnalyticsUiState(isLoading = false))
        } else {
            // Scope a loaded transaction list to the selected profile and exclude
            // hidden accounts (mirrors the Home screen's account scoping).
            fun scopeTransactions(
                txs: List<TransactionWithSplits>
            ): List<TransactionWithSplits> {
                val hidden = IgnoredAccountsStore.withLinkedCards(ignoredKeys, cards, balances)
                val cardAccounts = IgnoredAccountsStore.linkedCardAccounts(cards, balances).filterValues { it !in hidden }
                val profileKeys = buildProfileAccountKeys(balances, cards)
                val keptIds = filterTransactionsByProfile(
                    txs.map { it.transaction },
                    filterState.profileId,
                    profileKeys
                ).mapTo(HashSet()) { it.id }
                val accountKey = filterState.accountFilter
                val tagged = filterByTag(txs, filterState.tagFilter, tagMap) { it.transaction.id }
                return withoutAccounts(tagged, filterState.leftOutAccounts, cardAccounts) { it.transaction }.mapNotNull { tw ->
                    val filedKey = accountKeyOf(tw.transaction)
                    // A linked card's row is its account's: filtered and grouped with it.
                    val account = cardAccounts[filedKey].takeIf { filedKey != accountKey }
                    val kept = tw.transaction.id in keptIds && filedKey !in hidden &&
                        (accountKey.isNullOrBlank() || (account ?: filedKey) == accountKey)
                    when {
                        !kept -> null
                        account == null -> tw
                        else -> tw.copy(transaction = tw.transaction.copy(accountNumber = account.substringAfterLast('_')))
                    }
                }
            }

            // First load all transactions for the date range to get available currencies
            transactionRepository.getTransactionsBetweenDates(
                startDate = dateRange.first,
                endDate = dateRange.second
            ).flatMapLatest { allTransactions ->
                // Update available currencies using standard sorting (INR first, then alphabetical)
                val allCurrencies = CurrencyUtils.sortCurrencies(
                    allTransactions.map { it.currency }.distinct()
                )
                _availableCurrencies.value = allCurrencies

                // Only native mode falls back to an available currency. The unified
                // display currency can be absent from the source transactions.
                val currentSelectedCurrency = filterState.currency
                if (!filterState.isUnifiedMode && allCurrencies.isNotEmpty() && currentSelectedCurrency !in allCurrencies) {
                    nativeCurrency.compareAndSet(currentSelectedCurrency, allCurrencies.first())
                    return@flatMapLatest emptyFlow()
                }

                // Load transactions with splits for proper category breakdown
                if (filterState.isUnifiedMode) {
                    // Unified mode: load ALL currencies
                    transactionRepository.getTransactionsWithSplitsFiltered(
                        startDate = dateRange.first,
                        endDate = dateRange.second
                    ).map { txs -> scopeTransactions(txs) to true }
                } else {
                    transactionRepository.getTransactionsWithSplitsFiltered(
                        startDate = dateRange.first,
                        endDate = dateRange.second,
                        currency = filterState.currency
                    ).map { txs -> scopeTransactions(txs) to false }
                }
            }.mapLatest { (allTransactionsWithSplits, isUnified) ->
                val filteredTransactionsWithSplits =
                    analyticsRowsFor(allTransactionsWithSplits, filterState.typeFilter)

                // Compute available categories BEFORE applying category filter
                val allCategoryNames = filteredTransactionsWithSplits
                    .map { txWithSplits -> txWithSplits.getAmountByCategory().keys }
                    .flatten()
                    .map { it.ifEmpty { "Others" } }
                    .distinct()
                    .sorted()

                // Apply category filter
                // A parent category filter includes its sub-categories (#374).
                val categoryFilteredWithSplits = categoryFilterSet?.let { set ->
                    filteredTransactionsWithSplits.filter { txWithSplits ->
                        txWithSplits.getAmountByCategory().keys
                            .map { it.ifEmpty { "Others" } }
                            .any { it in set }
                    }
                } ?: filteredTransactionsWithSplits

                val filteredTransactions = categoryFilteredWithSplits.map { it.transaction }
                val displayCurrency = filterState.currency

                // Gross totals and full-transaction groups use the same converted rows.
                val counted = filteredTransactions.mapNotNull { tx ->
                    val amount = if (isUnified) {
                        currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)
                            ?: return@mapNotNull null // Never-rated pair (#670).
                    } else tx.amount
                    CountedRow(tx, Money(amount, if (isUnified) displayCurrency else tx.currency))
                }
                var totalSpending = counted.sumOf { it.money.amount }

                // Net refunds out of the spend views (Expense, Spending) — see [refundNetting].
                val refunds = refundNetting(
                    allTransactionsWithSplits, filterState.typeFilter, categoryFilterSet, parentOf
                ) { tx ->
                    if (isUnified) {
                        // never-rated pair → null: skip, don't face-value (#670)
                        currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)
                    } else tx.amount
                }
                if (filterState.typeFilter.netsRefunds) totalSpending = netOf(totalSpending, refunds.total)
                // Total refund value netted off the headline total. Used to explain the
                // gap when the per-category floor leaves the bars summing above the total (#704).
                val refundNettedTotal = refunds.total

                val categoryBreakdown = calculateCategoryBreakdown(
                    categoryFilteredWithSplits,
                    categoryFilterSet,
                    parentOf,
                    categoryColorMap,
                    refunds.byCategory,
                    totalSpending
                ) { amount, currency ->
                    if (isUnified) currencyConversionService.convertAmountOrNull(amount, currency, displayCurrency)
                    else amount
                }

                // When refunds over-net a category, its bar floors at zero while the full
                // refund still comes off the total — so the bars can sum above the headline
                // total. Surface the netted refund only when that actually happens, so the
                // UI can explain why the "Spending by category" bars don't add up (#704).
                val categorySum = categoryBreakdown.fold(BigDecimal.ZERO) { acc, c -> acc + c.amount }
                val refundNettedFromTotal =
                    if (refundNettedTotal > BigDecimal.ZERO && categorySum > totalSpending) refundNettedTotal
                    else BigDecimal.ZERO

                // Tags overlap, unlike categories: a transaction counts in full under
                // each of its tags, so tag totals can add up to more than the total.
                // Untagged rows go under "No tag".
                val noTagLabel = context.getString(R.string.analytics_no_tag)
                val tagBreakdown = groupTotals(counted) { tagKeys(tagMap[it.id]) }
                    .map { (tag, group) ->
                        val amount = group.amountIn(displayCurrency)
                        TagData(
                            name = tag ?: noTagLabel,
                            amount = amount,
                            percentage = shareOf(amount, totalSpending),
                            transactionCount = group.rows.size,
                            isUntagged = tag == null
                        )
                    }
                    .sortedByDescending { it.amount }
                val tagsOverlap = counted.any { (tagMap[it.tx.id]?.size ?: 0) > 1 }

                val merchantBreakdown = groupTotals(counted) { listOf(it.merchantName) }
                    .map { (merchant, group) ->
                        MerchantData(
                            name = merchant,
                            amount = netOf(group.amountIn(displayCurrency), refunds.byMerchant[merchant]),
                            transactionCount = group.rows.size,
                            isSubscription = group.rows.any { it.tx.isRecurring }
                        )
                    }
                    // Every merchant, so the rows add up to the total above them (#1803).
                    // ponytail: "View all" composes them in a plain Column; make it lazy
                    // if histories with thousands of merchants show jank.
                    .sortedByDescending { it.amount }

                // Group by account. Labels prefer the alias, as the account filter does.
                val accountLabels = accountOptions(balances).associate { it.key to it.label }
                val unknownAccount = context.getString(R.string.analytics_unknown_account)
                val accountBreakdown = groupTotals(counted) { listOf(accountKeyOf(it)) }
                    .map { (accountKey, group) ->
                        // Net refunds credited back to this account (floored at zero) so
                        // the account total — and its % of the net grand total — stay sane.
                        val accountAmount = netOf(group.amountIn(displayCurrency), refunds.byAccount[accountKey])
                        AccountBreakdownData(
                            key = accountKey,
                            label = accountLabelFor(accountKey, group.rows.first().tx, accountLabels, unknownAccount),
                            amount = accountAmount,
                            percentage = shareOf(accountAmount, totalSpending),
                            transactionCount = group.rows.size
                        )
                    }
                    .sortedByDescending { it.amount }

                // Group by day of week, all seven days in the locale's week order.
                // Refunds net off the weekday they landed on, as the trend nets per day.
                val locale = java.util.Locale.getDefault()
                val weekdayRefunds = refunds.byDay.entries
                    .groupBy({ it.key.dayOfWeek }, { it.value })
                    .mapValues { (_, amounts) -> amounts.fold(BigDecimal.ZERO, BigDecimal::add) }
                val byWeekday = groupTotals(counted) { listOf(it.dateTime.dayOfWeek) }
                val dayOfWeekBreakdown = if (counted.isEmpty()) emptyList() else weekdayOrder(locale).map { day ->
                    val group = byWeekday[day]
                    val amount = netOf(group?.amountIn(displayCurrency) ?: BigDecimal.ZERO, weekdayRefunds[day])
                    TagData(
                        name = day.getDisplayName(java.time.format.TextStyle.FULL, locale),
                        amount = amount,
                        percentage = shareOf(amount, totalSpending),
                        transactionCount = group?.rows?.size ?: 0
                    )
                }

                // The periods before this one, most recent first: budget cycles for the
                // month periods, financial years for the FY. All time and custom ranges
                // have no natural predecessor, so they get no history.
                val historyKind = when {
                    filterState.period.followsBudgetCycle -> PeriodKind.CYCLE
                    filterState.period == TimePeriod.CURRENT_FY -> PeriodKind.FINANCIAL_YEAR
                    else -> null
                }
                val previousRanges = when (historyKind) {
                    PeriodKind.CYCLE -> {
                        val startDay = userPreferencesRepository.getBudgetCycleStartDay()
                        generateSequence(BudgetCycle.previousCycle(dateRange, startDay)) {
                            BudgetCycle.previousCycle(it, startDay)
                        }.take(HISTORY_PERIODS - 1).toList()
                    }
                    PeriodKind.FINANCIAL_YEAR -> (1 until HISTORY_PERIODS).map { n ->
                        dateRange.first.minusYears(n.toLong()) to dateRange.first.minusYears(n - 1L).minusDays(1)
                    }
                    null -> emptyList()
                }
                // One query over every previous period, bucketed in memory below: the
                // history used to cost a query per period on each database emission.
                val historyRows = previousRanges.lastOrNull()?.let { oldest ->
                    val span = oldest.first to previousRanges.first().second
                    scopeTransactions(
                        if (isUnified) {
                            transactionRepository.getTransactionsWithSplitsFiltered(span.first, span.second).first()
                        } else {
                            transactionRepository.getTransactionsWithSplitsFiltered(span.first, span.second, displayCurrency).first()
                        }
                    )
                }.orEmpty()

                // This view's net total over a previous range (same filters, refunds
                // netted), from [historyRows] with the range query's own bounds; null
                // when the range has no rows.
                suspend fun spendIn(range: Pair<LocalDate, LocalDate>): PeriodNetSpend? {
                    val from = range.first.atStartOfDay()
                    val to = range.second.atTime(23, 59, 59)
                    val rows = historyRows.filter {
                        val at = it.transaction.dateTime
                        !at.isBefore(from) && !at.isAfter(to)
                    }
                    return if (rows.isEmpty()) null else netSpend(rows, filterState.typeFilter, categoryFilterSet, parentOf, isUnified, displayCurrency)
                }
                val previousSpend = previousRanges.map { spendIn(it) }
                val today = LocalDate.now()
                val inProgress = today in dateRange.first..dateRange.second
                val throughToday = if (historyKind != null && inProgress && allTransactionsWithSplits.any { it.transaction.dateTime.toLocalDate() > today }) {
                    netSpend(
                        allTransactionsWithSplits.filter { it.transaction.dateTime.toLocalDate() <= today },
                        filterState.typeFilter, categoryFilterSet, parentOf, isUnified, displayCurrency
                    ).total
                } else totalSpending
                val periodHistory = historyKind?.let { kind ->
                    // A running period is compared with the same number of days of the
                    // one before, not its full total: day 10 against a whole month always
                    // reads as "less".
                    val change = previousRanges.firstOrNull()?.let { prev ->
                        val prevSpend = previousSpend.first() ?: return@let null
                        val base = if (inProgress) {
                            val elapsed = ChronoUnit.DAYS.between(dateRange.first, today)
                            spendIn(prev.first to minOf(prev.first.plusDays(elapsed), prev.second))?.total ?: BigDecimal.ZERO
                        } else prevSpend.total
                        val previousBar = PeriodSpend(prev.first, prev.second, prevSpend.total, prevSpend.hasVisibleRows)
                        PeriodChange.of(throughToday, base, previousBar, inProgress)
                    }
                    val past = previousRanges.zip(previousSpend) { range, spend ->
                        PeriodSpend(range.first, range.second, spend?.total ?: BigDecimal.ZERO, spend?.hasVisibleRows == true)
                    }.reversed()
                    PeriodHistory(
                        kind = kind,
                        currency = displayCurrency,
                        periods = past + PeriodSpend(
                            dateRange.first, dateRange.second, totalSpending, counted.isNotEmpty()
                        ),
                        change = change
                    )
                }

                // Month-end forecast: this cycle only, in a spend view. "Usual" is this
                // view's total (same filters, refunds netted) over the previous cycles.
                val forecast = if (filterState.period == TimePeriod.THIS_MONTH && filterState.typeFilter.netsRefunds) {
                    val history = PayeeHistory.before(dateRange.first, historyRows.mapNotNull { it.transaction.forTotals() })
                    val payments = counted.filter { it.tx.dateTime.toLocalDate() <= today }
                        .map { Payment(it.tx.merchantName, it.money.amount, history.rhythmOf(it.tx)) }
                    val elapsed = ChronoUnit.DAYS.between(dateRange.first, today).toInt() + 1
                    SpendForecast.of(
                        throughToday, displayCurrency, dateRange.first, dateRange.second, today, previousSpend.map { it?.total },
                        // Refunds may be for one of these, so they come off.
                        oneOff = oneOffTotal(payments, elapsed) - refunds.byDay.filterKeys { it <= today }.values.fold(BigDecimal.ZERO, BigDecimal::add),
                    )
                } else null

                val trend = calculateTrend(counted, dateRange, filterState.period, displayCurrency, refunds.byDay)
                AnalyticsUiState(
                    totalSpending = totalSpending,
                    categoryBreakdown = categoryBreakdown,
                    topMerchants = merchantBreakdown,
                    transactionCount = counted.size,
                    currency = displayCurrency,
                    isUnifiedMode = filterState.isUnifiedMode,
                    profileId = filterState.profileId,
                    period = filterState.period,
                    dateRange = dateRange,
                    typeFilter = filterState.typeFilter,
                    categoryFilter = filterState.categoryFilter,
                    accountFilter = filterState.accountFilter,
                    leftOutAccounts = filterState.leftOutAccounts,
                    tagFilter = filterState.tagFilter,
                    isLoading = false,
                    spendingTrend = trend.line,
                    spendingTrendSpan = trend.lineSpan,
                    dailyTrend = trend.daily,
                    availableCategories = allCategoryNames,
                    refundNettedFromTotal = refundNettedFromTotal,
                    unratedCount = filteredTransactions.size - counted.size,
                    accountBreakdown = accountBreakdown,
                    tagBreakdown = tagBreakdown,
                    tagsOverlap = tagsOverlap,
                    dayOfWeekBreakdown = dayOfWeekBreakdown,
                    forecast = forecast,
                    periodHistory = periodHistory,
                    categoryFilterChildren = categoryFilterSet.orEmpty() - listOfNotNull(filterState.categoryFilter)
                )
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AnalyticsUiState(isLoading = true)
    )

    /** A view's headline total over [rows] and whether its chart bar can open a list. */
    private suspend fun netSpend(
        rows: List<TransactionWithSplits>,
        filter: TransactionTypeFilter,
        categoryFilter: Set<String>?,
        parentOf: Map<String, String>,
        isUnified: Boolean,
        displayCurrency: String
    ): PeriodNetSpend = periodNetSpend(rows, filter, categoryFilter, parentOf) { tx ->
        if (isUnified) currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)
        else tx.amount
    }

    fun selectPeriod(period: TimePeriod) {
        _selectedPeriod.value = period
    }

    /** Back to the default view, which then follows the card-spend setting again. */
    fun resetTransactionTypeFilter() = typeFilter.reset()

    fun setTransactionTypeFilter(filter: TransactionTypeFilter) = typeFilter.pick(filter)

    fun selectCurrency(currency: String) {
        nativeCurrency.value = currency
    }

    fun setCategoryFilter(category: String) {
        _categoryFilter.value = category
    }

    fun clearCategoryFilter() {
        _categoryFilter.value = null
    }

    /** Sets the account filter; null clears it ("All accounts"). */
    fun setAccountFilter(accountKey: String?) {
        _leftOutAccounts.value = emptySet()
        _accountFilter.value = accountKey
    }

    /** Leaves the account out, or brings it back. Replaces a single-account pick. */
    fun toggleLeftOutAccount(accountKey: String) {
        _accountFilter.value = null
        _leftOutAccounts.update { if (accountKey in it) it - accountKey else it + accountKey }
    }

    /** Sets the tag filter; null clears it ("All tags"). */
    fun setTagFilter(tag: String?) {
        _tagFilter.value = tag
    }

    fun setChartType(type: ChartType) {
        _selectedChartType.value = type
        viewModelScope.launch {
            userPreferencesRepository.saveAnalyticsChartType(type.name)
        }
    }

    /**
     * Sets a custom date range filter and switches the period to CUSTOM.
     * Date range is persisted in SavedStateHandle to survive process death.
     *
     * @param startDate The start date (inclusive)
     * @param endDate The end date (inclusive)
     * @throws IllegalArgumentException if startDate > endDate
     */
    fun setCustomDateRange(startDate: LocalDate, endDate: LocalDate) {
        require(startDate <= endDate) {
            "Start date ($startDate) must be before or equal to end date ($endDate)"
        }
        // Store as epoch days for process death survival
        savedStateHandle["customDateRange"] = startDate.toEpochDay() to endDate.toEpochDay()
        _selectedPeriod.value = TimePeriod.CUSTOM
    }

    /**
     * Clears the custom date range and resets to THIS_MONTH period.
     * Always safe to call - ensures we never have CUSTOM period with null dates.
     */
    fun clearCustomDateRange() {
        savedStateHandle["customDateRange"] = null
        // Always reset to a valid period to prevent CUSTOM with null dates
        if (_selectedPeriod.value == TimePeriod.CUSTOM) {
            _selectedPeriod.value = TimePeriod.THIS_MONTH
        }
    }

    /**
     * The "This Month" / "Last Month" range for the Analytics tab. Honours the
     * user's configured budget cycle start day (e.g. 25th → 24th) instead of
     * the calendar month, so the chart and stats line up with the cycle used
     * everywhere else in the app.
     *
     * Only ever called for a period where [TimePeriod.followsBudgetCycle] is
     * true, so the non-null assertion cannot fire.
     */
    private suspend fun getCycleRange(period: TimePeriod): Pair<LocalDate, LocalDate> {
        val startDay = userPreferencesRepository.getBudgetCycleStartDay()
        return getCycleAwareDateRange(period, startDay)!!
    }
}

internal data class AnalyticsTrend(
    val line: List<BalancePoint>,
    val daily: List<BalancePoint>,
    val lineSpan: PointSpan
)

internal fun calculateTrend(
    rows: List<CountedRow>,
    dateRange: Pair<LocalDate, LocalDate>,
    period: TimePeriod,
    currency: String,
    refunds: Map<LocalDate, BigDecimal>,
    today: LocalDate = LocalDate.now()
): AnalyticsTrend {
    val (start, end) = dateRange
    val firstDate = if (period == TimePeriod.ALL) {
        // From the first spend or refund: a refund before the first spend still nets off.
        (rows.map { it.tx.dateTime.toLocalDate() } + refunds.keys).minOrNull()
            ?.withDayOfMonth(1)?.coerceAtLeast(start) ?: start
    } else start
    val lastDate = minOf(end, today)
    val byDay = groupTotals(rows) { listOf(it.dateTime.toLocalDate()) }
    val dates = generateSequence(firstDate) { it.plusDays(1) }.takeWhile { it <= lastDate }
    // Keep unfloored daily net amounts until the chosen line buckets are formed.
    // Otherwise an over-refund on one day would disappear from its month or year.
    val netByDate = dates.associateWith { date ->
        (byDay[date]?.amountIn(currency) ?: BigDecimal.ZERO) - (refunds[date] ?: BigDecimal.ZERO)
    }
    fun point(date: LocalDate, amount: BigDecimal) =
        BalancePoint(date.atStartOfDay(), amount.coerceAtLeast(BigDecimal.ZERO), currency)

    val daily = netByDate.map { (date, amount) -> point(date, amount) }
    if (period != TimePeriod.CURRENT_FY && period != TimePeriod.ALL) return AnalyticsTrend(daily, daily, PointSpan.DAY)

    val byYear = period == TimePeriod.ALL && ChronoUnit.YEARS.between(firstDate, end) >= 2
    val line = netByDate.entries.groupBy { (date, _) ->
        if (byYear) date.withDayOfYear(1) else date.withDayOfMonth(1)
    }.map { (date, values) -> point(date, values.sumOf { it.value }) }
    return AnalyticsTrend(line, daily, if (byYear) PointSpan.YEAR else PointSpan.MONTH)
}

/**
 * Internal state for combining all filter parameters.
 * Used in reactive Flow to trigger data reload when any filter changes.
 */
private data class FilterState(
    val period: TimePeriod,
    val customRange: Pair<LocalDate, LocalDate>?,
    val typeFilter: TransactionTypeFilter,
    val currency: String,
    val isUnifiedMode: Boolean = false,
    val categoryFilter: String? = null,
    val profileId: Long? = null,
    val accountFilter: String? = null,
    val leftOutAccounts: Set<String> = emptySet(),
    val tagFilter: String? = null
)

/**
 * Helper tuple for combining the unified-mode, category, profile, and account
 * filter flows (Kotlin's [combine] caps at a small arity).
 */
private data class GroupFilters(
    val categoryFilter: String?,
    val profileId: Long?,
    val accountFilter: String?,
    val leftOutAccounts: Set<String>,
    val tagFilter: String?
)

internal data class AnalyticsCurrencyScope(val currency: String, val unified: Boolean)

data class AnalyticsUiState(
    val totalSpending: BigDecimal = BigDecimal.ZERO,
    val categoryBreakdown: List<CategoryData> = emptyList(),
    val topMerchants: List<MerchantData> = emptyList(),
    val transactionCount: Int = 0,
    val currency: String = "",
    /** Every currency converted into [currency], or [currency]'s own rows only. */
    val isUnifiedMode: Boolean = false,
    /** The profile the figures were worked out in; null for all of them. */
    val profileId: Long? = null,
    val period: TimePeriod = TimePeriod.THIS_MONTH,
    val dateRange: Pair<LocalDate, LocalDate>? = null,
    val typeFilter: TransactionTypeFilter = TransactionTypeFilter.EXPENSE,
    val categoryFilter: String? = null,
    val accountFilter: String? = null,
    val leftOutAccounts: Set<String> = emptySet(),
    val tagFilter: String? = null,
    val isLoading: Boolean = true,
    val spendingTrend: List<BalancePoint> = emptyList(),
    val spendingTrendSpan: PointSpan = PointSpan.DAY,
    val dailyTrend: List<BalancePoint> = emptyList(),
    val availableCategories: List<String> = emptyList(),
    // Refund value netted off the total when the per-category floor makes the
    // "Spending by category" bars sum above the headline total (#704). Zero when
    // the bars reconcile; the UI shows an explainer only when this is positive.
    val refundNettedFromTotal: BigDecimal = BigDecimal.ZERO,
    /** Unified mode: transactions left out of every figure because their currency has no rate (#670). */
    val unratedCount: Int = 0,
    val accountBreakdown: List<AccountBreakdownData> = emptyList(),
    val tagBreakdown: List<TagData> = emptyList(),
    // A counted row carries several tags, so the tag totals can add up to more
    // than the total; the tag view says so in a footnote (#422).
    val tagsOverlap: Boolean = false,
    // Mon–Sun in the locale's week order; reuses TagData's name/amount/share shape.
    val dayOfWeekBreakdown: List<TagData> = emptyList(),
    val forecast: SpendForecast? = null,
    // The selected period and the ones before it, for the Insights hero chart;
    // null for All time and custom ranges.
    val periodHistory: PeriodHistory? = null,
    /** Children of the filtered category, including those with no rows in the selected period. */
    val categoryFilterChildren: Set<String> = emptySet()
)

internal data class PeriodNetSpend(val total: BigDecimal, val hasVisibleRows: Boolean)

/** Refunds can lower the figure without appearing as rows in its spending list. */
internal suspend fun periodNetSpend(
    rows: List<TransactionWithSplits>,
    filter: TransactionTypeFilter,
    categoryFilter: Set<String>?,
    parentOf: Map<String, String>,
    amountOf: suspend (TransactionEntity) -> BigDecimal?
): PeriodNetSpend {
    var gross: BigDecimal? = null
    for (row in analyticsRowsFor(rows, filter)) {
        if (categoryFilter != null && row.getAmountByCategory().keys.none { it.ifEmpty { "Others" } in categoryFilter }) continue
        val amount = amountOf(row.transaction) ?: continue
        gross = (gross ?: BigDecimal.ZERO) + amount
    }
    val refunds = refundNetting(rows, filter, categoryFilter, parentOf, amountOf).total
    return PeriodNetSpend(netOf(gross ?: BigDecimal.ZERO, refunds), hasVisibleRows = gross != null)
}

/** Whole-number magnitude of a percentage change, using the original amounts. */
internal fun periodChangePercent(current: BigDecimal, base: BigDecimal): BigInteger? =
    if (base.signum() <= 0) null else (current - base).abs()
        .multiply(BigDecimal(100))
        .divide(base, 0, RoundingMode.HALF_UP)
        .toBigIntegerExact()

/** Bars in the Insights hero chart: the selected period and the five before it. */
internal const val HISTORY_PERIODS = 6

enum class PeriodKind { CYCLE, FINANCIAL_YEAR }

/** One period's net total in the view's currency. */
data class PeriodSpend(
    val start: LocalDate,
    val end: LocalDate,
    val amount: BigDecimal,
    /** False when no rows contribute to the scoped figure. */
    val hasData: Boolean
)

/** The selected period against the one before it. */
data class PeriodChange(
    val previous: PeriodSpend,
    /** Whole-number size of the change; the direction is [isUp]. */
    val percent: BigInteger,
    val isUp: Boolean,
    /** The selected period is still running, so it was compared with the same days of [previous]. */
    val toDate: Boolean
) {
    companion object {
        /** Null when there is nothing to compare with (no spend in the base). */
        fun of(current: BigDecimal, base: BigDecimal, previous: PeriodSpend, toDate: Boolean): PeriodChange? {
            val percent = periodChangePercent(current, base) ?: return null
            return PeriodChange(previous, percent, current > base, toDate)
        }
    }
}

/** One currency's history: [periods] run oldest first and end with the selected period. */
data class PeriodHistory(
    val kind: PeriodKind,
    val currency: String,
    val periods: List<PeriodSpend>,
    val change: PeriodChange?
)

data class AccountBreakdownData(
    val key: String,
    val label: String,
    val amount: BigDecimal,
    val percentage: Float,
    val transactionCount: Int
)

data class CategoryData(
    val name: String,
    val amount: BigDecimal,
    val percentage: Float,
    val transactionCount: Int,
    // Hex color (e.g. "#4CAF50") of the user's category, when known. Null falls
    // back to the built-in CategoryMapping palette, then gray (#586).
    val color: String? = null,
    // Its biggest merchants, before refunds: a refund nets off the category, not a merchant in it.
    val topMerchants: List<MerchantData> = emptyList()
)

/** Merchants shown in a category's detail sheet. */
internal const val CATEGORY_TOP_MERCHANTS = 5

data class TagData(
    val name: String,
    val amount: BigDecimal,
    val percentage: Float,
    val transactionCount: Int,
    // The "No tag" row: there's no Transactions filter for it, so it isn't tappable.
    val isUntagged: Boolean = false
)

data class MerchantData(
    val name: String,
    val amount: BigDecimal,
    val transactionCount: Int,
    val isSubscription: Boolean
)
