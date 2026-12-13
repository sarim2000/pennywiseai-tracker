package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.domain.security.AppAuthManager

import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.R
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.expandWithChildren
import com.pennywiseai.tracker.data.database.entity.parentNameOf
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.TransactionLinkRepository
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.isCategoryCompatibleWithType
import com.pennywiseai.tracker.presentation.common.isCategoryNameCompatibleWithType
import com.pennywiseai.tracker.presentation.common.getCycleAwareDateRange
import com.pennywiseai.tracker.presentation.common.getDateRangeForPeriod
import com.pennywiseai.tracker.presentation.common.CurrencyGroupedTotals
import com.pennywiseai.tracker.presentation.common.CurrencyTotals
import com.pennywiseai.tracker.presentation.common.AccountOption
import com.pennywiseai.tracker.presentation.common.accountOptions
import com.pennywiseai.tracker.presentation.common.buildProfileAccountKeys
import com.pennywiseai.tracker.presentation.common.filterTransactionsByAccount
import com.pennywiseai.tracker.presentation.common.filterTransactionsByProfile
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.RestoreTransactionUseCase
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.utils.countingTransferPairsOnce
import com.pennywiseai.tracker.utils.forTotals
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.SmsReportUrlBuilder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class TransactionsViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val tagRepository: TagRepository,
    private val merchantAliasRepository: MerchantAliasRepository,
    private val merchantMappingRepository: MerchantMappingRepository,
    private val transactionSplitDao: TransactionSplitDao,
    private val userPreferencesRepository: com.pennywiseai.tracker.data.preferences.UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: com.pennywiseai.tracker.data.repository.CardRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore,
    private val profileRepository: ProfileRepository,
    private val transactionGroupRepository: TransactionGroupRepository,
    private val deleteTransactionUseCase: DeleteTransactionUseCase,
    private val restoreTransactionUseCase: RestoreTransactionUseCase,
    private val transactionLinkRepository: TransactionLinkRepository,
    private val biometricAuthManager: com.pennywiseai.tracker.domain.security.BiometricAuthManager,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val appAuthManager: AppAuthManager
) : ViewModel() {

    // Keep home-screen widgets in sync with edits made here (delete/undo,
    // bulk category changes, transfer marking).
    private fun refreshWidgets() =
        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val linkedSummaryMap: StateFlow<Map<Long, LinkedTransactionSummary>> =
        transactionLinkRepository.observeLinkedSummaryMap()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val duplicateCountsMap: StateFlow<Map<Long, Int>> =
        transactionRepository.observeDuplicateCounts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val isIncomeHiddenByDefault: StateFlow<Boolean> = userPreferencesRepository.isIncomeHiddenByDefault
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun unlockIncome(
        activity: androidx.fragment.app.FragmentActivity,
        onSuccess: () -> Unit = {}
    ) {
        if (com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked) {
            onSuccess()
            return
        }
        appAuthManager.authenticate(
            activity = activity,
            title = context.getString(R.string.income_privacy_prompt_title),
            onSuccess = {
                com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked = true
                onSuccess()
            },
            onError = { /* ignored */ }
        )
    }

    // transactionId -> tag names, kept in sync for in-memory tag search.
    val transactionTagsMap: StateFlow<Map<Long, List<String>>> =
        tagRepository.observeTransactionTagNames()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // raw merchant name -> user-set display alias (#583), so a merchant's alias
    // is searchable too, not just its raw name (#691).
    private val merchantAliases: StateFlow<Map<String, String>> =
        merchantAliasRepository.getAllAliases()
            .map { list -> list.associate { it.merchantName to it.alias } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val splitTransactionIds: StateFlow<Set<Long>> = transactionRepository.observeAllSplits()
        .map { splits -> splits.mapTo(HashSet()) { it.transactionId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    fun observeSplitsForTransaction(transactionId: Long) =
        transactionRepository.getSplitsForTransaction(transactionId)

    fun saveSplits(transactionId: Long, splits: List<com.pennywiseai.tracker.ui.components.SplitItem>) {
        viewModelScope.launch {
            if (splits.isEmpty()) {
                transactionRepository.removeSplits(transactionId)
            } else {
                val entities = splits.map {
                    com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(
                        id = it.id,
                        transactionId = transactionId,
                        category = it.category,
                        amount = it.amount
                    )
                }
                transactionRepository.saveSplits(transactionId, entities)
            }
            refreshWidgets()
        }
    }
    
    private val _selectedPeriod = MutableStateFlow(TimePeriod.THIS_MONTH)
    val selectedPeriod: StateFlow<TimePeriod> = _selectedPeriod.asStateFlow()

    val defaultPeriod: StateFlow<TimePeriod> = userPreferencesRepository.defaultPeriod
        .map { name ->
            try { TimePeriod.valueOf(name) } catch (_: Exception) { TimePeriod.THIS_MONTH }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TimePeriod.THIS_MONTH)

    val defaultTypes: StateFlow<Set<TransactionTypeFilter>> = userPreferencesRepository.defaultTransactionTypes
        .map { strings ->
            if (strings.contains("ALL") || strings.isEmpty()) {
                emptySet()
            } else {
                strings.mapNotNull { name ->
                    try { TransactionTypeFilter.valueOf(name) } catch (_: Exception) { null }
                }.toSet()
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val defaultCategories: StateFlow<Set<String>> = userPreferencesRepository.defaultCategories
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val defaultAccounts: StateFlow<Set<String>> = userPreferencesRepository.defaultAccounts
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val defaultTags: StateFlow<Set<String>> = userPreferencesRepository.defaultTags
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Drives the period chip's date label (#686). */
    val budgetCycleStartDay: StateFlow<Int> = userPreferencesRepository.budgetCycleStartDay
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1)
    
    private val _categoryFilter = MutableStateFlow<String?>(null)
    val categoryFilter: StateFlow<String?> = _categoryFilter.asStateFlow()

    // Multiple categories filter (for budget navigation)
    private val _categoriesFilter = MutableStateFlow<List<String>?>(null)
    val categoriesFilter: StateFlow<List<String>?> = _categoriesFilter.asStateFlow()

    // True only when the multi-category filter came from a budget drill-down —
    // the "totals may differ" banner is about budgets, not the user's own picks (#786).
    private val _categoriesFromBudget = MutableStateFlow(false)
    val categoriesFromBudget: StateFlow<Boolean> = _categoriesFromBudget.asStateFlow()

    private val _typesFilter = MutableStateFlow<Set<TransactionTypeFilter>>(emptySet())
    val typesFilter: StateFlow<Set<TransactionTypeFilter>> = _typesFilter.asStateFlow()

    val transactionTypeFilter: StateFlow<TransactionTypeFilter> = _typesFilter.map { types ->
        when {
            types.isEmpty() || TransactionTypeFilter.ALL in types -> TransactionTypeFilter.ALL
            types.size == 1 -> types.first()
            else -> TransactionTypeFilter.ALL
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TransactionTypeFilter.ALL)

    private val _selectedProfileId = MutableStateFlow<Long?>(null)
    val selectedProfileId: StateFlow<Long?> = _selectedProfileId.asStateFlow()

    private val _ignoredAccountKeys = MutableStateFlow<Set<String>>(emptySet())
    private val _profileAccountKeys = MutableStateFlow<Map<Long, Set<String>>>(emptyMap())
    val profileAccountKeys: StateFlow<Map<Long, Set<String>>> = _profileAccountKeys.asStateFlow()

    // Account filter — null means "All accounts". Key is "bankName_accountLast4".
    private val _accountsFilter = MutableStateFlow<Set<String>?>(null)
    val accountsFilter: StateFlow<Set<String>?> = _accountsFilter.asStateFlow()

    val accountFilter: StateFlow<String?> = _accountsFilter.map {
        it?.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Tag filter — null means "All tags". Matches any transaction that carries any of the tags.
    private val _tagsFilter = MutableStateFlow<Set<String>?>(null)
    val tagsFilter: StateFlow<Set<String>?> = _tagsFilter.asStateFlow()

    val tagFilter: StateFlow<String?> = _tagsFilter.map {
        it?.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val availableTags: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Pickable account options for the account filter dropdown (alias-preferred labels, excluding ignored and hidden accounts).
    val accountOptions: StateFlow<List<AccountOption>> =
        combine(
            accountBalanceRepository.getAllLatestBalances(),
            _ignoredAccountKeys,
            trackingOnlyAccountsStore.keysFlow
        ) { balances, ignored, trackingOnly ->
            val visibleBalances = balances.filter { account ->
                val key = "${account.bankName}_${account.accountLast4}"
                key !in ignored && key !in trackingOnly
            }
            accountOptions(visibleBalances)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profiles: StateFlow<List<ProfileEntity>> = profileRepository.observeAllProfiles()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _sortOption = MutableStateFlow(SortOption.DATE_NEWEST)
    val sortOption: StateFlow<SortOption> = _sortOption.asStateFlow()

    private val _selectedCurrency = MutableStateFlow("INR") // Will be initialized from preferences
    val selectedCurrency: StateFlow<String> = _selectedCurrency.asStateFlow()

    private val _isUnifiedMode = MutableStateFlow(false)
    val isUnifiedMode: StateFlow<Boolean> = _isUnifiedMode.asStateFlow()

    // Map of transactionId -> converted amount in display currency (for unified mode)
    private val _convertedAmounts = MutableStateFlow<Map<Long, BigDecimal>>(emptyMap())
    val convertedAmounts: StateFlow<Map<Long, BigDecimal>> = _convertedAmounts.asStateFlow()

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

    private val _uiState = MutableStateFlow(TransactionsUiState())
    val uiState: StateFlow<TransactionsUiState> = _uiState.asStateFlow()
    
    private val _currencyGroupedTotals = MutableStateFlow(CurrencyGroupedTotals())
    val currencyGroupedTotals: StateFlow<CurrencyGroupedTotals> = _currencyGroupedTotals.asStateFlow()

    // Available currencies for the selected time period
    val availableCurrencies: StateFlow<List<String>> = combine(selectedPeriod, customDateRange, budgetCycleStartDay) { period, customRange, _ ->
        period to customRange
    }.flatMapLatest { (period, customRange) ->
        if (period == TimePeriod.ALL) {
            transactionRepository.getAllCurrencies()
        } else if (period == TimePeriod.CUSTOM && customRange != null) {
            val (startDate, endDate) = customRange
            val startDateTime = startDate.atStartOfDay()
            val endDateTime = endDate.atTime(23, 59, 59)
            transactionRepository.getCurrenciesForPeriod(startDateTime, endDateTime)
        } else if (period.followsBudgetCycle) {
            val (startDate, endDate) = getCycleRange(period)
            val startDateTime = startDate.atStartOfDay()
            val endDateTime = endDate.atTime(23, 59, 59)
            transactionRepository.getCurrenciesForPeriod(startDateTime, endDateTime)
        } else {
            val dateRange = getDateRangeForPeriod(period)
            if (dateRange != null) {
                val (startDate, endDate) = dateRange
                val startDateTime = startDate.atStartOfDay()
                val endDateTime = endDate.atTime(23, 59, 59)
                transactionRepository.getCurrenciesForPeriod(startDateTime, endDateTime)
            } else {
                transactionRepository.getAllCurrencies()
            }
        }
    }
        .combine(userPreferencesRepository.baseCurrency) { currencies, base ->
            currencies.sortedWith { a, b ->
                when {
                    a == base -> -1
                    b == base -> 1
                    else -> a.compareTo(b)
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Computed property for current selected currency totals
    val filteredTotals: StateFlow<FilteredTotals> = combine(
        _currencyGroupedTotals,
        _selectedCurrency,
        _isUnifiedMode
    ) { groupedTotals, currency, isUnified ->
        Triple(groupedTotals, currency, isUnified)
    }.mapLatest { (groupedTotals, currency, isUnified) ->
        resolveTotals(groupedTotals, currency, isUnified)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FilteredTotals()
    )

    /**
     * Collapses per-currency grouped totals into the figures for [currency]:
     * either that one currency's bucket, or — in unified mode — every bucket
     * converted into it. This is the ONLY way a single-figure total may be
     * produced from mixed currencies (hard constraint 2); shared by the list
     * totals and the selection totals so the two cards can never disagree on
     * the currency rules.
     */
    private suspend fun resolveTotals(
        groupedTotals: CurrencyGroupedTotals,
        currency: String,
        isUnified: Boolean
    ): FilteredTotals {
        // isNotEmpty, not size > 1: in unified mode even a single-currency set
        // needs converting when that one currency isn't the display currency —
        // a selection of only-USD rows under an INR display would otherwise
        // look up the empty INR bucket and show zeros.
        return if (isUnified && groupedTotals.totalsByCurrency.isNotEmpty()) {
            // Aggregate all currencies converted to display currency
            var income = BigDecimal.ZERO
            var expenses = BigDecimal.ZERO
            var credit = BigDecimal.ZERO
            var transfer = BigDecimal.ZERO
            var investment = BigDecimal.ZERO
            var count = 0
            for ((cur, totals) in groupedTotals.totalsByCurrency) {
                if (cur == currency) {
                    income += totals.income
                    expenses += totals.expenses
                    credit += totals.credit
                    transfer += totals.transfer
                    investment += totals.investment
                } else {
                    // Skip unconvertible currency pairs (add nothing) rather than
                    // counting face value (#670). The transactions still appear in
                    // the list, so `count` below stays complete.
                    income += currencyConversionService.convertAmountOrNull(totals.income, cur, currency) ?: BigDecimal.ZERO
                    expenses += currencyConversionService.convertAmountOrNull(totals.expenses, cur, currency) ?: BigDecimal.ZERO
                    credit += currencyConversionService.convertAmountOrNull(totals.credit, cur, currency) ?: BigDecimal.ZERO
                    transfer += currencyConversionService.convertAmountOrNull(totals.transfer, cur, currency) ?: BigDecimal.ZERO
                    investment += currencyConversionService.convertAmountOrNull(totals.investment, cur, currency) ?: BigDecimal.ZERO
                }
                count += totals.transactionCount
            }
            // Net = true cash flow (income − expenses). Credit-card spend,
            // transfers, and investments are *not* in the visible Expenses tile,
            // so subtracting them here produced a Net that didn't reconcile with
            // the user-visible math. Those channels live on the home Cash-Flow
            // card as deliberately separate categories.
            val netBalance = income - expenses
            FilteredTotals(income, expenses, credit, transfer, investment, netBalance, count)
        } else {
            val currencyTotals = groupedTotals.getTotalsForCurrency(currency)
            FilteredTotals(
                income = currencyTotals.income,
                expenses = currencyTotals.expenses,
                credit = currencyTotals.credit,
                transfer = currencyTotals.transfer,
                investment = currencyTotals.investment,
                netBalance = currencyTotals.netBalance,
                transactionCount = currencyTotals.transactionCount
            )
        }
    }

    private val _deletedTransaction = MutableStateFlow<TransactionEntity?>(null)
    val deletedTransaction: StateFlow<TransactionEntity?> = _deletedTransaction.asStateFlow()

    // ─── Bulk-edit selection (#369) ──────────────────────────────────────────
    //
    // Selection mode is implicit in [selectedIds.isNotEmpty()] — no separate flag.
    // Long-press in the list enters this mode and tap-toggles add/remove rows.
    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedIds: StateFlow<Set<Long>> = _selectedIds.asStateFlow()

    /**
     * Income / expense / credit totals of just the selected rows (#634),
     * resolved through [resolveTotals] so the selection card obeys exactly the
     * same currency rules as the list card — one currency at a time, or
     * converted in unified mode. Never a raw cross-currency sum.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val selectionTotals: StateFlow<FilteredTotals> = combine(
        _selectedIds,
        _uiState,
        _selectedCurrency,
        _isUnifiedMode,
        linkedSummaryMap
    ) { ids, state, currency, isUnified, linkMap ->
        val selected = state.transactions.filter { it.id in ids }
        resolveTotals(calculateCurrencyGroupedTotals(selected, linkMap), currency, isUnified)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FilteredTotals()
    )

    /** One-shot snackbar payload for a bulk action; cleared by the UI after showing. */
    data class BulkSnack(val message: UiText, val undo: (() -> Unit)? = null)
    private val _bulkSnack = MutableStateFlow<BulkSnack?>(null)
    val bulkSnack: StateFlow<BulkSnack?> = _bulkSnack.asStateFlow()
    fun consumeBulkSnack() { _bulkSnack.value = null }

    fun toggleSelection(id: Long) {
        _selectedIds.update { current ->
            if (current.contains(id)) current - id else current + id
        }
    }

    fun clearSelection() { _selectedIds.value = emptySet() }

    init {
        viewModelScope.launch {
            defaultPeriod.collect { def ->
                if (!hasAppliedInitialFilters && appliedNavigationParams == null) {
                    _selectedPeriod.value = def
                }
            }
        }
        viewModelScope.launch {
            defaultTypes.collect { def ->
                if (!hasAppliedInitialFilters && appliedNavigationParams == null) {
                    _typesFilter.value = def
                }
            }
        }
        viewModelScope.launch {
            defaultCategories.collect { def ->
                if (!hasAppliedInitialFilters && appliedNavigationParams == null && def.isNotEmpty()) {
                    _categoriesFilter.value = def.toList()
                }
            }
        }
        viewModelScope.launch {
            defaultAccounts.collect { def ->
                if (!hasAppliedInitialFilters && appliedNavigationParams == null && def.isNotEmpty()) {
                    _accountsFilter.value = def
                }
            }
        }
        viewModelScope.launch {
            defaultTags.collect { def ->
                if (!hasAppliedInitialFilters && appliedNavigationParams == null && def.isNotEmpty()) {
                    _tagsFilter.value = def
                }
            }
        }

        // Prune selected ids that fall out of the visible list (filter change,
        // search, delete from elsewhere). Otherwise a bulk op would silently
        // skip rows the user thinks they had selected.
        viewModelScope.launch {
            _uiState
                .map { it.transactions.mapTo(HashSet()) { tx -> tx.id } }
                .distinctUntilChanged()
                .collect { visible ->
                    _selectedIds.update { it intersect visible }
                }
        }
    }

    /**
     * Apply [newCategory] to every currently-selected transaction. Captures the
     * (id → previous-category) pairs first so the snackbar's Undo can restore
     * them; if a row had its category changed elsewhere in between, the undo
     * will overwrite that change too — acceptable for an explicit user action.
     */
    fun bulkUpdateCategory(newCategory: String) {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val previous = _uiState.value.transactions
                .filter { it.id in ids && !transactionRepository.isTransactionFrozen(it) }
                .associate { it.id to it.category }
            if (previous.isEmpty()) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            previous.keys.forEach { id ->
                transactionRepository.updateCategory(id, newCategory)
            }
            refreshWidgets()
            clearSelection()
            _bulkSnack.value = BulkSnack(
                message = UiText.Plural(R.plurals.txn_list_bulk_category_updated, previous.size, listOf(previous.size, UiText.category(newCategory))),
                undo = {
                    viewModelScope.launch {
                        previous.forEach { (id, oldCategory) ->
                            transactionRepository.updateCategory(id, oldCategory)
                        }
                        refreshWidgets()
                    }
                }
            )
        }
    }

    // ─── Self-transfer suggestions (#385) ───────────────────────────────────
    //
    // Cheap heuristic on the *visible* (filtered) transactions: pair each
    // EXPENSE with an INCOME row of the same currency + amount that landed on
    // a different account within ±10 minutes. No silent merge — the UI just
    // surfaces a "↔ Mark as transfer" chip on the expense row, and the user
    // confirms with one tap. Confirming flips both rows' transactionType to
    // TRANSFER (which already excludes them from Net), with Undo restoring
    // the originals.
    val suggestedTransferPartnerOf: StateFlow<Map<Long, Long>> = _uiState
        .map { state -> computeSelfTransferPairs(state.transactions) }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyMap()
        )


    /**
     * User-confirmed self-transfer: flip both rows to TRANSFER and populate
     * their `fromAccount` / `toAccount` so the detail screen can render the
     * "From → To" account flow (it falls back to `accountNumber` otherwise).
     * Undo restores the original `transactionType` + `fromAccount` /
     * `toAccount` for each row. A shared `transferPairId` makes each row one leg
     * of the transfer (see utils/TransferPairs.kt). Balances stay untouched: the
     * money moved when the two SMS arrived.
     */
    /**
     * Link the two currently-selected transactions as a transfer (#614) — the
     * manual counterpart to the auto-detected [suggestedTransferPartnerOf] chip,
     * for pairs the detector misses (transfer fees, gaps beyond the window, a
     * single-leg SMS the user pairs by hand). Requires exactly two selected rows,
     * one outgoing (expense) and one incoming (income); otherwise it surfaces a
     * hint. Reuses [markPairAsTransfer] so undo behaves identically.
     */
    fun bulkMarkAsTransfer() {
        val ids = _selectedIds.value.toList()
        if (ids.size != 2) {
            _bulkSnack.value = BulkSnack(UiText.Res(R.string.txn_list_bulk_transfer_need_two))
            return
        }
        val all = _uiState.value.transactions
        val a = all.firstOrNull { it.id == ids[0] } ?: return
        val b = all.firstOrNull { it.id == ids[1] } ?: return
        val hasExpense = listOf(a, b).any { it.transactionType == TransactionType.EXPENSE }
        val hasIncome = listOf(a, b).any { it.transactionType == TransactionType.INCOME }
        if (!(hasExpense && hasIncome)) {
            _bulkSnack.value = BulkSnack(UiText.Res(R.string.txn_list_bulk_transfer_need_pair))
            return
        }
        clearSelection()
        markPairAsTransfer(a.id, b.id)
    }

    fun markPairAsTransfer(aId: Long, bId: Long) {
        viewModelScope.launch {
            val all = _uiState.value.transactions
            val a = all.firstOrNull { it.id == aId } ?: return@launch
            val b = all.firstOrNull { it.id == bId } ?: return@launch
            if (transactionRepository.isTransactionFrozen(a) || transactionRepository.isTransactionFrozen(b)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }

            // Source of the money = the EXPENSE row's account.
            // Destination = the INCOME row's account.
            // A split bill (#346) is money others owe you, not a transfer. Read fresh.
            if (listOf(aId, bId).any { transactionRepository.getTransactionById(it)?.lentSharesTotal != null }) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.split_error_transfer))
                return@launch
            }

            val (expense, income) = if (a.transactionType == TransactionType.EXPENSE) a to b else b to a
            val fromAcct = expense.accountNumber
            val toAcct = income.accountNumber

            // Snapshot for Undo: type + the two account fields per row.
            data class Snapshot(val type: TransactionType, val fromAccount: String?, val toAccount: String?,
                val fromBankName: String?, val toBankName: String?, val transferPairId: String?)
            val originals = listOf(a, b).associate {
                it.id to Snapshot(it.transactionType, it.fromAccount, it.toAccount, it.fromBankName, it.toBankName, it.transferPairId)
            }

            val now = java.time.LocalDateTime.now()
            val pairId = java.util.UUID.randomUUID().toString()
            transactionRepository.updateTransaction(
                a.copy(
                    transactionType = TransactionType.TRANSFER,
                    fromAccount = fromAcct,
                    toAccount = toAcct,
                    fromBankName = expense.bankName,
                    toBankName = income.bankName,
                    transferPairId = pairId,
                    updatedAt = now
                )
            )
            transactionRepository.updateTransaction(
                b.copy(
                    transactionType = TransactionType.TRANSFER,
                    fromAccount = fromAcct,
                    toAccount = toAcct,
                    fromBankName = expense.bankName,
                    toBankName = income.bankName,
                    transferPairId = pairId,
                    updatedAt = now
                )
            )
            refreshWidgets()
            _bulkSnack.value = BulkSnack(
                message = UiText.Res(R.string.txn_list_bulk_marked_transfer),
                undo = {
                    viewModelScope.launch {
                        val current = _uiState.value.transactions
                        val nowUndo = java.time.LocalDateTime.now()
                        originals.forEach { (id, snapshot) ->
                            current.firstOrNull { it.id == id }?.let { row ->
                                transactionRepository.updateTransaction(
                                    row.copy(
                                        transactionType = snapshot.type,
                                        fromAccount = snapshot.fromAccount,
                                        toAccount = snapshot.toAccount,
                                        fromBankName = snapshot.fromBankName,
                                        toBankName = snapshot.toBankName,
                                        transferPairId = snapshot.transferPairId,
                                        updatedAt = nowUndo
                                    )
                                )
                            }
                        }
                        refreshWidgets()
                    }
                }
            )
        }
    }

    /**
     * Soft-delete every currently-selected transaction. Undo restores them all
     * via the same per-row undoDelete path the single-row flow uses.
     */
    fun bulkDelete() {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val snapshot = _uiState.value.transactions
                .filter { it.id in ids && !transactionRepository.isTransactionFrozen(it) }
            if (snapshot.isEmpty()) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_delete_msg))
                return@launch
            }
            deleteTransactionUseCase(snapshot)
            refreshWidgets()
            clearSelection()
            _bulkSnack.value = BulkSnack(
                message = UiText.Plural(R.plurals.txn_list_bulk_deleted, snapshot.size),
                undo = {
                    viewModelScope.launch {
                        // The snapshot predates the delete, and restore skips rows it
                        // sees as not deleted; it re-reads each row before restoring.
                        restoreTransactionUseCase(snapshot.map { it.copy(isDeleted = true) })
                        refreshWidgets()
                    }
                }
            )
        }
    }

    // ─── Bulk add-to-group (#506) ────────────────────────────────────────────
    //
    // All existing groups, for the bulk "Add to group" picker. A transaction
    // belongs to at most one group, so adding to a new group moves it off any
    // group it was already in — the undo below restores the prior membership.
    val groups: StateFlow<List<TransactionGroupEntity>> =
        transactionGroupRepository.getAllGroups()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Add every currently-selected transaction to the group [groupId]. Captures
     * each row's previous groupId first so Undo can restore the original
     * membership (re-linking to the old group, or unlinking if it had none).
     */
    fun bulkAddToGroup(groupId: Long, groupName: String) {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val previous = _uiState.value.transactions
                .filter { it.id in ids }
                .associate { it.id to it.groupId }
            previous.keys.forEach { id ->
                transactionGroupRepository.addTransactionToGroup(id, groupId)
            }
            clearSelection()
            _bulkSnack.value = BulkSnack(
                message = UiText.Plural(R.plurals.txn_list_bulk_added_to_group, previous.size, listOf(previous.size, groupName)),
                undo = { restoreGroupMembership(previous) }
            )
        }
    }

    /**
     * Create a new group named [name] and add every currently-selected
     * transaction to it. Undo restores the prior membership and deletes the
     * now-empty group that was just created.
     */
    fun bulkCreateGroupAndAdd(name: String, note: String? = null) {
        val ids = _selectedIds.value
        if (ids.isEmpty() || name.isBlank()) return
        viewModelScope.launch {
            val previous = _uiState.value.transactions
                .filter { it.id in ids }
                .associate { it.id to it.groupId }
            val groupId = transactionGroupRepository.createGroup(name, note)
            previous.keys.forEach { id ->
                transactionGroupRepository.addTransactionToGroup(id, groupId)
            }
            clearSelection()
            _bulkSnack.value = BulkSnack(
                message = UiText.Plural(R.plurals.txn_list_bulk_added_to_group, previous.size, listOf(previous.size, name.trim())),
                undo = {
                    viewModelScope.launch {
                        restoreGroupMembership(previous).join()
                        transactionGroupRepository.deleteGroup(groupId)
                    }
                }
            )
        }
    }

    private fun restoreGroupMembership(previous: Map<Long, Long?>) =
        viewModelScope.launch {
            previous.forEach { (id, oldGroupId) ->
                if (oldGroupId != null) {
                    transactionGroupRepository.addTransactionToGroup(id, oldGroupId)
                } else {
                    transactionGroupRepository.removeTransactionFromGroup(id)
                }
            }
        }

    // Track if initial filters have been applied to prevent resetting on back navigation
    private var hasAppliedInitialFilters = false

    // Track the navigation params that were initially applied, to detect actual navigation changes
    private var appliedNavigationParams: NavigationParams? = null

    // Track budget navigation params similarly
    private var appliedBudgetParams: BudgetParams? = null
    
    // Categories flow - will be used to map category names to colors
    val categories: StateFlow<Map<String, CategoryEntity>> = categoryRepository.getAllCategories()
        .map { categoryList ->
            categoryList.associateBy { it.name }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyMap()
        )
    
    // Available categories for the current period (before category filter is applied)
    // Used for the category filter chips row
    private val _availableCategories = MutableStateFlow<List<String>>(emptyList())
    val availableCategories: StateFlow<List<String>> = _availableCategories.asStateFlow()

    // SMS scan period for info banner
    val smsScanMonths: StateFlow<Int> = userPreferencesRepository.smsScanMonths
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 3
        )

    private val smsScanAllTime: StateFlow<Boolean> = userPreferencesRepository.smsScanAllTime
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    private val smsScanUseCustomDate: StateFlow<Boolean> = userPreferencesRepository.smsScanUseCustomDate
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    private val smsScanCustomDate: StateFlow<Long?> = userPreferencesRepository.smsScanCustomDate
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    fun isShowingLimitedData(): Boolean {
        if (smsScanAllTime.value) return false

        val currentPeriod = _selectedPeriod.value
        val scanStartDate = getSmsScanStartDate() ?: return false

        return when (currentPeriod) {
            TimePeriod.ALL -> true
            TimePeriod.CURRENT_FY, TimePeriod.LAST_FY -> {
                val dateRange = getDateRangeForPeriod(currentPeriod)
                if (dateRange != null) {
                    val (fyStart, _) = dateRange
                    fyStart.isBefore(scanStartDate)
                } else {
                    false
                }
            }
            TimePeriod.CUSTOM -> {
                val customRange = customDateRange.value
                if (customRange != null) {
                    val (startDate, _) = customRange
                    startDate.isBefore(scanStartDate)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    private fun getSmsScanStartDate(): LocalDate? {
        if (smsScanUseCustomDate.value) {
            return smsScanCustomDate.value?.let { millis ->
                java.time.Instant.ofEpochMilli(millis)
                    .atZone(java.time.ZoneId.systemDefault())
                    .toLocalDate()
            }
        }

        return LocalDate.now().minusMonths(smsScanMonths.value.toLong())
    }
    
    init {
        // Observe selected profile from preferences and cache profile account keys
        viewModelScope.launch {
            userPreferencesRepository.selectedProfileId.collect { profileId ->
                _selectedProfileId.value = profileId
            }
        }
        viewModelScope.launch {
            accountBalanceRepository.getAllLatestBalances().collect { balances ->
                _profileAccountKeys.value = buildProfileAccountKeys(balances)
            }
        }
        viewModelScope.launch {
            // An already-imported card purchase is stored under the *card's*
            // digits, so ignoring the account it draws on wouldn't hide it.
            // Expand the set once with each linked card's key and the plain
            // match below covers both (#826).
            combine(
                ignoredAccountsStore.keysFlow,
                cardRepository.getAllCards(),
                accountBalanceRepository.getAllLatestBalances()
            ) { ignored, cards, balances ->
                if (ignored.isEmpty()) return@combine ignored
                val accountKeys = balances.map {
                    IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4)
                }.toSet()
                ignored + cards.mapNotNull { card ->
                    val account = card.accountLast4 ?: return@mapNotNull null
                    if (IgnoredAccountsStore.keyFor(card.bankName, account) !in ignored) {
                        return@mapNotNull null
                    }
                    val cardKey = IgnoredAccountsStore.keyFor(card.bankName, card.cardLast4)
                    // A card's last four can collide with a real account's at
                    // the same bank. The stored digits are all the list has to
                    // match on, so adding the key would hide that account too —
                    // leave it, and lose only the card rows we can't separate.
                    if (cardKey in accountKeys && cardKey !in ignored) null else cardKey
                }
            }.collect { _ignoredAccountKeys.value = it }
        }
        viewModelScope.launch {
            availableTags.collect { tags ->
                val current = _tagsFilter.value
                if (current != null) {
                    val valid = current.filter { c -> tags.any { it.equals(c, ignoreCase = true) } }.toSet()
                    if (valid != current) {
                        _tagsFilter.value = if (valid.isEmpty()) null else valid
                    }
                }
            }
        }

        // Load unified mode preferences
        viewModelScope.launch {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            combine(
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency
            ) { unifiedMode, displayCurrency ->
                unifiedMode to displayCurrency
            }.collect { (unifiedMode, displayCurrency) ->
                _isUnifiedMode.value = unifiedMode
                if (unifiedMode) {
                    _selectedCurrency.value = displayCurrency
                } else {
                    _selectedCurrency.value = baseCurrency
                }
            }
        }

        // A converted amount only means anything in the currency it was built for. Rows
        // format it with the live selection, so drop the old map on a switch: until the
        // new one lands, a row with no entry shows its own amount and currency.
        _selectedCurrency.drop(1).onEach { _convertedAmounts.value = emptyMap() }.launchIn(viewModelScope)

        // Compute available categories from transactions filtered by period only (no category filter)
        // This drives the category chips row in the UI
        merge(
            selectedPeriod.map { "period" },
            budgetCycleStartDay.map { "cycle" },
            categoriesFilter.map { "categories" },
            _typesFilter.map { "types" },
            customDateRange.map { "customDate" }
        )
            .transformLatest { _ ->
                val period = selectedPeriod.value
                // A budget drill-down scopes the options to its categories; the user's
                // own ticks must not — an unticked category has to stay tickable (#786).
                val categories = categoriesFilter.value.takeIf { _categoriesFromBudget.value }
                // Always resolve a cycle range up-front; only the cycle-following
                // periods consume it, but keeping a real Pair avoids nullable
                // plumbing in the (non-suspend) filter helper.
                val cycleRange = if (period.followsBudgetCycle) {
                    getCycleRange(period)
                } else {
                    // Use a sentinel range — never read for other periods.
                    LocalDate.now() to LocalDate.now()
                }
                // Get all transactions without category filter applied
                getFilteredTransactions("", period, null, categories, _typesFilter.value, cycleRange)
                    .flatMapLatest { transactions ->
                        // Include split categories, not just each row's parent: a
                        // category that exists only inside a split is still one the
                        // user can filter on, and the auto-clear below must not
                        // discard it (#749). Observed, so a split edit refreshes the chips.
                        transactionRepository.observeAllSplits()
                            .map { allSplits ->
                                val ids = transactions.mapTo(HashSet()) { it.id }
                                val splits = allSplits.filter { it.transactionId in ids }
                                // Parents of present sub-categories are filterable too (#374),
                                // and the auto-clear below must not drop them.
                                val present = (transactions.map { it.category } + splits.map { it.category }).distinct()
                                val allCats = this@TransactionsViewModel.categories.value
                                val parentOf = allCats.values.toList().parentNameOf()
                                val activeTypes = _typesFilter.value
                                val compatibleDefined = allCats.values.filter { cat ->
                                    activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes || activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
                                }.map { it.name }
                                val compatiblePresent = (present + present.mapNotNull { parentOf[it] }).distinct().filter { catName ->
                                    if (activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes) true
                                    else isCategoryNameCompatibleWithType(catName, allCats, activeTypes.first()) || activeTypes.any { isCategoryNameCompatibleWithType(catName, allCats, it) }
                                }
                                (compatiblePresent + compatibleDefined).distinct().sorted()
                            }
                    }
                    .flowOn(Dispatchers.Default)
                    .collect { emit(it) }
            }
            .onEach { categories ->
                _availableCategories.value = categories
                // Auto-clear category filter if the selected category no longer exists in available categories
                val currentFilter = _categoryFilter.value
                if (currentFilter != null && currentFilter !in categories) {
                    _categoryFilter.value = null
                }
            }
            .launchIn(viewModelScope)

        trackingOnlyAccountsStore.keysFlow
            .onEach { trackingOnly ->
                val current = _accountsFilter.value
                if (current != null) {
                    val valid = current.filter { it !in trackingOnly }.toSet()
                    if (valid != current) {
                        _accountsFilter.value = if (valid.isEmpty()) null else valid
                    }
                }
            }
            .launchIn(viewModelScope)

        // Manually combine all flows using transformLatest
        merge(
            searchQuery.debounce(300).map { "search" },
            selectedPeriod.map { "period" },
            budgetCycleStartDay.map { "cycle" },
            categoryFilter.map { "category" },
            categoriesFilter.map { "categories" },
            _typesFilter.map { "typesFilter" },
            _selectedProfileId.map { "profileFilter" },
            _profileAccountKeys.map { "profileAccountKeys" },
            _ignoredAccountKeys.map { "ignoredAccounts" },
            trackingOnlyAccountsStore.keysFlow.map { "trackingOnlyAccounts" },
            _accountsFilter.map { "accountsFilter" },
            _tagsFilter.map { "tagsFilter" },
            selectedCurrency.map { "currency" },
            _isUnifiedMode.map { "unifiedMode" },
            sortOption.map { "sort" },
            customDateRange.map { "customDate" },
            transactionTagsMap.map { "tags" },
            categories.map { "categoryIndex" },
            merchantAliases.map { "aliases" },
            linkedSummaryMap.map { "links" }
        )
            .transformLatest { trigger ->
                // Get current values from all StateFlows
                val query = searchQuery.value
                val period = selectedPeriod.value
                val category = categoryFilter.value
                val categories = categoriesFilter.value
                val types = _typesFilter.value
                val sort = sortOption.value
                val isUnified = _isUnifiedMode.value

                val profileId = _selectedProfileId.value
                val accounts = _accountsFilter.value
                val tags = _tagsFilter.value

                // Resolve the cycle window up-front so the inner (non-suspend)
                // filter helper can reuse it for the cycle-following periods.
                // Other periods never read this — pass a sentinel pair to keep
                // the helper signature non-nullable.
                val cycleRange = if (period.followsBudgetCycle) {
                    getCycleRange(period)
                } else {
                    LocalDate.now() to LocalDate.now()
                }

                // Get filtered transactions (without currency filter first).
                // The list is computed off the main thread and published whole below;
                // transformLatest cancels a stale computation before starting the next.
                getFilteredTransactions(query, period, category, categories, types, cycleRange)
                    .map { allTransactions ->
                        // Apply profile, accounts, then tags filters
                        val profileFiltered = filterByProfile(allTransactions, profileId)
                        val accountFiltered = if (!accounts.isNullOrEmpty()) {
                            profileFiltered.filter { "${it.bankName}_${it.accountNumber}" in accounts }
                        } else {
                            profileFiltered
                        }
                        val transactions = if (!tags.isNullOrEmpty()) {
                            accountFiltered.filter { tx ->
                                transactionTagsMap.value[tx.id]
                                    ?.any { t -> tags.any { it.equals(t, ignoreCase = true) } } == true
                            }
                        } else {
                            accountFiltered
                        }
                        val sorted = if (isUnified) {
                            // Show all transactions regardless of currency
                            sortTransactions(transactions, sort)
                        } else {
                            // Calculate available currencies from ALL filtered transactions (before currency filtering)
                            val allAvailableCurrencies = CurrencyUtils.sortCurrencies(
                                transactions.map { it.currency }.distinct()
                            )

                            // Auto-select primary currency if current currency doesn't exist in available currencies
                            val currentCurrency = selectedCurrency.value
                            val finalCurrency =
                                if (allAvailableCurrencies.isNotEmpty() && !allAvailableCurrencies.contains(
                                        currentCurrency
                                    )
                                ) {
                                    // Auto-select: prefer baseCurrency from preferences, then first available
                                    val baseCurrency =
                                        userPreferencesRepository.baseCurrency.first()
                                    val newCurrency =
                                        if (allAvailableCurrencies.contains(baseCurrency)) {
                                            baseCurrency
                                        } else {
                                            allAvailableCurrencies.first()
                                        }
                                    // Off main now: never overwrite a choice made since this was read.
                                    _selectedCurrency.compareAndSet(currentCurrency, newCurrency)
                                    newCurrency
                                } else {
                                    currentCurrency
                                }

                            // Now filter by the selected currency (which may have just been auto-selected)
                            val currencyFilteredTransactions = transactions.filter {
                                it.currency.equals(finalCurrency, ignoreCase = true)
                            }

                            sortTransactions(currencyFilteredTransactions, sort)
                        }
                        ComputedList(
                            transactions = sorted,
                            grouped = groupTransactionsByDate(sorted),
                            // Calculate totals for filtered transactions
                            totals = calculateCurrencyGroupedTotals(sorted, linkedSummaryMap.value)
                        )
                    }
                    .flowOn(Dispatchers.Default)
                    .collect { emit(it) }
            }
            .onEach { computed ->
                _uiState.value = _uiState.value.copy(
                    transactions = computed.transactions,
                    groupedTransactions = computed.grouped,
                    isLoading = false
                )
                _currencyGroupedTotals.value = computed.totals

                // Auto-select primary currency if not already selected or if current currency no longer exists
                if (!_isUnifiedMode.value) {
                    val currentCurrency = selectedCurrency.value
                    if (!computed.totals.availableCurrencies.contains(currentCurrency) && computed.totals.hasAnyCurrency()) {
                        val baseCurrency = userPreferencesRepository.baseCurrency.first()
                        _selectedCurrency.value = computed.totals.getPrimaryCurrency(baseCurrency)
                    }
                    _convertedAmounts.value = emptyMap()
                } else {
                    // After publishing: conversion can wait on the network for rates, and the
                    // rows and grouped totals shouldn't. The map only means anything in the
                    // currency it was built for, so a switch meanwhile discards it.
                    val displayCurrency = _selectedCurrency.value
                    val converted = withContext(Dispatchers.Default) {
                        convertedAmountsFor(computed.transactions, displayCurrency)
                    }
                    if (_selectedCurrency.value == displayCurrency) {
                        _convertedAmounts.value = converted
                    }
                }
            }
            .launchIn(viewModelScope)
    }
    
    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updateCategory(transaction: TransactionEntity, newCategory: String, autoApplyToAll: Boolean = false) {
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            transactionRepository.removeSplits(transaction.id)
            if (autoApplyToAll) {
                val merchantKey = transaction.merchantName.lowercase().trim()
                merchantMappingRepository.setMapping(merchantKey, newCategory)
                transactionRepository.updateCategoryForMerchant(transaction.merchantName, newCategory)
            } else {
                transactionRepository.updateCategory(transaction.id, newCategory)
            }
            refreshWidgets()
        }
    }

    /** Converts [transaction] to TRANSFER directly without requiring a category. */
    fun updateTransactionTypeToTransfer(transaction: TransactionEntity) {
        if (transaction.transactionType == TransactionType.TRANSFER) return
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            transactionRepository.removeSplits(transaction.id)
            val updated = transaction.copy(
                transactionType = TransactionType.TRANSFER,
                budgetImpactType = null,
                budgetCategory = null,
                updatedAt = LocalDateTime.now()
            )
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = transaction, updated = updated)
            transactionRepository.stripMandatoryBudgetTags(listOf(transaction.id))
            refreshWidgets()
        }
    }

    /** Changes [transaction]'s type while keeping its existing category and/or splits intact. */
    fun updateTransactionTypePreservingCategoryOrSplits(
        transaction: TransactionEntity,
        newType: TransactionType
    ) {
        if (newType == transaction.transactionType) return
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            val updated = applyTypeCopy(transaction, newType, transaction.category)
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = transaction, updated = updated)
            val hasSplits = splitTransactionIds.value.contains(transaction.id)
            if (newType !in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                transactionRepository.stripMandatoryBudgetTags(listOf(transaction.id))
            } else if (!hasSplits) {
                transactionRepository.syncMandatoryCategoryTag(listOf(transaction.id), transaction.category)
            }
            refreshWidgets()
        }
    }

    /** Changes [transaction]'s type and assigns an explicitly selected [newCategory]. */
    fun updateTransactionTypeWithCategory(
        transaction: TransactionEntity,
        newType: TransactionType,
        newCategory: String,
        autoApplyToAll: Boolean = false
    ) {
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            transactionRepository.removeSplits(transaction.id)
            val updated = applyTypeCopy(transaction, newType, newCategory)
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = transaction, updated = updated)
            if (newType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                transactionRepository.syncMandatoryCategoryTag(listOf(transaction.id), newCategory)
            } else {
                transactionRepository.stripMandatoryBudgetTags(listOf(transaction.id))
            }

            if (autoApplyToAll && transaction.merchantName.isNotBlank()) {
                val visibleCategories = categoryRepository.getVisibleCategories().first()
                val targetCatEntity = visibleCategories.firstOrNull { it.name.equals(newCategory, ignoreCase = true) }
                if (targetCatEntity != null && targetCatEntity.isIncome == (newType == TransactionType.INCOME)) {
                    merchantMappingRepository.setMapping(transaction.merchantName.lowercase().trim(), newCategory)
                }
                val siblings = transactionRepository.getActiveTransactionsForMerchant(transaction.merchantName)
                    .filter { it.id != transaction.id && !transactionRepository.isTransactionFrozen(it) }
                for (sibling in siblings) {
                    transactionRepository.removeSplits(sibling.id)
                    val updatedSibling = applyTypeCopy(sibling, newType, newCategory)
                    transactionRepository.updateTransaction(updatedSibling)
                    accountBalanceRepository.applyTransactionBalanceShift(original = sibling, updated = updatedSibling)
                    if (newType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                        transactionRepository.syncMandatoryCategoryTag(listOf(sibling.id), newCategory)
                    } else {
                        transactionRepository.stripMandatoryBudgetTags(listOf(sibling.id))
                    }
                }
            }
            refreshWidgets()
        }
    }

    /** Changes [transaction]'s type and saves new [splits] valid for [newType]. */
    fun updateTransactionTypeWithSplits(
        transaction: TransactionEntity,
        newType: TransactionType,
        splits: List<com.pennywiseai.tracker.ui.components.SplitItem>,
        defaultCategory: String
    ) {
        if (splits.isEmpty()) {
            updateTransactionTypeWithCategory(transaction, newType, defaultCategory)
            return
        }
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            transactionRepository.removeSplits(transaction.id)
            val primaryCategory = splits.firstOrNull()?.category ?: defaultCategory
            val updated = applyTypeCopy(transaction, newType, primaryCategory)
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = transaction, updated = updated)
            val entities = splits.map {
                com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(
                    transactionId = transaction.id,
                    category = it.category,
                    amount = it.amount
                )
            }
            transactionRepository.saveSplits(transaction.id, entities)
            if (newType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                transactionRepository.syncMandatoryCategoryTag(listOf(transaction.id), primaryCategory)
            } else {
                transactionRepository.stripMandatoryBudgetTags(listOf(transaction.id))
            }
            refreshWidgets()
        }
    }

    private fun applyTypeCopy(
        source: TransactionEntity,
        newType: TransactionType,
        newCategory: String
    ): TransactionEntity = if (newType != TransactionType.INCOME) {
        source.copy(
            transactionType = newType,
            category = newCategory,
            budgetImpactType = null,
            budgetCategory = null,
            fromBankName = if (newType == TransactionType.TRANSFER) source.fromBankName else null,
            fromAccount = if (newType == TransactionType.TRANSFER) source.fromAccount else null,
            toBankName = if (newType == TransactionType.TRANSFER) source.toBankName else null,
            toAccount = if (newType == TransactionType.TRANSFER) source.toAccount else null,
            updatedAt = LocalDateTime.now()
        )
    } else {
        source.copy(
            transactionType = newType,
            category = newCategory,
            fromBankName = null,
            fromAccount = null,
            toBankName = null,
            toAccount = null,
            updatedAt = LocalDateTime.now()
        )
    }

    fun updateTransactionType(transaction: TransactionEntity, newType: TransactionType) {
        if (newType == transaction.transactionType) return
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_edit_msg))
                return@launch
            }
            val allCats = categoryRepository.getAllCategories().first()
            val existingCat = allCats.firstOrNull { it.name.equals(transaction.category, ignoreCase = true) }
            val isSupported = when (newType) {
                TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.CREDIT ->
                    if (existingCat != null) !existingCat.isIncome && !existingCat.isInvestment
                    else transaction.category !in listOf("Salary", "Income", "Interest", "Refund", "Reimbursement", "Rewards", "Mutual Funds", "Crypto", "Fixed Deposits", "Direct Stocks", "Sovereign Gold Bonds", "Corporate Bonds", "Real Estate", "F&O", "PPF/NSC/NPS")
                TransactionType.INCOME ->
                    if (existingCat != null) existingCat.isIncome
                    else transaction.category in listOf("Salary", "Income", "Interest", "Refund", "Reimbursement", "Rewards")
                TransactionType.INVESTMENT ->
                    if (existingCat != null) existingCat.isInvestment
                    else transaction.category in listOf("Investments", "Mutual Funds", "Crypto", "Fixed Deposits", "Direct Stocks", "Sovereign Gold Bonds", "Corporate Bonds", "Real Estate", "F&O", "PPF/NSC/NPS")
            }
            val defaultCat = when (newType) {
                TransactionType.INVESTMENT -> "Mutual Funds"
                TransactionType.INCOME -> "Income"
                TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.CREDIT -> "Others"
            }
            val finalCat = if (isSupported) transaction.category else defaultCat

            transactionRepository.removeSplits(transaction.id)
            val updated = if (newType != TransactionType.INCOME) {
                transaction.copy(
                    transactionType = newType,
                    category = finalCat,
                    budgetImpactType = null,
                    budgetCategory = null,
                    updatedAt = LocalDateTime.now()
                )
            } else {
                transaction.copy(
                    transactionType = newType,
                    category = finalCat,
                    updatedAt = LocalDateTime.now()
                )
            }
            transactionRepository.updateTransaction(updated)

            if (newType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                transactionRepository.syncMandatoryCategoryTag(listOf(transaction.id), finalCat)
            } else {
                transactionRepository.stripMandatoryBudgetTags(listOf(transaction.id))
            }
            refreshWidgets()
        }
    }

    fun selectPeriod(period: TimePeriod) {
        _selectedPeriod.value = period
    }
    
    fun setCategoryFilter(category: String) {
        _categoryFilter.value = category
    }
    
    fun clearCategoryFilter() {
        _categoryFilter.value = null
    }
    
    fun setTransactionTypeFilter(filter: TransactionTypeFilter) {
        if (filter == TransactionTypeFilter.ALL) {
            _typesFilter.value = emptySet()
            pruneIncompatibleCategories(emptySet())
        } else {
            val next = setOf(filter)
            _typesFilter.value = next
            pruneIncompatibleCategories(next)
        }
    }

    fun toggleType(type: TransactionTypeFilter) {
        val current = _typesFilter.value
        val next = if (type in current) current - type else current + type
        _typesFilter.value = next
        pruneIncompatibleCategories(next)
    }

    fun clearTypeFilter() {
        _typesFilter.value = emptySet()
        pruneIncompatibleCategories(emptySet())
    }

    fun setTypesFilter(types: Set<TransactionTypeFilter>) {
        _typesFilter.value = types
        pruneIncompatibleCategories(types)
    }

    private fun pruneIncompatibleCategories(activeTypes: Set<TransactionTypeFilter>) {
        if (activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes) return
        val currentCats = _categoriesFilter.value ?: _categoryFilter.value?.let { listOf(it) } ?: return
        viewModelScope.launch {
            val allCats = categoryRepository.getAllCategories().first()
            val compatibleCats = allCats.filter { cat ->
                activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
            }.map { it.name }.toSet()
            val pruned = currentCats.filter { it in compatibleCats || it.equals("Others", ignoreCase = true) }
            _categoriesFilter.value = if (pruned.isEmpty() || pruned.size == compatibleCats.size) null else pruned
            if (_categoryFilter.value != null && _categoryFilter.value !in compatibleCats && !_categoryFilter.value.equals("Others", ignoreCase = true)) {
                _categoryFilter.value = null
            }
        }
    }

    /** Sets the account filter; null clears it ("All accounts"). */
    fun setAccountFilter(accountKey: String?) {
        _accountsFilter.value = accountKey?.takeIf { it.isNotBlank() }?.let { setOf(it) }
    }

    fun toggleAccount(accountKey: String) {
        val current = _accountsFilter.value ?: emptySet()
        val next = if (accountKey in current) current - accountKey else current + accountKey
        _accountsFilter.value = if (next.isEmpty()) null else next
    }

    fun clearAccountFilter() {
        _accountsFilter.value = null
    }

    fun setAccountsFilter(accounts: Set<String>?) {
        _accountsFilter.value = accounts?.takeIf { it.isNotEmpty() }
    }

    /** Sets the tag filter; null clears it ("All tags"). */
    fun setTagFilter(tag: String?) {
        _tagsFilter.value = tag?.takeIf { it.isNotBlank() }?.let { setOf(it) }
    }

    fun toggleTag(tag: String) {
        val current = _tagsFilter.value ?: emptySet()
        val next = if (tag in current) current - tag else current + tag
        _tagsFilter.value = if (next.isEmpty()) null else next
    }

    fun clearTagFilter() {
        _tagsFilter.value = null
    }

    fun setTagsFilter(tags: Set<String>?) {
        _tagsFilter.value = tags?.takeIf { it.isNotEmpty() }
    }
    
    fun setSelectedProfile(profileId: Long?) {
        _selectedProfileId.value = profileId
        viewModelScope.launch {
            userPreferencesRepository.updateSelectedProfileId(profileId)
        }
    }

    fun setSortOption(option: SortOption) {
        _sortOption.value = option
    }

    fun selectCurrency(currency: String) {
        _selectedCurrency.value = currency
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
     * The "This Month" / "Last Month" range for the Transactions tab. Honours
     * the user's configured budget cycle start day (e.g. 25th → 24th) so the
     * transactions list, totals, and analytics agree on the same window — and
     * so the two chips stay tiled with no unreachable days between them.
     *
     * Only ever called for a period where [TimePeriod.followsBudgetCycle] is
     * true, so the non-null assertion cannot fire.
     */
    private suspend fun getCycleRange(period: TimePeriod): Pair<LocalDate, LocalDate> {
        val startDay = userPreferencesRepository.getBudgetCycleStartDay()
        return getCycleAwareDateRange(period, startDay)!!
    }

    fun deleteTransaction(transaction: TransactionEntity) {
        viewModelScope.launch {
            if (transactionRepository.isTransactionFrozen(transaction)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.freeze_period_blocked_delete_msg))
                return@launch
            }
            _deletedTransaction.value = transaction
            deleteTransactionUseCase(transaction)
            refreshWidgets()
        }
    }

    fun undoDelete() {
        _deletedTransaction.value?.let { transaction ->
            viewModelScope.launch {
                restoreTransactionUseCase(transaction)
                _deletedTransaction.value = null
                refreshWidgets()
            }
        }
    }

    fun undoDeleteTransaction(transaction: TransactionEntity) {
        viewModelScope.launch {
            restoreTransactionUseCase(transaction)
            refreshWidgets()
        }
    }
    
    fun clearDeletedTransaction() {
        _deletedTransaction.value = null
    }

    fun resetFilters() {
        hasAppliedInitialFilters = false
        appliedNavigationParams = null
        appliedBudgetParams = null
        clearCategoryFilter()
        clearCategoriesFilter()
        updateSearchQuery("")
        clearCustomDateRange()
        selectPeriod(defaultPeriod.value)
        setTypesFilter(defaultTypes.value)
        _categoriesFilter.value = defaultCategories.value.ifEmpty { null }?.toList()
        _accountsFilter.value = defaultAccounts.value.ifEmpty { null }
        _tagsFilter.value = defaultTags.value.ifEmpty { null }
        _selectedProfileId.value = null  // reset local state only; does not update the shared DataStore preference
        setSortOption(SortOption.DATE_NEWEST)
        if (!_isUnifiedMode.value) {
            viewModelScope.launch {
                _selectedCurrency.value = userPreferencesRepository.baseCurrency.first()
            }
        }
    }

    fun saveFiltersAsDefault() {
        viewModelScope.launch {
            if (_selectedPeriod.value != TimePeriod.CUSTOM) {
                userPreferencesRepository.updateDefaultPeriod(_selectedPeriod.value.name)
            }
            val typesToSave = if (_typesFilter.value.isEmpty() || TransactionTypeFilter.ALL in _typesFilter.value) {
                setOf("ALL")
            } else {
                _typesFilter.value.map { it.name }.toSet()
            }
            userPreferencesRepository.updateDefaultTransactionTypes(typesToSave)
            userPreferencesRepository.updateDefaultCategories((_categoriesFilter.value ?: emptyList()).toSet())
            userPreferencesRepository.updateDefaultAccounts(_accountsFilter.value ?: emptySet())
            userPreferencesRepository.updateDefaultTags(_tagsFilter.value ?: emptySet())
        }
    }
    
    /** Navigated type names (can be comma-separated), or emptySet (All) when absent or unknown. */
    private fun navigatedTypes(type: String?): Set<TransactionTypeFilter> {
        if (type.isNullOrBlank()) return emptySet()
        val parsed = type.split(",").mapNotNull { name ->
            TransactionTypeFilter.entries.firstOrNull { it.name == name.trim() && it.inTransactionsList }
        }.toSet()
        return if (TransactionTypeFilter.ALL in parsed) emptySet() else parsed
    }

    private fun decodeUrlParam(value: String): String {
        return if (value.contains("+") || value.contains("%")) {
            java.net.URLDecoder.decode(value, "UTF-8")
        } else value
    }

    fun applyInitialFilters(
        category: String?,
        merchant: String?,
        period: String?,
        currency: String?,
        startDateEpochDay: Long? = null,
        endDateEpochDay: Long? = null,
        account: String? = null,
        tag: String? = null,
        type: String? = null
    ) {
        if (!hasAppliedInitialFilters) {
            // Only apply filters once, when first navigating to the screen
            clearCategoryFilter()
            updateSearchQuery("")
            selectPeriod(defaultPeriod.value)
            setTypesFilter(navigatedTypes(type))
            setSortOption(SortOption.DATE_NEWEST)
            setAccountFilter(account)
            setTagFilter(tag)

            category?.let {
                val decoded = decodeUrlParam(it)
                setCategoryFilter(decoded)
            }

            merchant?.let {
                val decoded = decodeUrlParam(it)
                updateSearchQuery(decoded)
            }

            period?.let { periodName ->
                applyNavigatedPeriod(periodName, startDateEpochDay, endDateEpochDay)
            }

            // Only set currency if it's provided (from navigation)
            currency?.let { selectCurrency(it) }

            hasAppliedInitialFilters = true
        }
    }

    /**
     * Maps a navigated period name onto the period filter. A "CUSTOM" period
     * carries its date range as epoch days (analytics custom range drill-down);
     * without both dates it is ignored and the current period is kept.
     */
    private fun applyNavigatedPeriod(
        periodName: String,
        startDateEpochDay: Long?,
        endDateEpochDay: Long?
    ) {
        when (periodName) {
            "THIS_MONTH" -> selectPeriod(TimePeriod.THIS_MONTH)
            "LAST_MONTH" -> selectPeriod(TimePeriod.LAST_MONTH)
            "CURRENT_FY" -> selectPeriod(TimePeriod.CURRENT_FY)
            "LAST_FY" -> selectPeriod(TimePeriod.LAST_FY)
            "ALL" -> selectPeriod(TimePeriod.ALL)
            "CUSTOM" -> if (startDateEpochDay != null && endDateEpochDay != null) {
                setCustomDateRange(
                    LocalDate.ofEpochDay(startDateEpochDay),
                    LocalDate.ofEpochDay(endDateEpochDay)
                )
            }
        }
    }

    fun applyNavigationFilters(
        category: String?,
        merchant: String?,
        period: String?,
        currency: String?,
        startDateEpochDay: Long? = null,
        endDateEpochDay: Long? = null,
        account: String? = null,
        tag: String? = null,
        type: String? = null
    ) {
        // Create current params to compare
        val currentParams = NavigationParams(
            category, merchant, period, currency, startDateEpochDay, endDateEpochDay, account, tag, type
        )

        // Only apply navigation filters if:
        // 1. This is the first time (appliedNavigationParams is null)
        // 2. OR the navigation params have actually changed (new navigation, not returning from detail)
        if (appliedNavigationParams != null && appliedNavigationParams == currentParams) {
            // Same params, user is returning from detail screen - don't reset their filters
            return
        }

        // Store the current navigation params
        appliedNavigationParams = currentParams

        // Reset filters for new navigation
        clearCategoryFilter()
        updateSearchQuery("")
        selectPeriod(defaultPeriod.value)
        setTypesFilter(navigatedTypes(type))
        setSortOption(SortOption.DATE_NEWEST)
        setAccountFilter(account)
        setTagFilter(tag)

        category?.let {
            val decoded = decodeUrlParam(it)
            setCategoryFilter(decoded)
        }

        merchant?.let {
            val decoded = decodeUrlParam(it)
            updateSearchQuery(decoded)
        }

        period?.let { periodName ->
            applyNavigatedPeriod(periodName, startDateEpochDay, endDateEpochDay)
        }

        // Only set currency if it's provided (from navigation)
        currency?.let { selectCurrency(it) }
    }

    /**
     * Apply filters for budget transactions navigation.
     * This sets a custom date range, categories filter, and transaction type.
     */
    fun applyBudgetFilters(
        startDateEpochDay: Long,
        endDateEpochDay: Long,
        currency: String?,
        categories: String?,  // Comma-separated
        transactionType: String?
    ) {
        // Create current params to compare
        val currentParams = BudgetParams(startDateEpochDay, endDateEpochDay, currency, categories, transactionType)

        // Only apply budget filters if:
        // 1. This is the first time (appliedBudgetParams is null)
        // 2. OR the budget params have actually changed (new navigation, not returning from detail)
        if (appliedBudgetParams != null && appliedBudgetParams == currentParams) {
            // Same params, user is returning from detail screen - don't reset their filters
            return
        }

        // Store the current budget params
        appliedBudgetParams = currentParams

        // Clear existing filters first
        clearCategoryFilter()
        updateSearchQuery("")
        setSortOption(SortOption.DATE_NEWEST)

        // Set custom date range
        setCustomDateRange(
            LocalDate.ofEpochDay(startDateEpochDay),
            LocalDate.ofEpochDay(endDateEpochDay)
        )

        // Set currency
        currency?.let { selectCurrency(it) }

        // Set transaction type filter
        transactionType?.let {
            try {
                val filter = TransactionTypeFilter.valueOf(it)
                setTransactionTypeFilter(filter)
            } catch (e: IllegalArgumentException) {
                // Ignore invalid transaction type
            }
        }

        // Set multiple categories filter
        categories?.let { cats ->
            val categoryList = cats.split(",").map { cat ->
                decodeUrlParam(cat)
            }.filter { it.isNotBlank() }

            if (categoryList.isNotEmpty()) {
                _categoriesFilter.value = categoryList
                _categoriesFromBudget.value = true
            }
        }
    }

    /**
     * Clears the multiple categories filter.
     */
    fun clearCategoriesFilter() {
        _categoryFilter.value = null
        _categoriesFilter.value = null
        _categoriesFromBudget.value = false
    }

    /**
     * Toggle a category in the multi-select filter.
     */
    fun toggleCategory(category: String) {
        val current = _categoriesFilter.value ?: _categoryFilter.value?.let { listOf(it) } ?: emptyList()
        val next = if (category in current) current - category else current + category
        _categoryFilter.value = null
        _categoriesFromBudget.value = false
        _categoriesFilter.value = if (next.isEmpty()) null else next
    }

    fun toggleCategory(category: String, available: List<String>) {
        toggleCategory(category)
    }

    /** Converted amounts for transactions in foreign currencies (unified mode). */
    private suspend fun convertedAmountsFor(
        transactions: List<TransactionEntity>,
        displayCurrency: String
    ): Map<Long, BigDecimal> {
        val converted = mutableMapOf<Long, BigDecimal>()
        for (tx in transactions) {
            if (!tx.currency.equals(displayCurrency, ignoreCase = true)) {
                // Omit unconvertible rows from the map; the row then shows
                // its native amount + currency instead of a mislabeled
                // face-value figure in the display currency (#670).
                currencyConversionService.convertAmountOrNull(
                    tx.amount, tx.currency, displayCurrency
                )?.let { converted[tx.id] = it }
            }
        }
        return converted
    }

    private fun filterByProfile(
        transactions: List<TransactionEntity>,
        profileId: Long?
    ): List<TransactionEntity> {
        // Ignored accounts drop out first, and independently of the profile
        // filter — that one returns early for "All profiles" and falls back to
        // Personal for an unattributed transaction, so it can't carry the
        // exclusion (#826).
        val ignored = _ignoredAccountKeys.value
        val tracked = if (ignored.isEmpty()) transactions else transactions.filterNot { tx ->
            IgnoredAccountsStore.isIgnored(ignored, tx.bankName, tx.accountNumber)
        }
        return filterTransactionsByProfile(tracked, profileId, _profileAccountKeys.value)
    }

    private fun getFilteredTransactions(
        searchQuery: String,
        period: TimePeriod,
        category: String?,
        categories: List<String>?,
        typesFilter: Set<TransactionTypeFilter>,
        cycleRange: Pair<LocalDate, LocalDate>
    ): Flow<List<TransactionEntity>> {
        val effectiveCategories = (categories?.takeIf { it.isNotEmpty() } ?: category?.let { listOf(it) })
            ?.let { this.categories.value.values.toList().expandWithChildren(it) }
        val range = periodRange(period, cycleRange)
        val baseFlow = if (range == null) {
            transactionRepository.getAllTransactions()
        } else {
            val (rangeStart, rangeEnd) = range
            val (queryStart, queryEnd) = dateQueryWindow(rangeStart, rangeEnd)
            transactionRepository.getTransactionsBetweenDates(queryStart, queryEnd).map { transactions ->
                transactions.filter { it.dateTime in rangeStart..rangeEnd }
            }
        }

        val categoriesFilteredFlow = if (effectiveCategories != null) {
            baseFlow.flatMapLatest { transactions ->
                transactionRepository.observeAllSplits()
                    .map { allSplits ->
                        val splitsByTxId = allSplits.groupBy { it.transactionId }
                        transactions.filter { tx ->
                            tx.category in effectiveCategories ||
                                splitsByTxId[tx.id]?.any { it.category in effectiveCategories } == true
                        }
                    }
            }
        } else {
            baseFlow
        }
        
        // Apply transaction type filter
        val allowedTypes = if (typesFilter.isEmpty() || TransactionTypeFilter.ALL in typesFilter) null
        else typesFilter.flatMap { it.transactionTypes ?: emptySet() }.toSet()

        val typeFilteredFlow = categoriesFilteredFlow.map { transactions ->
            if (allowedTypes == null) transactions else transactions.filter { it.transactionType in allowedTypes }
        }
        
        // Apply search filter
        return if (searchQuery.isBlank()) {
            typeFilteredFlow
        } else {
            typeFilteredFlow.map { transactions ->
                transactions.filter { transaction ->
                    // Check merchant name and description
                    val matchesMerchant = transaction.merchantName.contains(searchQuery, ignoreCase = true)
                    val matchesDescription = transaction.description?.contains(searchQuery, ignoreCase = true) == true
                    val matchesReference = transaction.reference?.contains(searchQuery, ignoreCase = true) == true

                    // Check user-set tags
                    val matchesTag = transactionTagsMap.value[transaction.id]
                        ?.any { it.contains(searchQuery, ignoreCase = true) } == true

                    // Check the merchant's user-set display alias (#691)
                    val matchesAlias = merchantAliases.value[transaction.merchantName]
                        ?.contains(searchQuery, ignoreCase = true) == true

                    // Check SMS body (full text search)
                    val matchesSmsBody = transaction.smsBody?.contains(searchQuery, ignoreCase = true) == true
                    
                    // Check if search query matches amount
                    val matchesAmount = try {
                        // Remove commas and spaces from search query for number parsing
                        val cleanedQuery = searchQuery.replace(",", "").replace(" ", "").trim()
                        
                        // Check if it's a valid number and matches the amount
                        if (cleanedQuery.isNotEmpty() && cleanedQuery.all { it.isDigit() || it == '.' }) {
                            val amountString = transaction.amount.toPlainString()
                            // Support both exact and partial matches
                            amountString.contains(cleanedQuery) || 
                            // Also match formatted amount (e.g., "1,000" matches "1000")
                            amountString.replace(",", "").contains(cleanedQuery)
                        } else {
                            false
                        }
                    } catch (e: Exception) {
                        false
                    }
                    
                    matchesMerchant || matchesDescription || matchesReference || matchesTag || matchesAlias || matchesSmsBody || matchesAmount
                }
            }
        }
    }

    private fun getFilteredTransactions(
        searchQuery: String,
        period: TimePeriod,
        category: String?,
        categories: List<String>?,
        typeFilter: TransactionTypeFilter,
        cycleRange: Pair<LocalDate, LocalDate>
    ): Flow<List<TransactionEntity>> =
        getFilteredTransactions(
            searchQuery,
            period,
            category,
            categories,
            if (typeFilter == TransactionTypeFilter.ALL) emptySet() else setOf(typeFilter),
            cycleRange
        )
    
    /** The inclusive date-time range [period] covers, or null when it covers all history. */
    private fun periodRange(
        period: TimePeriod,
        cycleRange: Pair<LocalDate, LocalDate>
    ): Pair<LocalDateTime, LocalDateTime>? {
        val dates = when (period) {
            TimePeriod.ALL -> null
            TimePeriod.CUSTOM -> customDateRange.value ?: run {
                // Guard against invalid state: CUSTOM period must have a date range
                // This should never happen due to clearCustomDateRange() logic, but be defensive
                android.util.Log.e("TransactionsViewModel",
                    "CUSTOM period selected but no date range set - falling back to THIS_MONTH")
                // Auto-correct the invalid state
                _selectedPeriod.value = TimePeriod.THIS_MONTH
                cycleRange
            }
            TimePeriod.THIS_MONTH, TimePeriod.LAST_MONTH -> cycleRange
            else -> getDateRangeForPeriod(period)
        } ?: return null
        return dates.first.atStartOfDay() to dates.second.atTime(23, 59, 59)
    }

    private fun sortTransactions(transactions: List<TransactionEntity>, sortOption: SortOption): List<TransactionEntity> {
        return when (sortOption) {
            SortOption.DATE_NEWEST -> transactions.sortedByDescending { it.dateTime }
            SortOption.DATE_OLDEST -> transactions.sortedBy { it.dateTime }
            SortOption.AMOUNT_HIGHEST -> transactions.sortedByDescending { it.amount }
            SortOption.AMOUNT_LOWEST -> transactions.sortedBy { it.amount }
            SortOption.MERCHANT_AZ -> transactions.sortedBy { it.merchantName.lowercase() }
            SortOption.MERCHANT_ZA -> transactions.sortedByDescending { it.merchantName.lowercase() }
        }
    }
    
    private fun groupTransactionsByDate(
        transactions: List<TransactionEntity>
    ): Map<DateGroup, List<TransactionEntity>> {
        val today = LocalDate.now()
        val yesterday = today.minusDays(1)
        val weekStart = today.minusWeeks(1)
        
        return transactions.groupBy { transaction ->
            val transactionDate = transaction.dateTime.toLocalDate()
            when {
                transactionDate == today -> DateGroup.TODAY
                transactionDate == yesterday -> DateGroup.YESTERDAY
                transactionDate > weekStart -> DateGroup.THIS_WEEK
                else -> DateGroup.EARLIER
            }
        }
    }
    
    fun getReportUrl(transaction: TransactionEntity): String {
        return SmsReportUrlBuilder.buildUrl(context, transaction.smsBody, transaction.smsSender)
    }
    
}

internal fun calculateCurrencyGroupedTotals(
    transactions: List<TransactionEntity>,
    linkedSummaryMap: Map<Long, LinkedTransactionSummary> = emptyMap()
): CurrencyGroupedTotals {
    // Loan disbursements/repayments and analytics-excluded transactions still
    // appear in the list (it's the full ledger) but must not count toward the
    // period's Income/Expense/etc. totals — loans are tracked in the Loans
    // feature, and excluded txns are opted out of every spend figure by the
    // user. Matches the Home/Analytics convention (HomeViewModel#1142).
    val nonLoanTransactions = transactions.forTotals()
    val transactionsByCurrency = nonLoanTransactions.groupBy { it.currency }

    val totalsByCurrency = transactionsByCurrency.mapValues { (currency, currencyTransactions) ->
        // A "Refund" (INCOME + DEDUCT_SPENT) is the reversal of a previous
        // expense, so it shrinks "Expenses" (floored at zero) and does not
        // appear in "Income". "Extra budget" (ADD_TO_LIMIT) is real money in
        // and stays in income — same treatment as HomeViewModel.
        val refundTotal = currencyTransactions
            .filter {
                it.transactionType == TransactionType.INCOME &&
                    it.budgetImpactType == BudgetImpactType.DEDUCT_SPENT
            }
            .sumOf { linkedSummaryMap[it.id]?.netIncome(it.amount) ?: it.amount }

        val baseIncome = currencyTransactions
            .filter {
                it.transactionType == TransactionType.INCOME &&
                    it.budgetImpactType != BudgetImpactType.DEDUCT_SPENT
            }
            .sumOf { linkedSummaryMap[it.id]?.netIncome(it.amount) ?: it.amount }

        var rawExpenses = BigDecimal.ZERO
        var reimbursementEarnings = BigDecimal.ZERO

        currencyTransactions
            .filter { it.transactionType == TransactionType.EXPENSE }
            .forEach { tx ->
                val summary = linkedSummaryMap[tx.id]
                val net = summary?.netExpense(tx.amount) ?: tx.amount
                if (net < BigDecimal.ZERO) {
                    reimbursementEarnings += (summary?.reimbursementEarnings(tx.amount) ?: -net)
                } else {
                    rawExpenses += net
                }
            }

        val expenses = (rawExpenses - refundTotal).coerceAtLeast(BigDecimal.ZERO)

        var rawCredit = BigDecimal.ZERO
        currencyTransactions
            .filter { it.transactionType == TransactionType.CREDIT }
            .forEach { tx ->
                val summary = linkedSummaryMap[tx.id]
                val net = summary?.netExpense(tx.amount) ?: tx.amount
                if (net < BigDecimal.ZERO) {
                    reimbursementEarnings += (summary?.reimbursementEarnings(tx.amount) ?: -net)
                } else {
                    rawCredit += net
                }
            }

        val income = baseIncome + reimbursementEarnings

        val transfer = currencyTransactions
            .filter { it.transactionType == TransactionType.TRANSFER }
            // ponytail: a pair across currencies counts in each currency, so it
            // shows twice in a unified total; dedupe before grouping if that matters.
            .countingTransferPairsOnce { it }
            .sumOf { it.amount }

        val investment = currencyTransactions
            .filter { it.transactionType == TransactionType.INVESTMENT }
            .sumOf { it.amount }

        CurrencyTotals(
            currency = currency,
            income = income,
            expenses = expenses,
            credit = rawCredit,
            transfer = transfer,
            investment = investment,
            transactionCount = currencyTransactions.size
        )
    }

    // Note: availableCurrencies are now provided by the separate availableCurrencies StateFlow
    // We'll keep the old behavior for compatibility but the UI should use availableCurrencies property
    // Use standard currency sorting (INR first, then alphabetical)
    val filteredAvailableCurrencies = CurrencyUtils.sortCurrencies(
        totalsByCurrency.keys.toList()
    )

    return CurrencyGroupedTotals(
        totalsByCurrency = totalsByCurrency,
        availableCurrencies = filteredAvailableCurrencies,
        transactionCount = nonLoanTransactions.size
    )
}

data class TransactionsUiState(
    val transactions: List<TransactionEntity> = emptyList(),
    val groupedTransactions: Map<DateGroup, List<TransactionEntity>> = emptyMap(),
    val isLoading: Boolean = true
)

/** One finished computation of the list, published to the UI state in one go. */
private class ComputedList(
    val transactions: List<TransactionEntity>,
    val grouped: Map<DateGroup, List<TransactionEntity>>,
    val totals: CurrencyGroupedTotals
)

data class FilterParams(
    val query: String,
    val period: TimePeriod,
    val category: String?,
    val typeFilter: TransactionTypeFilter
)

enum class DateGroup(@StringRes val labelRes: Int) {
    TODAY(R.string.txn_list_group_today),
    YESTERDAY(R.string.txn_list_group_yesterday),
    THIS_WEEK(R.string.txn_list_group_this_week),
    EARLIER(R.string.txn_list_group_earlier)
}

enum class SortOption(@StringRes val labelRes: Int) {
    DATE_NEWEST(R.string.txn_list_sort_newest),
    DATE_OLDEST(R.string.txn_list_sort_oldest),
    AMOUNT_HIGHEST(R.string.txn_list_sort_amount_highest),
    AMOUNT_LOWEST(R.string.txn_list_sort_amount_lowest),
    MERCHANT_AZ(R.string.txn_list_sort_merchant_az),
    MERCHANT_ZA(R.string.txn_list_sort_merchant_za)
}

data class FilteredTotals(
    val income: BigDecimal = BigDecimal.ZERO,
    val expenses: BigDecimal = BigDecimal.ZERO,
    val credit: BigDecimal = BigDecimal.ZERO,
    val transfer: BigDecimal = BigDecimal.ZERO,
    val investment: BigDecimal = BigDecimal.ZERO,
    val netBalance: BigDecimal = BigDecimal.ZERO,
    val transactionCount: Int = 0
)

/**
 * Tracks the navigation parameters that were applied.
 * Used to detect if navigation params have actually changed vs
 * just returning from a detail screen with the same params.
 */
private data class NavigationParams(
    val category: String?,
    val merchant: String?,
    val period: String?,
    val currency: String?,
    val startDateEpochDay: Long? = null,
    val endDateEpochDay: Long? = null,
    val account: String? = null,
    val tag: String? = null,
    val type: String? = null
)

/**
 * Tracks the budget navigation parameters that were applied.
 * Used to detect if budget params have actually changed vs
 * just returning from a detail screen with the same params.
 */
private data class BudgetParams(
    val startDateEpochDay: Long,
    val endDateEpochDay: Long,
    val currency: String?,
    val categories: String?,
    val transactionType: String?
)

/**
 * The window to ask SQL for so that it returns every row between [start] and [end].
 * date_time is compared as text, and the converter reads more forms than it writes:
 * "2026-11-01 08:30:15" and "2026-11-01T00:00" both sort before a "2026-11-01T00:00:00"
 * bound, though neither is before that moment, and "2026-10-31 24:00:00" reads as
 * November 1 yet carries the previous date. So the lower bound clears all of the previous
 * date in every form, and the caller filters the parsed values to the exact boundary.
 */
internal fun dateQueryWindow(start: LocalDateTime, end: LocalDateTime): Pair<LocalDateTime, LocalDateTime> =
    start.minusDays(2) to end.plusDays(1)

/**
 * Self-transfer suggestion heuristic (#385): pair each EXPENSE with an INCOME row
 * of the same currency + amount that landed on a *different* account within the
 * match window, so the UI can surface a "↔ Mark as transfer" chip (the user
 * confirms — no silent merge). Pure so it can be unit-tested directly.
 *
 * Account identity is null when unknown. A transfer moves between two accounts,
 * so a pair is rejected only when BOTH legs are on the same *known* account;
 * account-less manual rows (no accountNumber) are still allowed to pair — without
 * this they'd all share one key and never pair (#611).
 */
internal fun computeSelfTransferPairs(
    txns: List<TransactionEntity>,
    matchWindowMinutes: Long = 60L
): Map<Long, Long> {
    if (txns.size < 2) return emptyMap()
    val acctOf: (TransactionEntity) -> String? = { tx ->
        tx.accountNumber?.takeIf { it.isNotBlank() }
            ?.let { "${tx.bankName.orEmpty()}|$it" }
    }

    // Bucket INCOME rows by (currency, amount) for O(1) lookup per EXPENSE.
    val incomesByKey = HashMap<Pair<String, BigDecimal>, MutableList<TransactionEntity>>()
    for (tx in txns) {
        if (tx.transactionType == TransactionType.INCOME) {
            incomesByKey.getOrPut(tx.currency to tx.amount) { mutableListOf() }.add(tx)
        }
    }
    if (incomesByKey.isEmpty()) return emptyMap()

    val pair = HashMap<Long, Long>(txns.size / 8)
    val claimedIncome = HashSet<Long>()
    for (expense in txns) {
        if (expense.transactionType != TransactionType.EXPENSE) continue
        val candidates = incomesByKey[expense.currency to expense.amount] ?: continue
        // Closest in time within the window, not on the same known account, not
        // already claimed by another expense.
        val expenseAcct = acctOf(expense)
        val match = candidates
            .asSequence()
            .filter { it.id !in claimedIncome }
            .filter { income ->
                val incomeAcct = acctOf(income)
                incomeAcct == null || expenseAcct == null || incomeAcct != expenseAcct
            }
            .filter {
                java.time.Duration.between(expense.dateTime, it.dateTime)
                    .toMinutes().let { d -> kotlin.math.abs(d) <= matchWindowMinutes }
            }
            .minByOrNull {
                kotlin.math.abs(
                    java.time.Duration.between(expense.dateTime, it.dateTime).toMinutes()
                )
            }
            ?: continue
        pair[expense.id] = match.id
        pair[match.id] = expense.id
        claimedIncome.add(match.id)
    }
    return pair
}