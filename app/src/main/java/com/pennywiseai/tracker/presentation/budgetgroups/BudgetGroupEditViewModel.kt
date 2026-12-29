package com.pennywiseai.tracker.presentation.budgetgroups

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.entity.parentNameOf
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetBucketInput
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.resolveBudgetWindow
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.model.BudgetScopes
import com.pennywiseai.tracker.domain.spending.BudgetRollover
import com.pennywiseai.tracker.utils.inAppLanguage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

data class CategoryBudgetItem(
    val categoryName: String,
    val amount: BigDecimal,
    val currentSpending: BigDecimal = BigDecimal.ZERO,
    /** Non-null → this row is a transaction-type bucket (e.g. "INVESTMENT"). */
    val matchType: String? = null
)

/** A trackable transaction-type bucket offered in the add-bucket menu. */
data class TypeBucketOption(
    val typeName: String,
    val displayName: String
)

data class BudgetGroupEditUiState(
    val groupId: Long? = null,
    val name: String = "",
    val color: String = "#1565C0",
    val overallAmount: String = "",
    val categories: List<CategoryBudgetItem> = emptyList(),
    val availableCategories: List<String> = emptyList(),
    val availableTypeBuckets: List<TypeBucketOption> = emptyList(),
    /** Each category's own spending this month, its sub-categories' not in it. */
    val categorySpending: Map<String, BigDecimal> = emptyMap(),
    /** Sub-category → parent name, for the rows' "Spent" hints ([withSpentHints]). */
    val parentOf: Map<String, String> = emptyMap(),
    val typeSpending: Map<String, BigDecimal> = emptyMap(),
    val currency: String = "INR",
    /**
     * The cadence this budget runs on.
     *
     *  - WEEKLY  — recurs every week starting on [weekStartDay] (1=Mon..7=Sun).
     *              [startDate] / [endDate] are read-only and show the *current*
     *              week window.
     *  - MONTHLY — recurs every month starting on [monthStartDay] (1..31).
     *              [startDate] / [endDate] are read-only and show the *current*
     *              cycle window.
     *  - CUSTOM  — one-time. [startDate] / [endDate] are user-picked literals
     *              and don't roll.
     */
    val periodType: BudgetPeriodType = BudgetPeriodType.MONTHLY,
    /** WEEKLY only. 1=Mon..7=Sun. */
    val weekStartDay: Int = 1,
    /** MONTHLY only. 1..31, clamped to the month's length at resolve time. */
    val monthStartDay: Int = 1,
    /** For CUSTOM: the literal start date. For other period types: read-only cache of the current window's start. */
    val startDate: LocalDate = LocalDate.now(),
    /** For CUSTOM: the literal end date. For other period types: read-only cache of the current window's end. */
    val endDate: LocalDate = LocalDate.now(),
    /** Roll last period's leftover or overspend into the next; see [rolloverAvailable]. */
    val rolloverEnabled: Boolean = false,
    /** The budget's type as stored; a new one is a spending limit. */
    val groupType: BudgetGroupType = BudgetGroupType.LIMIT,
    /** The budget as stored; null for a new one. */
    val saved: BudgetEntity? = null,
    /** [saved]'s categories and type buckets, as (name, match type). */
    val savedScope: Set<Pair<String, String?>> = emptySet(),
    /** The accounts or profile it counts spending from. */
    val scope: BudgetScope = BudgetScope(),
    /** What [scope] can be, and is named from. */
    val scopes: BudgetScopes = BudgetScopes(),
    /** The global budget cycle start day a monthly budget without its own anchor follows. */
    val globalStartDay: Int = BudgetCycle.DEFAULT_START_DAY,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val saveComplete: Boolean = false,
    /** This state as the form opened; null while loading. */
    val opened: BudgetGroupEditUiState? = null
) {
    /** What the user edits, without the spending hints and pickers loaded beside it. */
    private fun edits() = listOf(
        name, color, overallAmount, categories.map { Triple(it.categoryName, it.amount, it.matchType) },
        periodType, weekStartDay, monthStartDay, startDate, endDate, rolloverEnabled, scope
    )

    val hasUnsavedChanges: Boolean get() = opened != null && !saveComplete && edits() != opened.edits()

    /** Only a weekly or monthly spending limit offers rollover. */
    val rolloverAvailable: Boolean get() = BudgetRollover.isAvailable(groupType, periodType)

    /**
     * Saved as it stands, rollover starts (or restarts) in the current period, which
     * carries nothing in: it begins with the next one. Mirrors what
     * [BudgetGroupRepository.updateGroup] stores, via [BudgetRollover.sinceAfterEdit].
     */
    fun rolloverStartsNextPeriod(today: LocalDate = LocalDate.now()): Boolean {
        if (!rolloverEnabled || !rolloverAvailable) return false
        val before = saved ?: return true
        val after = before.copy(
            limitAmount = overallAmount.toBigDecimalOrNull() ?: before.limitAmount,
            currency = currency,
            periodType = periodType,
            weekStartDay = weekStartDay.coerceIn(1, 7).takeIf { periodType == BudgetPeriodType.WEEKLY },
            monthStartDay = BudgetCycle.clampStartDay(monthStartDay).takeIf { periodType == BudgetPeriodType.MONTHLY },
            rolloverEnabled = true
        )
        val sameScope = scope == before.scope && savedScope == categories.map { it.categoryName to it.matchType }.toSet()
        val since = BudgetRollover.sinceAfterEdit(before, after, today, globalStartDay, sameScope) ?: return false
        return !since.isBefore(startDate)
    }

    /**
     * Each category row's "Spent" hint as the budget will count it: its own spending plus
     * its sub-categories', but for a sub-category with its own row here (#1425).
     */
    internal fun withSpentHints(): BudgetGroupEditUiState {
        val lineOf = parentOf - categories.filter { it.matchType == null }.map { it.categoryName }.toSet()
        return copy(
            categories = categories.map { item ->
                if (item.matchType != null) item.copy(currentSpending = typeSpending[item.matchType] ?: BigDecimal.ZERO)
                else item.copy(
                    currentSpending = categorySpending.entries.fold(BigDecimal.ZERO) { sum, (name, amount) ->
                        if (name == item.categoryName || lineOf[name] == item.categoryName) sum + amount else sum
                    }
                )
            }
        )
    }
}

@HiltViewModel
class BudgetGroupEditViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val categoryRepository: CategoryRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val transactionRepository: TransactionRepository,
    private val currencyConversionService: CurrencyConversionService
) : ViewModel() {

    private val groupId: Long = savedStateHandle.get<Long>("groupId") ?: -1L

    // This month's rows, every account's, for the "Spent" hints.
    private var monthTransactions: List<TransactionWithSplits> = emptyList()
    private var hintsJob: Job? = null

    private val _uiState = MutableStateFlow(BudgetGroupEditUiState())
    val uiState: StateFlow<BudgetGroupEditUiState> = _uiState.asStateFlow()

    init {
        loadData()
    }

    private fun loadData() {
        viewModelScope.launch {
            // A limit is entered and stored in the base currency in both modes: every
            // budget screen reads it so, converting it when unified shows another (#1417).
            val currency = userPreferencesRepository.baseCurrency.first()
            val unifiedMode = userPreferencesRepository.unifiedCurrencyMode.first()

            val today = LocalDate.now()
            val yearMonth = YearMonth.from(today)
            val startDate = yearMonth.atDay(1)
            val endDate = yearMonth.atEndOfMonth()

            // The "spending hint" panel on the right of the budget amount
            // ("Spent: $X") is computed from the calendar month regardless
            // of cadence — it's a quick glance, not the authoritative spend
            // figure. The authoritative spend figure is what the home card
            // shows, which honours the budget's own period window.
            // Unified mode counts every currency, as the budget does, converted into the
            // form's; spending with no rate is left out.
            monthTransactions = if (unifiedMode) {
                transactionRepository.getTransactionsWithSplitsFiltered(startDate, endDate).first()
            } else {
                transactionRepository.getTransactionsWithSplitsFiltered(startDate, endDate, currency).first()
            }
            val scopes = budgetGroupRepository.scopes().first()

            if (groupId > 0) {
                val groups = budgetGroupRepository.getActiveGroups().first()
                val group = groups.find { it.budget.id == groupId }
                if (group != null) {
                    val (categorySpending, typeSpending) = spentThisMonth(group.budget.scope, scopes, currency)
                    // The rows' hints are filled in by withSpentHints.
                    val assignedCategories = group.categories.map {
                        CategoryBudgetItem(
                            categoryName = it.categoryName,
                            amount = it.budgetAmount,
                            matchType = it.matchType
                        )
                    }
                    val b = group.budget
                    val globalStartDay = userPreferencesRepository.getBudgetCycleStartDay()
                    val window = resolveBudgetWindow(b, today, globalStartDay)
                    _uiState.value = BudgetGroupEditUiState(
                        groupId = groupId,
                        name = b.name,
                        color = b.color,
                        overallAmount = if (b.limitAmount.compareTo(BigDecimal.ZERO) == 0) "" else b.limitAmount.toPlainString(),
                        categories = assignedCategories,
                        categorySpending = categorySpending,
                        typeSpending = typeSpending,
                        // Read as the base currency whatever the column says, as every
                        // budget screen reads it; saving puts the column right.
                        currency = currency,
                        // Editing: trust the budget's own persisted period
                        // type + anchor + dates. We re-derive the displayed
                        // [startDate, endDate] window for WEEKLY / MONTHLY
                        // from the anchor + today so the read-only label
                        // always shows the *current* window — even for a
                        // row created weeks/months ago.
                        periodType = b.periodType,
                        weekStartDay = b.weekStartDay?.coerceIn(1, 7) ?: 1,
                        monthStartDay = b.monthStartDay ?: globalStartDay,
                        startDate = window.start,
                        endDate = window.end,
                        rolloverEnabled = b.rolloverEnabled,
                        groupType = b.groupType,
                        saved = b,
                        savedScope = group.categories.map { it.categoryName to it.matchType }.toSet(),
                        scope = b.scope,
                        scopes = scopes,
                        globalStartDay = globalStartDay,
                        isLoading = false
                    ).withSpentHints().let { it.copy(opened = it) }
                } else {
                    // Deleted meanwhile, or before the screen was restored: leave as a delete does.
                    _uiState.value = _uiState.value.copy(saveComplete = true)
                    return@launch
                }
            } else {
                val (categorySpending, typeSpending) = spentThisMonth(BudgetScope(), scopes, currency)
                val cycleStartDay = userPreferencesRepository.getBudgetCycleStartDay()
                val initialMonthStart = cycleStartDay
                val (initialStart, initialEnd) = defaultMonthlyWindow(today, initialMonthStart)
                _uiState.value = BudgetGroupEditUiState(
                    name = context.inAppLanguage().getString(R.string.budget_group_default_monthly),
                    currency = currency,
                    categorySpending = categorySpending,
                    typeSpending = typeSpending,
                    // Creating: default to Monthly anchored to the user's
                    // global budget cycle start day. The user can flip the
                    // chip to Weekly or One-time and the form rebuilds.
                    periodType = BudgetPeriodType.MONTHLY,
                    weekStartDay = 1,
                    monthStartDay = initialMonthStart,
                    startDate = initialStart,
                    endDate = initialEnd,
                    scopes = scopes,
                    isLoading = false
                ).let { it.copy(opened = it) }
            }

            loadAvailableCategories()
        }
    }

    /**
     * This month's spending per category and per type bucket, from the accounts [scope] counts.
     * Mirrors the main budget screen's routing: type-bucket-eligible outflows (INVESTMENT) are
     * summed per type, everything else per category. Keeps the edit screen's "current spending"
     * hint accurate for a type bucket whose transactions aren't all tagged "Investments".
     */
    private suspend fun spentThisMonth(
        scope: BudgetScope,
        scopes: BudgetScopes,
        currency: String
    ): Pair<Map<String, BigDecimal>, Map<String, BigDecimal>> {
        suspend fun inFormCurrency(amount: BigDecimal, from: String): BigDecimal? =
            if (from.equals(currency, ignoreCase = true)) amount
            else currencyConversionService.convertAmountOrNull(amount, from, currency)
        val counts = scopes.matcher(scope)
        val categorySpending = mutableMapOf<String, BigDecimal>()
        val typeSpending = mutableMapOf<String, BigDecimal>()
        monthTransactions.forEach { txWithSplits ->
            val tx = txWithSplits.transaction
            val type = tx.transactionType
            if (type == TransactionType.INCOME || type == TransactionType.TRANSFER || !counts(tx)) return@forEach
            if (type in BudgetGroupRepository.BUDGET_TYPE_BUCKETS) {
                val amount = inFormCurrency(tx.amount, tx.currency) ?: return@forEach
                typeSpending[type.name] = (typeSpending[type.name] ?: BigDecimal.ZERO) + amount
            } else {
                txWithSplits.getAmountByCategory().forEach { (category, splitAmount) ->
                    val amount = inFormCurrency(splitAmount, tx.currency) ?: return@forEach
                    val categoryName = category.ifEmpty { "Others" }
                    categorySpending[categoryName] = (categorySpending[categoryName] ?: BigDecimal.ZERO) + amount
                }
            }
        }
        return categorySpending to typeSpending
    }

    /** Counts spending from [scope] only, "Spent" hints included. */
    fun updateScope(scope: BudgetScope) {
        val state = _uiState.value.copy(scope = scope)
        _uiState.value = state
        hintsJob?.cancel()
        hintsJob = viewModelScope.launch {
            val (categorySpending, typeSpending) = spentThisMonth(scope, state.scopes, state.currency)
            _uiState.value = _uiState.value.copy(categorySpending = categorySpending, typeSpending = typeSpending).withSpentHints()
        }
    }

    private fun loadAvailableCategories() {
        viewModelScope.launch {
            categoryRepository.getExpenseCategories().collect { expenseCategories ->
                val current = _uiState.value.categories
                val currentNames = current.map { it.categoryName }
                // A type bucket's display label (e.g. "Investments") is offered as a
                // type bucket, not a category — so hide those category names to avoid
                // the (budget_id, category_name) unique-index collision.
                val typeLabels = ALL_TYPE_BUCKETS.map { it.displayName }
                val available = expenseCategories
                    .map { it.name }
                    .filter { it !in currentNames && it !in typeLabels }
                _uiState.value = _uiState.value.copy(
                    availableCategories = available,
                    availableTypeBuckets = ALL_TYPE_BUCKETS.filter { opt ->
                        current.none { it.matchType == opt.typeName }
                    },
                    // A budget's rows are expense categories, so theirs is the hierarchy they need.
                    parentOf = expenseCategories.parentNameOf()
                ).withSpentHints()
            }
        }
    }

    fun addTypeBucket(option: TypeBucketOption) {
        val current = _uiState.value.categories.toMutableList()
        current.add(
            CategoryBudgetItem(
                categoryName = option.displayName,
                amount = BigDecimal.ZERO,
                currentSpending = _uiState.value.typeSpending[option.typeName] ?: BigDecimal.ZERO,
                matchType = option.typeName
            )
        )
        _uiState.value = _uiState.value.copy(
            categories = current,
            availableTypeBuckets = _uiState.value.availableTypeBuckets - option
        )
    }

    fun updateName(name: String) {
        _uiState.value = _uiState.value.copy(name = name)
    }

    fun updateColor(color: String) {
        _uiState.value = _uiState.value.copy(color = color)
    }

    fun updateOverallAmount(amount: String) {
        if (amount.isEmpty() || amount.matches(Regex("^\\d*\\.?\\d*$"))) {
            _uiState.value = _uiState.value.copy(overallAmount = amount)
        }
    }

    fun addCategory(categoryName: String) {
        val current = _uiState.value.categories.toMutableList()
        current.add(CategoryBudgetItem(categoryName, BigDecimal.ZERO))
        // A sub-category's row takes its spend off its parent's hint.
        _uiState.value = _uiState.value.copy(
            categories = current,
            availableCategories = _uiState.value.availableCategories - categoryName
        ).withSpentHints()
    }

    fun removeCategory(categoryName: String) {
        val current = _uiState.value.categories.toMutableList()
        val removed = current.firstOrNull { it.categoryName == categoryName }
        current.removeAll { it.categoryName == categoryName }
        val restoredType = removed?.matchType?.let { mt -> ALL_TYPE_BUCKETS.firstOrNull { it.typeName == mt } }
        _uiState.value = _uiState.value.copy(
            categories = current,
            // Restore a removed category to the picker; a removed type bucket goes
            // back to the type-bucket options instead.
            availableCategories = if (removed?.matchType == null) {
                _uiState.value.availableCategories + categoryName
            } else _uiState.value.availableCategories,
            availableTypeBuckets = if (restoredType != null) {
                _uiState.value.availableTypeBuckets + restoredType
            } else _uiState.value.availableTypeBuckets
        ).withSpentHints()
    }

    fun updateCategoryAmount(categoryName: String, amount: BigDecimal) {
        val current = _uiState.value.categories.map {
            if (it.categoryName == categoryName) it.copy(amount = amount) else it
        }
        _uiState.value = _uiState.value.copy(categories = current)
    }

    /**
     * Switches the period type. The form below the chip row rebuilds to
     * match — Weekly shows a day-of-week dropdown, Monthly shows a
     * day-of-month stepper, One-time shows two date pickers.
     */
    fun updatePeriodType(period: BudgetPeriodType) {
        val today = LocalDate.now()
        val current = _uiState.value
        val (newStart, newEnd) = when (period) {
            BudgetPeriodType.WEEKLY -> {
                val s = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.of(current.weekStartDay)))
                s to s.plusDays(6)
            }
            BudgetPeriodType.MONTHLY -> BudgetCycle.currentCycle(today, current.monthStartDay)
            BudgetPeriodType.CUSTOM -> {
                // Switching into One-time: keep the currently-displayed window
                // as the user's starting point. They can edit both dates freely.
                current.startDate to current.endDate
            }
        }
        _uiState.value = current.copy(
            periodType = period,
            startDate = newStart,
            endDate = newEnd
        )
    }

    fun updateRollover(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(rolloverEnabled = enabled)
    }

    /** WEEKLY: which day-of-week the week starts on (1=Mon..7=Sun). */
    fun updateWeekStartDay(day: Int) {
        val safe = day.coerceIn(1, 7)
        val today = LocalDate.now()
        val start = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.of(safe)))
        _uiState.value = _uiState.value.copy(
            weekStartDay = safe,
            startDate = start,
            endDate = start.plusDays(6)
        )
    }

    /** MONTHLY: which day-of-month the cycle starts on (1..31). */
    fun updateMonthStartDay(day: Int) {
        val safe = BudgetCycle.clampStartDay(day)
        val today = LocalDate.now()
        val (s, e) = BudgetCycle.currentCycle(today, safe)
        _uiState.value = _uiState.value.copy(
            monthStartDay = safe,
            startDate = s,
            endDate = e
        )
    }

    /**
     * One-time only: update the literal start date. If the user picks a
     * date on or after the current end, we push the end one day further
     * so the window stays well-formed.
     */
    fun updateStartDate(date: LocalDate) {
        val current = _uiState.value
        if (current.periodType != BudgetPeriodType.CUSTOM) return
        val newEnd = if (!date.isBefore(current.endDate)) date.plusDays(1) else current.endDate
        _uiState.value = current.copy(startDate = date, endDate = newEnd)
    }

    /**
     * One-time only: update the literal end date. The end must be strictly
     * after the start; if the user picks a date on or before the start we
     * snap it to start+1 day.
     */
    fun updateEndDate(date: LocalDate) {
        val current = _uiState.value
        if (current.periodType != BudgetPeriodType.CUSTOM) return
        val safe = if (!date.isAfter(current.startDate)) current.startDate.plusDays(1) else date
        _uiState.value = current.copy(endDate = safe)
    }

    fun save() {
        val state = _uiState.value
        if (state.name.isBlank()) return
        val overallAmount = state.overallAmount.toBigDecimalOrNull() ?: return
        if (overallAmount <= BigDecimal.ZERO) return

        _uiState.value = state.copy(isSaving = true)

        viewModelScope.launch {
            val buckets = state.categories.map {
                BudgetBucketInput(name = it.categoryName, amount = it.amount, matchType = it.matchType)
            }
            if (state.groupId != null && state.groupId > 0) {
                budgetGroupRepository.updateGroup(
                    budgetId = state.groupId,
                    name = state.name,
                    groupType = state.groupType,
                    color = state.color,
                    buckets = buckets,
                    currency = state.currency,
                    limitAmount = overallAmount,
                    periodType = state.periodType,
                    weekStartDay = state.weekStartDay.takeIf { state.periodType == BudgetPeriodType.WEEKLY },
                    monthStartDay = state.monthStartDay.takeIf { state.periodType == BudgetPeriodType.MONTHLY },
                    startDate = state.startDate.takeIf { state.periodType == BudgetPeriodType.CUSTOM },
                    endDate = state.endDate.takeIf { state.periodType == BudgetPeriodType.CUSTOM },
                    rollover = state.rolloverEnabled && state.rolloverAvailable,
                    scope = state.scope
                )
            } else {
                budgetGroupRepository.createGroup(
                    name = state.name,
                    groupType = state.groupType,
                    color = state.color,
                    buckets = buckets,
                    currency = state.currency,
                    limitAmount = overallAmount,
                    periodType = state.periodType,
                    weekStartDay = state.weekStartDay.takeIf { state.periodType == BudgetPeriodType.WEEKLY },
                    monthStartDay = state.monthStartDay.takeIf { state.periodType == BudgetPeriodType.MONTHLY },
                    startDate = state.startDate.takeIf { state.periodType == BudgetPeriodType.CUSTOM },
                    endDate = state.endDate.takeIf { state.periodType == BudgetPeriodType.CUSTOM },
                    rollover = state.rolloverEnabled && state.rolloverAvailable,
                    scope = state.scope
                )
            }

            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
            _uiState.value = _uiState.value.copy(isSaving = false, saveComplete = true)
        }
    }

    fun deleteGroup() {
        val id = _uiState.value.groupId ?: return
        viewModelScope.launch {
            budgetGroupRepository.deleteGroup(id)
            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
            _uiState.value = _uiState.value.copy(saveComplete = true)
        }
    }

    companion object {
        /** Transaction-type buckets a budget can track (display order). */
        private val ALL_TYPE_BUCKETS = listOf(
            TypeBucketOption(TransactionType.INVESTMENT.name, "Investments")
        )

        /**
         * Default Monthly window for a brand-new budget. Anchored to
         * [monthStartDay] (the user's global budget cycle start day pref).
         */
        fun defaultMonthlyWindow(today: LocalDate, monthStartDay: Int): Pair<LocalDate, LocalDate> =
            BudgetCycle.currentCycle(today, BudgetCycle.clampStartDay(monthStartDay))
    }
}
