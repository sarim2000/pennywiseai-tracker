package com.pennywiseai.tracker.presentation.transactions

import androidx.annotation.StringRes
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.expandWithChildren
import com.pennywiseai.tracker.data.database.entity.parentNameOf
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.BudgetScopeName
import com.pennywiseai.tracker.domain.model.BudgetScopes
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.RestoreTransactionUseCase
import com.pennywiseai.tracker.presentation.common.AccountOption
import com.pennywiseai.tracker.presentation.common.CurrencyGroupedTotals
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.accountOptions
import com.pennywiseai.tracker.presentation.common.filterTrackedTransactionsByAccount
import com.pennywiseai.tracker.presentation.common.getCycleAwareDateRange
import com.pennywiseai.tracker.presentation.common.withoutAccounts
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.dateQueryWindow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class TransactionsViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val tagRepository: TagRepository,
    private val merchantAliasRepository: MerchantAliasRepository,
    private val userPreferencesRepository: com.pennywiseai.tracker.data.preferences.UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: com.pennywiseai.tracker.data.repository.CardRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val profileRepository: ProfileRepository,
    private val transactionGroupRepository: TransactionGroupRepository,
    private val deleteTransactionUseCase: DeleteTransactionUseCase,
    private val restoreTransactionUseCase: RestoreTransactionUseCase,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    // Where the list is filtered, sorted and converted off the main thread.
    @com.pennywiseai.tracker.core.DefaultDispatcher private val defaultDispatcher: kotlinx.coroutines.CoroutineDispatcher
) : ViewModel() {

    // Keep home-screen widgets in sync with edits made here (delete/undo,
    // bulk category changes, transfer marking).
    private fun refreshWidgets() =
        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** Split counts by transaction id, so a split row in Others isn't labelled "Needs a category". */
    val splitCounts: StateFlow<Map<Long, Int>> = flow { emitAll(transactionRepository.observeSplitCounts()) }
        .flowOn(defaultDispatcher)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    // transactionId -> tag names, kept in sync for in-memory tag search.
    private val transactionTagsMap: StateFlow<Map<Long, List<String>>> =
        tagRepository.observeTransactionTagNames()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // raw merchant name -> user-set display alias (#583), so a merchant's alias
    // is searchable too, not just its raw name (#691).
    private val merchantAliases: StateFlow<Map<String, String>> =
        merchantAliasRepository.getAllAliases()
            .map { list -> list.associate { it.merchantName to it.alias } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private class ShownPeriod(val period: TimePeriod, val range: Pair<Long, Long>?, val picked: Boolean)

    /** The period that was showing when Android closed the app. Null on a list just opened. */
    private var periodBeforeRestart: ShownPeriod? = savedStateHandle.get<TimePeriod>("selectedPeriod")?.let {
        ShownPeriod(it, savedStateHandle["customDateRange"], savedStateHandle["periodPicked"] ?: false)
    }

    private val _selectedPeriod = MutableStateFlow(periodBeforeRestart?.period ?: TimePeriod.THIS_MONTH)
    val selectedPeriod: StateFlow<TimePeriod> = _selectedPeriod.asStateFlow()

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

    // Set by a budget line's drill-down: (its category, the sub-categories it leaves out). See leaveOutOf.
    private val leftOut = MutableStateFlow<Pair<String, Set<String>>?>(null)

    private val _transactionTypeFilter = MutableStateFlow(TransactionTypeFilter.ALL)
    val transactionTypeFilter: StateFlow<TransactionTypeFilter> = _transactionTypeFilter.asStateFlow()

    private val _selectedProfileId = MutableStateFlow<Long?>(null)
    val selectedProfileId: StateFlow<Long?> = _selectedProfileId.asStateFlow()

    // Set by a chat figure's link: the list stays on that figure's profile (see pinProfile).
    private var profilePinned = false

    private val _ignoredAccountKeys = MutableStateFlow<Set<String>>(emptySet())
    private val _profileAccountKeys = MutableStateFlow<Map<Long, Set<String>>>(emptyMap())
    val profileAccountKeys: StateFlow<Map<Long, Set<String>>> = _profileAccountKeys.asStateFlow()

    // Each linked card's key to its account's, so the account filter keeps the card's purchases.
    private val _cardAccounts = MutableStateFlow<Map<String, String>>(emptyMap())

    // Account filter — null means "All accounts". Key is "bankName_accountLast4".
    private val _accountFilter = MutableStateFlow<String?>(null)
    val accountFilter: StateFlow<String?> = _accountFilter.asStateFlow()

    /** Accounts whose rows aren't shown. Only an Insights figure sets them together with [accountFilter]. */
    private val _leftOutAccounts = MutableStateFlow<Set<String>>(emptySet())
    val leftOutAccounts: StateFlow<Set<String>> = _leftOutAccounts.asStateFlow()

    // Set by a limited budget's drill-down: the rows it counts, matched as the budget matches them.
    private val budgetScope = MutableStateFlow<BudgetScope?>(null)
    private var budgetScopeSet = false
    private val budgetScopes: StateFlow<BudgetScopes?> = budgetScope
        .flatMapLatest { scope ->
            if (scope == null) flowOf(null) else combine(
                cardRepository.getAllCards(),
                accountBalanceRepository.getAllLatestBalances(),
                ignoredAccountsStore.keysFlow,
                profileRepository.observeAllProfiles(),
                ::BudgetScopes
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val budgetScopeName: StateFlow<BudgetScopeName?> = combine(budgetScope, budgetScopes) { scope, scopes ->
        scope?.let { scopes?.name(it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Tag filter — null means "All tags". Matches any transaction that carries the tag.
    private val _tagFilter = MutableStateFlow<String?>(null)
    val tagFilter: StateFlow<String?> = _tagFilter.asStateFlow()

    // A second required tag, only ever set by an Analytics drill-down; there is no picker for it.
    private val _alsoTagFilter = MutableStateFlow<String?>(null)
    val alsoTagFilter: StateFlow<String?> = _alsoTagFilter.asStateFlow()

    val availableTags: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Pickable account options for the account filter dropdown (alias-preferred labels).
    val accountOptions: StateFlow<List<AccountOption>> =
        accountBalanceRepository.getAllLatestBalances()
            .map { accountOptions(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profiles: StateFlow<List<ProfileEntity>> = profileRepository.observeAllProfiles()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _sortOption = MutableStateFlow(SortOption.DATE_NEWEST)
    val sortOption: StateFlow<SortOption> = _sortOption.asStateFlow()

    private val _selectedCurrency = MutableStateFlow("INR") // Will be initialized from preferences
    val selectedCurrency: StateFlow<String> = _selectedCurrency.asStateFlow()

    private val _isUnifiedMode = MutableStateFlow(false)
    val isUnifiedMode: StateFlow<Boolean> = _isUnifiedMode.asStateFlow()

    private data class CurrencyPin(val currency: String, val unified: Boolean)

    // Keep the currency and mode the source figure used.
    private val pinnedCurrency = MutableStateFlow<CurrencyPin?>(null)

    // Set by a drill-down into a figure in one category, which lists it even where it has no rows.
    private var pinnedCategory: String? = null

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

    private val _today = MutableStateFlow(LocalDate.now())
    val today: StateFlow<LocalDate> = _today.asStateFlow()

    fun refreshDate() {
        _today.value = LocalDate.now()
    }

    // What the screen asks to list, read either way: as a flow to load it, and as state to
    // check rows against it (see awaitCurrent). The budget cycle is left out; it is a setting.
    private val periodRequests = combine(_selectedPeriod, _customDateRangeEpochDays, _today, ::PeriodRequest)
    private fun periodRequest() = PeriodRequest(_selectedPeriod.value, _customDateRangeEpochDays.value, _today.value)

    private val periodWindows = combine(periodRequests, userPreferencesRepository.budgetCycleStartDay) { request, cycleStartDay ->
        val customRange = request.customRangeEpochDays?.let { (start, end) -> LocalDate.ofEpochDay(start) to LocalDate.ofEpochDay(end) }
        PeriodWindow(request, periodDates(request.period, customRange, cycleStartDay, request.today))
    }.distinctUntilChanged()

    // Both the list and the category chips use the same live result. Search, sort, and
    // other in-memory filters should never make Room materialize the period again.
    private val periodData = periodWindows
        .flatMapLatest { (request, dates) ->
            val rows = if (dates == null) {
                transactionRepository.getAllTransactions()
            } else {
                val start = dates.first.atStartOfDay()
                val end = dates.second.atTime(23, 59, 59)
                val (queryStart, queryEnd) = dateQueryWindow(start, end)
                transactionRepository.getTransactionsBetweenDates(queryStart, queryEnd).map { rows ->
                    // The query window is deliberately wider, see dateQueryWindow.
                    rows.filter { it.dateTime in start..end }
                }
            }
            // Filters can change while Room loads the new period. Do not apply them to
            // the old period or clear a category that may exist in the next result.
            flow {
                emit(null)
                emitAll(rows.map { request to it })
            }
        }
        .combine(transactionRepository.observeSplitsForActiveTransactions().distinctUntilChanged()) { loaded, splits ->
            loaded?.let { (request, rows) -> PeriodData(request, rows, splits) }
        }
        .flowOn(defaultDispatcher)
        .shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    /**
     * Waits until these rows are for the period selected now; newer rows cancel the wait. A
     * navigation sets the period with a currency or category, and those can reach a consumer
     * before the period's null marker does: matched against the old period's rows, the
     * currency would fall back and the category would clear. The selection is read from its
     * state, so it is never behind them. Waiting rather than dropping the rows matters when
     * the period changes and changes back before the flow sees it: no new rows follow then.
     */
    private suspend fun PeriodData.awaitCurrent(): PeriodData = also { periodRequests.first { it == request } }

    private val _uiState = MutableStateFlow(TransactionsUiState())
    val uiState: StateFlow<TransactionsUiState> = _uiState.asStateFlow()

    private val _currencyGroupedTotals = MutableStateFlow(CurrencyGroupedTotals())

    // Available currencies for the selected time period
    val availableCurrencies: StateFlow<List<String>> = periodWindows
        .map { it.dates }
        .distinctUntilChanged()
        .flatMapLatest { range ->
            range?.let { (startDate, endDate) ->
                transactionRepository.getCurrenciesForPeriod(startDate.atStartOfDay(), endDate.atTime(23, 59, 59))
            } ?: transactionRepository.getAllCurrencies()
        }
        .combine(userPreferencesRepository.baseCurrency) { currencies, base ->
            currencies.sortedWith(compareBy<String> { it != base }.thenBy { it })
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

    private suspend fun resolveTotals(
        groupedTotals: CurrencyGroupedTotals,
        currency: String,
        isUnified: Boolean
    ): FilteredTotals = resolveFilteredTotals(groupedTotals, currency, isUnified) { amount, from, to ->
        currencyConversionService.convertAmountOrNull(amount, from, to)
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
        _isUnifiedMode
    ) { ids, state, currency, isUnified ->
        val selected = state.transactions.filter { it.id in ids }
        Triple(state.splitShares.forTotals(selected), currency, isUnified)
    }.mapLatest { (selected, currency, isUnified) ->
        resolveTotals(calculateCurrencyGroupedTotals(selected), currency, isUnified)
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

    /** Select every row the current search/filters show, e.g. to bulk-delete all search hits. */
    fun selectAllVisible() { _selectedIds.value = _uiState.value.transactions.mapTo(HashSet()) { it.id } }

    init {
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
                .filter { it.id in ids }
                .associate { it.id to it.category }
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
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyMap()
        )

    /*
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

            // Source of the money = the EXPENSE row's account.
            // Destination = the INCOME row's account.
            // A split bill (#346) is money others owe you, not a transfer. Read fresh: the list
            // may not show a change written just now, and the Undo snapshot comes from these too.
            val fresh = listOf(a, b).associate { it.id to (transactionRepository.getTransactionById(it.id) ?: it) }
            if (fresh.values.any { it.lentSharesTotal != null }) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.split_error_transfer))
                return@launch
            }

            val (expense, income) = if (a.transactionType == TransactionType.EXPENSE) a to b else b to a

            // Snapshot for Undo: type + the two account fields per row, and the reimbursement
            // (#1389) that becoming a transfer clears.
            data class Snapshot(val type: TransactionType, val fromAccount: String?, val toAccount: String?,
                val fromBankName: String?, val toBankName: String?, val transferPairId: String?,
                val reimbursementStatus: ReimbursementStatus?, val reimbursedById: Long?)
            val originals = fresh.values.associate {
                it.id to Snapshot(it.transactionType, it.fromAccount, it.toAccount, it.fromBankName, it.toBankName, it.transferPairId,
                    it.reimbursementStatus, it.reimbursedById)
            }

            // Money back (#1525) would be dropped, and Undo restores only the rows: unlink first.
            if (!transactionRepository.markAsTransferPair(expense, income)) {
                _bulkSnack.value = BulkSnack(UiText.Res(R.string.money_back_error_unlink_first))
                return@launch
            }
            refreshWidgets()
            _bulkSnack.value = BulkSnack(
                message = UiText.Res(R.string.txn_list_bulk_marked_transfer),
                undo = {
                    viewModelScope.launch {
                        val nowUndo = java.time.LocalDateTime.now()
                        originals.forEach { (id, snapshot) ->
                            // By id, not from the list: a type filter (Expense) hides the row once it's a transfer.
                            transactionRepository.getTransactionById(id)?.let { row ->
                                transactionRepository.restoreTransaction(
                                    row.copy(
                                        transactionType = snapshot.type,
                                        fromAccount = snapshot.fromAccount,
                                        toAccount = snapshot.toAccount,
                                        fromBankName = snapshot.fromBankName,
                                        toBankName = snapshot.toBankName,
                                        transferPairId = snapshot.transferPairId,
                                        updatedAt = nowUndo
                                    ),
                                    snapshot.reimbursementStatus,
                                    snapshot.reimbursedById,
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
     * through the same restore use case the single-row undo uses.
     */
    fun bulkDelete() {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val snapshot = _uiState.value.transactions.filter { it.id in ids }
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
    // Category names by recent use, most first — the picker's "Most used" (#1058).
    val mostUsedCategories: StateFlow<List<String>> = transactionRepository.observeRecentCategoryUsage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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

    init {
        // Observe selected profile from preferences and cache profile account keys
        viewModelScope.launch {
            userPreferencesRepository.selectedProfileId.collect { profileId ->
                // A list pinned to a figure's profile keeps it while Home switches (pinProfile).
                if (!profilePinned) _selectedProfileId.value = profileId
            }
        }
        viewModelScope.launch {
            accountBalanceRepository.profileAccountKeys().collect { _profileAccountKeys.value = it }
        }
        viewModelScope.launch {
            // Expand the set once and the plain match below covers both (#826).
            combine(
                ignoredAccountsStore.keysFlow,
                cardRepository.getAllCards(),
                accountBalanceRepository.getAllLatestBalances(),
                IgnoredAccountsStore.Companion::withLinkedCards,
            ).collect { _ignoredAccountKeys.value = it }
        }
        viewModelScope.launch {
            combine(
                cardRepository.getAllCards(),
                accountBalanceRepository.getAllLatestBalances(),
                IgnoredAccountsStore.Companion::linkedCardAccounts,
            ).collect { _cardAccounts.value = it }
        }
        viewModelScope.launch {
            availableTags.collect { tags ->
                setTags(_tagFilter.value, _alsoTagFilter.value) { name -> tags.any { it.equals(name, ignoreCase = true) } }
            }
        }

        // Load unified mode preferences
        viewModelScope.launch {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            combine(
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency,
                pinnedCurrency
            ) { unifiedMode, displayCurrency, pinned ->
                Triple(unifiedMode, displayCurrency, pinned)
            }.collect { (unifiedMode, displayCurrency, pinned) ->
                _isUnifiedMode.value = pinned?.unified ?: unifiedMode
                _selectedCurrency.value = when {
                    pinned != null -> pinned.currency
                    unifiedMode -> displayCurrency
                    else -> baseCurrency
                }
            }
        }

        // A converted amount only means anything in the currency it was built for. Rows
        // format it with the live selection, so drop the old map on a switch: until the
        // new one lands, a row with no entry shows its own amount and currency.
        _selectedCurrency.drop(1).onEach { _convertedAmounts.value = emptyMap() }.launchIn(viewModelScope)

        // Compute available categories from transactions filtered by period only (no category filter)
        // This drives the category chips row in the UI
        combine(periodData, categoriesFilter, categoriesFromBudget, categories, leftOut) { data, _, _, _, _ -> data }
            .mapLatest { loaded ->
                val (request, transactions, splits) = loaded?.awaitCurrent() ?: return@mapLatest null
                // A budget drill-down scopes the options to its categories; the user's
                // own ticks must not — an unticked category has to stay tickable (#786).
                val definitions = categories.value.values.toList()
                val selectedCategories = categoriesFilter.value.takeIf { categoriesFromBudget.value }
                val budgetCategories = listedCategories(null, selectedCategories, definitions, leftOut.value)
                val rows = budgetCategories?.let { filterByCategories(transactions, it, splits) } ?: transactions
                request to filterableCategories(rows, splits, definitions.parentNameOf())
            }
            .filterNotNull()
            .flowOn(defaultDispatcher)
            .onEach { (request, categories) ->
                _availableCategories.value = categories
                // Auto-clear category filter if the selected category no longer exists in available categories.
                // Not on a pinned list: a review's category that fell to zero is empty, not every other category.
                // Nor when the period changed since: the category may exist in its rows (see awaitCurrent).
                val currentFilter = _categoryFilter.value
                if (currentFilter != null && currentFilter !in categories && pinnedCurrency.value == null &&
                    currentFilter != pinnedCategory && request == periodRequest()
                ) {
                    clearCategoryFilter()
                }
            }
            .launchIn(viewModelScope)

        val filterChanges = merge(
            searchQuery.debounce(300).map { Unit },
            categoryFilter.map { Unit },
            categoriesFilter.map { Unit },
            leftOut.map { Unit },
            transactionTypeFilter.map { Unit },
            _selectedProfileId.map { Unit },
            _profileAccountKeys.map { Unit },
            _ignoredAccountKeys.map { Unit },
            _cardAccounts.map { Unit },
            _accountFilter.map { Unit },
            _leftOutAccounts.map { Unit },
            budgetScope.map { Unit },
            budgetScopes.map { Unit },
            tagFilter.map { Unit },
            alsoTagFilter.map { Unit },
            selectedCurrency.map { Unit },
            _isUnifiedMode.map { Unit },
            sortOption.map { Unit },
            transactionTagsMap.map { Unit },
            categories.map { Unit },
            merchantAliases.map { Unit },
            snapshotFlow { AmountPrivacy.hidden }.map { Unit }
        )
        combine(periodData, filterChanges) { data, _ -> data }
            .mapLatest { loaded ->
                val data = loaded?.awaitCurrent() ?: return@mapLatest null
                // Get current values from all StateFlows
                val query = searchQuery.value
                val category = categoryFilter.value
                val categories = categoriesFilter.value
                val typeFilter = transactionTypeFilter.value
                val sort = sortOption.value
                val isUnified = _isUnifiedMode.value
                val requestedCurrency = selectedCurrency.value

                val profileId = _selectedProfileId.value
                val accountKey = _accountFilter.value
                val leftOut = _leftOutAccounts.value
                // Not until the accounts are read: every account's rows would show first.
                val inBudget = budgetScope.value?.let { (budgetScopes.value ?: return@mapLatest null).matcher(it) }
                val tag = _tagFilter.value
                val alsoTag = _alsoTagFilter.value

                val (allTransactions, splitShares, allRefunds) = filterPeriod(data, query, category, categories, typeFilter)
                // Apply profile, account, then tag filters
                fun scoped(rows: List<TransactionEntity>) = filterByTag(
                    withoutAccounts(
                        filterTrackedTransactionsByAccount(
                            inBudget?.let(rows::filter) ?: rows,
                            accountKey,
                            profileId,
                            _ignoredAccountKeys.value,
                            _profileAccountKeys.value,
                            _cardAccounts.value
                        ),
                        leftOut,
                        _cardAccounts.value
                    ) { it },
                    tag,
                    transactionTagsMap.value,
                    alsoTag
                )
                val transactions = scoped(allTransactions)
                val refunds = scoped(allRefunds)
                // The one currency listed, or null in unified mode (every currency).
                var listCurrency: String? = null
                val sorted = if (isUnified) {
                    // Show all transactions regardless of currency
                    sortTransactions(transactions, sort, splitShares.amountOf())
                } else {
                    // Calculate available currencies from ALL filtered transactions (before currency filtering)
                    val allAvailableCurrencies = CurrencyUtils.sortCurrencies(
                        transactions.map { it.currency }.distinct()
                    )

                    // Auto-select primary currency if current currency doesn't exist in available currencies
                    val finalCurrency =
                        if (allAvailableCurrencies.isNotEmpty() && !allAvailableCurrencies.contains(
                                requestedCurrency
                            ) && !isPinned(requestedCurrency)
                        ) {
                            // Auto-select: prefer baseCurrency from preferences, then first available
                            val baseCurrency =
                                userPreferencesRepository.baseCurrency.first()
                            if (allAvailableCurrencies.contains(baseCurrency)) {
                                baseCurrency
                            } else {
                                allAvailableCurrencies.first()
                            }
                        } else {
                            requestedCurrency
                        }

                    listCurrency = finalCurrency
                    // Now filter by the selected currency (which may have just been auto-selected)
                    val currencyFilteredTransactions = transactions.filter {
                        it.currency.equals(finalCurrency, ignoreCase = true)
                    }

                    sortTransactions(currencyFilteredTransactions, sort, splitShares.amountOf())
                }
                ComputedList(
                    transactions = sorted,
                    // Calculate totals for filtered transactions
                    totals = calculateCurrencyGroupedTotals(
                        splitShares.forTotals(sorted),
                        netRefunds = splitShares.forTotals(
                            refunds.filter { listCurrency == null || it.currency.equals(listCurrency, ignoreCase = true) }
                        ),
                        viewedAccountKey = accountKey?.takeIf { it.isNotBlank() },
                    ),
                    splitShares = splitShares,
                    request = data.request,
                    requestedCurrency = requestedCurrency,
                    listCurrency = listCurrency,
                )
            }
            .filterNotNull()
            .flowOn(defaultDispatcher)
            .onEach { computed ->
                // Apply the fallback on the same dispatcher as period and currency selection.
                // An old computation may finish after navigation or another currency pick.
                val listCurrency = computed.listCurrency
                if (listCurrency != null && !_isUnifiedMode.value && computed.request == periodRequest() &&
                    !isPinned(computed.requestedCurrency)
                ) {
                    _selectedCurrency.compareAndSet(computed.requestedCurrency, listCurrency)
                }
                _uiState.value = _uiState.value.copy(
                    transactions = computed.transactions,
                    splitShares = computed.splitShares,
                    isLoading = false
                )
                _currencyGroupedTotals.value = computed.totals

                if (!_isUnifiedMode.value) {
                    _convertedAmounts.value = emptyMap()
                } else {
                    // After publishing: conversion can wait on the network for rates, and the
                    // rows and grouped totals shouldn't. The map only means anything in the
                    // currency it was built for, so a switch meanwhile discards it.
                    val displayCurrency = _selectedCurrency.value
                    val converted = withContext(defaultDispatcher) {
                        convertedAmountsFor(computed.transactions, displayCurrency, computed.splitShares)
                    }
                    if (_selectedCurrency.value == displayCurrency) {
                        _convertedAmounts.value = converted
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    // The period became All Time because a search began, not because the user picked it.
    private var searchWidened = false

    // The user chose the period from its menu, This Month included: a search then keeps to it.
    private var periodPicked: Boolean
        get() = savedStateHandle["periodPicked"] ?: false
        set(value) { savedStateHandle["periodPicked"] = value }

    /** The period menu's pick. */
    fun pickPeriod(period: TimePeriod) {
        selectPeriod(period)
        periodPicked = true
    }

    /**
     * Text typed in the search field. The untouched list shows this month, and a search held to it
     * says "No results" for an older payment, so starting one there looks through every month and
     * clearing it brings the month back. A period the user or a drill-down chose stays.
     */
    fun search(query: String) {
        if (query.isNotBlank() && _searchQuery.value.isBlank() &&
            _selectedPeriod.value == TimePeriod.THIS_MONTH && !periodPicked && appliedNavigationParams == null
        ) {
            selectPeriod(TimePeriod.ALL)
            searchWidened = true
            // The search isn't kept through a restart, so neither is the period it widened to.
            savedStateHandle["selectedPeriod"] = TimePeriod.THIS_MONTH
        } else if (query.isBlank() && searchWidened) {
            selectPeriod(TimePeriod.THIS_MONTH)
        }
        updateSearchQuery(query)
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updateCategory(transaction: TransactionEntity, newCategory: String) {
        if (transaction.category == newCategory) return
        viewModelScope.launch {
            transactionRepository.updateCategory(transaction.id, newCategory)
        }
    }

    fun selectPeriod(period: TimePeriod) {
        // A relative period resolves against today, which may have moved since the last resume.
        refreshDate()
        searchWidened = false
        periodPicked = false
        setPeriod(period)
    }

    private fun setPeriod(period: TimePeriod) {
        savedStateHandle["selectedPeriod"] = period
        _selectedPeriod.value = period
    }

    // Either drops a budget line's leftOut: it belongs to the filter it came with (see leaveOutOf).
    fun setCategoryFilter(category: String) {
        leftOut.value = null
        _categoryFilter.value = category
    }

    fun clearCategoryFilter() {
        leftOut.value = null
        _categoryFilter.value = null
    }

    fun setTransactionTypeFilter(filter: TransactionTypeFilter) {
        _transactionTypeFilter.value = filter
    }

    /** Sets the account filter; null clears it ("All accounts"). */
    fun setAccountFilter(accountKey: String?) {
        _leftOutAccounts.value = emptySet()
        _accountFilter.value = accountKey
    }

    /** Unpicks the account but keeps the left-out ones, which have their own chip. */
    fun removePickedAccount() {
        _accountFilter.value = null
    }

    /** Leaves the account out, or brings it back. Replaces a single-account pick. */
    fun toggleLeftOutAccount(accountKey: String) {
        _accountFilter.value = null
        _leftOutAccounts.update { if (accountKey in it) it - accountKey else it + accountKey }
    }

    /** Lists only the rows a budget limited to [scope] counts. As with [pinProfile], only the first call counts. */
    fun limitToBudget(scope: BudgetScope) {
        if (budgetScopeSet) return
        budgetScopeSet = true
        budgetScope.value = scope
    }

    fun clearBudgetScope() {
        budgetScope.value = null
    }

    /** Sets the tag filter; null clears it ("All tags"). */
    fun setTagFilter(tag: String?) {
        _tagFilter.value = tag?.takeIf { it.isNotBlank() }
        _alsoTagFilter.value = null
    }

    /** Removes the first tag chip; the second tag, if any, becomes the filter. */
    fun removeTagFilter() = setTags(null, _alsoTagFilter.value)

    /** The one place the two tag fields are written together: [normalizeTags] keeps them in agreement. */
    private fun setTags(first: String?, also: String?, exists: (String) -> Boolean = { true }) {
        val (f, a) = normalizeTags(first, also, exists)
        _tagFilter.value = f
        _alsoTagFilter.value = a
    }

    /** Removes the second tag chip, leaving the first. */
    fun removeAlsoTagFilter() {
        _alsoTagFilter.value = null
    }

    fun clearTagFilter() {
        _alsoTagFilter.value = null
        _tagFilter.value = null
    }

    fun setSelectedProfile(profileId: Long?) {
        _selectedProfileId.value = profileId
        viewModelScope.launch {
            userPreferencesRepository.updateSelectedProfileId(profileId)
        }
    }

    /** All profiles, here only: like [resetFilters], Home's saved selection is left alone. */
    fun clearProfileFilter() {
        _selectedProfileId.value = null
    }

    fun setSortOption(option: SortOption) {
        _sortOption.value = option
    }

    fun selectCurrency(currency: String) {
        _selectedCurrency.value = currency
    }

    /**
     * Keeps the source figure's [currency] and [unified] mode regardless of preferences.
     * The screen calls this on every return to it, so only the first call counts: a later
     * one must not undo a currency the user has since chosen. The guard lives here rather
     * than in saved UI state because a ViewModel rebuilt after process death needs the pin back.
     */
    fun pinCurrency(currency: String, unified: Boolean = false) {
        if (!pinnedCurrency.compareAndSet(null, CurrencyPin(currency, unified))) return
        _isUnifiedMode.value = unified
        _selectedCurrency.value = currency
    }

    /**
     * Keeps the [category] filter on even when the period has no rows in it, so the list behind
     * an Analytics figure in that category is empty rather than every other category. Unlike
     * [pinCurrency] it leaves unified mode alone. Only the first call counts, and a category
     * the user picks later can still fall away.
     */
    fun pinCategory(category: String) {
        if (pinnedCategory == null) pinnedCategory = category
    }

    /**
     * Lists only [profileId]'s rows (null for all profiles), the profile a chat figure was
     * worked out in, whatever profile Home selects meanwhile. The saved selection isn't
     * touched. As with [pinCurrency], only the first call counts: the screen calls this on
     * every return, and must not undo a profile the user has since picked here.
     */
    fun pinProfile(profileId: Long?) {
        if (profilePinned) return
        profilePinned = true
        _selectedProfileId.value = profileId
    }

    /**
     * A transaction's "More from"/"More in" list, opened from a row in [profileId]: with one
     * profile selected it lists that row's profile instead, so the row and its history aren't
     * filtered out; with every profile selected it stays on all. Pinned like [pinProfile].
     */
    fun keepRowProfile(profileId: Long) {
        if (profilePinned) return
        profilePinned = true
        viewModelScope.launch {
            if (userPreferencesRepository.selectedProfileId.first() != null) _selectedProfileId.value = profileId
        }
    }

    /**
     * While the list filters on [category] alone, leaves out [names]: a budget line's list,
     * [names] being the budget's other category lines. Only those that are sub-categories of
     * [category] change anything, as a sub-category with its own line doesn't count toward its
     * parent's (#1425). Call it after the category filter is set: setting, changing or
     * removing the category filter drops it, so it can't come back on a later filter.
     */
    fun leaveOutOf(category: String, names: Collection<String>) {
        leftOut.value = names.toSet().takeIf { it.isNotEmpty() }?.let { category to it }
    }

    /**
     * A pinned list stays on its currency even with no rows there, so it never shows another
     * currency under the card it opened from. A currency the user picked later can still fall back.
     */
    private fun isPinned(currency: String) = currency == pinnedCurrency.value?.currency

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
        searchWidened = false
        setPeriod(TimePeriod.CUSTOM)
    }

    /**
     * Clears the custom date range and resets to THIS_MONTH period.
     * Always safe to call - ensures we never have CUSTOM period with null dates.
     */
    fun clearCustomDateRange() {
        savedStateHandle["customDateRange"] = null
        // Always reset to a valid period to prevent CUSTOM with null dates
        if (_selectedPeriod.value == TimePeriod.CUSTOM) {
            refreshDate()
            setPeriod(TimePeriod.THIS_MONTH)
        }
    }

    fun deleteTransaction(transaction: TransactionEntity) {
        viewModelScope.launch {
            _deletedTransaction.value = transaction
            deleteTransactionUseCase(transaction)
            refreshWidgets()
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
        selectPeriod(TimePeriod.THIS_MONTH)
        setTransactionTypeFilter(TransactionTypeFilter.ALL)
        setAccountFilter(null)
        clearBudgetScope()
        clearTagFilter()
        _selectedProfileId.value = null  // reset local state only; does not update the shared DataStore preference
        setSortOption(SortOption.DATE_NEWEST)
        if (pinnedCurrency.value != null) {
            // The preference collector restores the normal view, unified or not.
            pinnedCurrency.value = null
        } else if (!_isUnifiedMode.value) {
            viewModelScope.launch {
                _selectedCurrency.value = userPreferencesRepository.baseCurrency.first()
            }
        }
    }

    /**
     * A navigated type name, or All when absent or unknown. Spending is taken too: it's one
     * of the list's quick chips, and Home's Expenses opens on it when card spend counts.
     */
    private fun navigatedType(type: String?): TransactionTypeFilter =
        TransactionTypeFilter.entries.firstOrNull { it.name == type } ?: TransactionTypeFilter.ALL

    fun applyInitialFilters(
        category: String?,
        merchant: String?,
        period: String?,
        currency: String?,
        startDateEpochDay: Long? = null,
        endDateEpochDay: Long? = null,
        account: String? = null,
        tag: String? = null,
        type: String? = null,
        alsoTag: String? = null,
        leftOutAccounts: Set<String> = emptySet()
    ) {
        if (!hasAppliedInitialFilters) {
            // Only apply filters once, when first navigating to the screen
            resetToNavigated(category, merchant, period, currency, startDateEpochDay, endDateEpochDay, account, tag, type, alsoTag, leftOutAccounts)
            hasAppliedInitialFilters = true
            periodBeforeRestart?.let { shown ->
                savedStateHandle["customDateRange"] = shown.range
                setPeriod(shown.period)
                periodPicked = shown.picked
            }
            periodBeforeRestart = null
        }
    }

    /** Resets the list's filters, then applies the ones a navigation carries. */
    private fun resetToNavigated(
        category: String?,
        merchant: String?,
        period: String?,
        currency: String?,
        startDateEpochDay: Long?,
        endDateEpochDay: Long?,
        account: String?,
        tag: String?,
        type: String?,
        alsoTag: String?,
        leftOutAccounts: Set<String>
    ) {
        clearCategoryFilter()
        updateSearchQuery("")
        selectPeriod(TimePeriod.THIS_MONTH)
        setTransactionTypeFilter(navigatedType(type))
        setSortOption(SortOption.DATE_NEWEST)
        setAccountFilter(account)
        _leftOutAccounts.value = leftOutAccounts
        setTagFilter(tag)
        if (tag != null) _alsoTagFilter.value = alsoTag?.takeIf { it.isNotBlank() }

        // Typed nav keys carry names as they are: "Savings 10%" isn't URL-encoded.
        category?.let { setCategoryFilter(it) }
        merchant?.let { updateSearchQuery(it) }

        period?.let { periodName ->
            applyNavigatedPeriod(periodName, startDateEpochDay, endDateEpochDay)
        }

        // Only set currency if it's provided (from navigation)
        currency?.let { selectCurrency(it) }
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
        type: String? = null,
        alsoTag: String? = null,
        leftOutAccounts: Set<String> = emptySet()
    ) {
        // Create current params to compare
        val currentParams = NavigationParams(
            category, merchant, period, currency, startDateEpochDay, endDateEpochDay, account, tag, type, alsoTag, leftOutAccounts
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
        resetToNavigated(category, merchant, period, currency, startDateEpochDay, endDateEpochDay, account, tag, type, alsoTag, leftOutAccounts)
    }

    /**
     * Apply filters for budget transactions navigation.
     * This sets a custom date range, categories filter, and transaction type.
     */
    fun applyBudgetFilters(
        startDateEpochDay: Long,
        endDateEpochDay: Long,
        currency: String?,
        categories: String?, // Comma-separated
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
            val categoryList = cats.split(",").filter { it.isNotBlank() }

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
        _categoriesFilter.value = null
        _categoriesFromBudget.value = false
    }

    /**
     * Picks or unpicks one category in the list filter (#786). Nothing picked
     * means every category; the first pick narrows the list to it, later picks
     * add to it, and unpicking the last returns to no filter. An empty selection
     * is never stored: it would show nothing and read as a broken list.
     */
    fun toggleCategory(category: String) {
        val current = _categoriesFilter.value
            ?: _categoryFilter.value?.let { listOf(it) }
            ?: emptyList()
        val next = if (category in current) current - category else current + category
        clearCategoryFilter()
        _categoriesFromBudget.value = false
        _categoriesFilter.value = next.ifEmpty { null }
    }

    /** Converted amounts for transactions in foreign currencies (unified mode). */
    private suspend fun convertedAmountsFor(
        transactions: List<TransactionEntity>,
        displayCurrency: String,
        splitShares: CategorySplitShares?
    ): Map<Long, BigDecimal> {
        val converted = mutableMapOf<Long, BigDecimal>()
        for (tx in transactions) {
            if (!tx.currency.equals(displayCurrency, ignoreCase = true)) {
                // Omit unconvertible rows from the map; the row then shows
                // its native amount + currency instead of a mislabeled
                // face-value figure in the display currency (#670).
                currencyConversionService.convertAmountOrNull(
                    splitShares?.shareOf(tx) ?: tx.amount, tx.currency, displayCurrency
                )?.let { converted[tx.id] = it }
            }
        }
        return converted
    }

    private fun filterPeriod(
        data: PeriodData,
        searchQuery: String,
        category: String?,
        categories: List<String>?,
        typeFilter: TransactionTypeFilter,
    ): FilteredRows {
        // A category tap-through needs the same split handling as a budget drill-down (#749).
        val effectiveCategories = listedCategories(category, categories, this.categories.value.values.toList(), leftOut.value)
        val refundsByBudgetCategory = typeFilter.netsRefunds && category != null && category == pinnedCategory
        val rows = effectiveCategories?.let { filterByCategories(data.rows, it, data.splits, refundsByBudgetCategory) } ?: data.rows
        val splitShares = effectiveCategories?.let { CategorySplitShares(it, data.splits) }

        fun searched(list: List<TransactionEntity>) =
            filterBySearch(list, searchQuery, transactionTagsMap.value, merchantAliases.value, splitShares.amountOf(), AmountPrivacy.hidden)

        val refundRows = if (typeFilter.netsRefunds) searched(rows.filter { it.isRefund() }) else emptyList()
        // A category spend view lists refunds; the unfiltered spend view nets them off its total (#629).
        val listRefunds = effectiveCategories != null
        val listed = searched(filterByType(rows, typeFilter))
        return FilteredRows(
            rows = if (listRefunds && refundRows.isNotEmpty()) listed + refundRows else listed,
            splitShares = splitShares,
            refunds = if (listRefunds) emptyList() else refundRows,
        )
    }

    private fun periodDates(
        period: TimePeriod,
        customRange: Pair<LocalDate, LocalDate>?,
        cycleStartDay: Int,
        today: LocalDate,
    ): Pair<LocalDate, LocalDate>? = when (period) {
        TimePeriod.ALL -> null
        TimePeriod.CUSTOM -> customRange ?: getCycleAwareDateRange(TimePeriod.THIS_MONTH, cycleStartDay, today)
        else -> getCycleAwareDateRange(period, cycleStartDay, today)
    }
}

data class TransactionsUiState(
    val transactions: List<TransactionEntity> = emptyList(),
    /** Set while a category filter is on: split rows count only their share in it (#1192). */
    val splitShares: CategorySplitShares? = null,
    val isLoading: Boolean = true
)

/** What the screen asked to list. The day counts because a relative period resolves against it. */
private data class PeriodRequest(
    val period: TimePeriod,
    val customRangeEpochDays: Pair<Long, Long>?,
    val today: LocalDate,
)

/** The dates [request] resolves to, null for All Time. */
private data class PeriodWindow(
    val request: PeriodRequest,
    val dates: Pair<LocalDate, LocalDate>?,
)

private data class PeriodData(
    val request: PeriodRequest,
    val rows: List<TransactionEntity>,
    val splits: List<TransactionSplitEntity>,
)

/** The listed rows, with the refunds a spend view nets off its total but doesn't list. */
private data class FilteredRows(
    val rows: List<TransactionEntity>,
    val splitShares: CategorySplitShares?,
    val refunds: List<TransactionEntity>,
)

/** One finished computation of the list, published to the UI state in one go. */
private class ComputedList(
    val transactions: List<TransactionEntity>,
    val totals: CurrencyGroupedTotals,
    val splitShares: CategorySplitShares?,
    val request: PeriodRequest,
    val requestedCurrency: String,
    val listCurrency: String?,
)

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
    val transactionCount: Int = 0,
    /** Transfers into and out of the one account in view; null with no account filter. */
    val transferIn: BigDecimal? = null,
    val transferOut: BigDecimal? = null,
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
    val type: String? = null,
    val alsoTag: String? = null,
    val leftOutAccounts: Set<String> = emptySet()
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
 * The categories the list shows, null for every category. A parent category includes its
 * sub-categories (#374). [leftOut] (a budget line's category, the budget's other lines) takes
 * those lines off while the list filters on that one category alone, so a sub-category with
 * its own line isn't listed under its parent's line too (#1425).
 */
internal fun listedCategories(
    category: String?,
    categories: List<String>?,
    all: List<CategoryEntity>,
    leftOut: Pair<String, Set<String>>?
): Set<String>? {
    val names = (categories?.takeIf { it.isNotEmpty() } ?: category?.let { listOf(it) })
        ?.let { all.expandWithChildren(it) } ?: return null
    return leftOut?.takeIf { categories.isNullOrEmpty() && it.first == category }?.let { names - it.second } ?: names
}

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
            // Scale-free key: one bank sends 100.00, another 100.000 (3-decimal currencies).
            incomesByKey.getOrPut(tx.currency to tx.amount.stripTrailingZeros()) { mutableListOf() }.add(tx)
        }
    }
    if (incomesByKey.isEmpty()) return emptyMap()

    val pair = HashMap<Long, Long>(txns.size / 8)
    val claimedIncome = HashSet<Long>()
    for (expense in txns) {
        if (expense.transactionType != TransactionType.EXPENSE) continue
        val candidates = incomesByKey[expense.currency to expense.amount.stripTrailingZeros()] ?: continue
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

/** Rows as the totals should count them under [this] category filter; unchanged without one. */
private fun CategorySplitShares?.forTotals(rows: List<TransactionEntity>): List<TransactionEntity> =
    this?.let { rows.mapNotNull(it::forTotals) } ?: rows

/** The amount each row shows, for sort and search: its split share under [this] filter. */
private fun CategorySplitShares?.amountOf(): (TransactionEntity) -> BigDecimal = this?.let { it::shownAmount } ?: { it.amount }
