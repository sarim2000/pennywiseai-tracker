package com.pennywiseai.tracker.presentation.budgetgroups

import android.content.Context
import androidx.lifecycle.ViewModel
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.widget.inAppLanguage
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.finbrain.FinancialBrainRepository
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetCategorySpending
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupSpending
import com.pennywiseai.tracker.data.repository.BudgetGroupSpendingRaw
import com.pennywiseai.tracker.data.repository.BudgetOverallSummary
import com.pennywiseai.tracker.data.repository.PastWindowSpending
import com.pennywiseai.tracker.data.repository.WindowSpending
import com.pennywiseai.tracker.data.repository.aggregateBudgetCategorySpending
import com.pennywiseai.tracker.data.repository.budgetCarry
import com.pennywiseai.tracker.data.repository.budgetPercentUsed
import com.pennywiseai.tracker.data.repository.budgetSpend
import com.pennywiseai.tracker.data.repository.lineParents
import com.pennywiseai.tracker.data.repository.overlaps
import com.pennywiseai.tracker.data.repository.resolveBudgetWindow
import com.pennywiseai.tracker.data.repository.windowsForMonth
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelCatalog
import com.pennywiseai.tracker.domain.finbrain.FinBrainBudgetAllocator
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.utils.forTotals
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import javax.inject.Inject

data class BudgetGroupsUiState(
    val summary: BudgetOverallSummary? = null,
    val isLoading: Boolean = true,
    val hasGroups: Boolean = false,
    val selectedYear: Int = LocalDate.now().year,
    val selectedMonth: Int = LocalDate.now().monthValue,
    val currency: String = "INR",
    val baseCurrency: String = "INR",
    val isUnifiedMode: Boolean = false,
    val isFinBrainActive: Boolean = false,
    val finBrainModelTitle: String = "",
    /**
     * True when the list is filtered to budgets whose window overlaps
     * the selected year-month. False shows every active budget. Toggled
     * by the Overlap/All chip in the UI.
     */
    val filterByWindowOverlap: Boolean = true
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BudgetGroupsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val financialBrainRepository: FinancialBrainRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(BudgetGroupsUiState())
    val uiState: StateFlow<BudgetGroupsUiState> = _uiState.asStateFlow()

    // Defaults to the user's current budget-cycle start (e.g. Sep 2026 on
    // Oct 5 with startDay=25) so opening the screen lands on the cycle that
    // contains today, not the calendar month. Once the user navigates
    // forwards/backwards via the month picker, we stop overriding.
    private val _selectedYearMonth = MutableStateFlow<YearMonth?>(null)
    private val selectedYearMonth: StateFlow<YearMonth> = _selectedYearMonth
        .filterNotNull()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = YearMonth.now()
        )

    init {
        // Default to today's calendar month. A user on startDay=25 viewing
        // the page on Jul 1 should land on the July view (the cycle started
        // Jun 25 and ends Jul 24, but the page label is the calendar month
        // today falls in). The cycle's start day still drives the per-budget
        // displayed window via resolveBudgetWindow, so Monthly cards on the
        // July view show the (Jun 25..Jul 24) cycle window — same data as
        // before, just labelled with today's month.
        _selectedYearMonth.value = YearMonth.now()
        viewModelScope.launch {
            userPreferencesRepository.budgetCycleStartDay.collect {
                // No-op: the default is today regardless of start day. Kept
                // as a hook for future logic (e.g. "snap to cycle" if the
                // user explicitly navigates back to the current cycle).
            }
        }
        loadBudgetData()
        observeFinancialBrainStatus()
    }

    private fun observeFinancialBrainStatus() {
        viewModelScope.launch {
            financialBrainRepository.state.collect { fb ->
                val profile = fb.snapshot.profile
                val active = profile.enabled && (fb.isDemoMode || profile.isProfileComplete)
                val modelTitle = BudgetingModelCatalog.specFor(profile.activeModel).title
                _uiState.value = _uiState.value.copy(
                    isFinBrainActive = active,
                    finBrainModelTitle = modelTitle
                )
            }
        }
    }

    private fun loadBudgetData() {
        viewModelScope.launch {
            combine(
                userPreferencesRepository.baseCurrency,
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency,
                selectedYearMonth
            ) { baseCurrency, unifiedMode, displayCurrency, yearMonth ->
                Params(baseCurrency, unifiedMode, displayCurrency, yearMonth)
            }.collect { params ->
                val currency = if (params.unifiedMode) params.displayCurrency else params.baseCurrency
                _uiState.value = _uiState.value.copy(
                    currency = currency,
                    baseCurrency = params.baseCurrency,
                    isUnifiedMode = params.unifiedMode,
                    selectedYear = params.yearMonth.year,
                    selectedMonth = params.yearMonth.monthValue
                )
            }
        }

        viewModelScope.launch {
            combine(
                userPreferencesRepository.baseCurrency,
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency,
                selectedYearMonth
            ) { baseCurrency, unifiedMode, displayCurrency, yearMonth ->
                SpendingParams(
                    displayCurrency = if (unifiedMode) displayCurrency else baseCurrency,
                    baseCurrency = baseCurrency,
                    unifiedMode = unifiedMode,
                    yearMonth = yearMonth
                )
            }.flatMapLatest { params ->
                if (params.unifiedMode) {
                    combine(
                        budgetGroupRepository.getGroupSpendingAllCurrencies(params.yearMonth.year, params.yearMonth.monthValue),
                        currencyConversionService.getAllRatesFlow()
                    ) { raw, _ -> raw }
                        .map { raw -> convertRawToSummary(raw, params.displayCurrency, params.baseCurrency) }
                } else {
                    budgetGroupRepository.getGroupSpending(params.yearMonth.year, params.yearMonth.monthValue, params.displayCurrency)
                }
            }.collect { summary ->
                _uiState.value = _uiState.value.copy(
                    summary = summary,
                    hasGroups = summary.groups.isNotEmpty(),
                    isLoading = false
                )
            }
        }
    }

    /**
     * Build a per-budget [BudgetGroupSpending] in the unified-currency path
     * from the repo's [BudgetGroupSpendingRaw]. The repo gives us a per-
     * (budget, window) spend map; the viewmodel applies currency
     * conversion to the displayed window's transactions and the
     * `previousWindows` (per-week sub-list) entries.
     */
    private suspend fun convertRawToSummary(
        raw: BudgetGroupSpendingRaw,
        displayCurrency: String,
        baseCurrency: String
    ): BudgetOverallSummary {
        val today = raw.today
        val isCurrentMonth = raw.isCurrentMonth

        // Index the per-window spend by (budgetId, windowStart) for quick
        // lookup in the per-budget build.
        val windowSpendByBudget: Map<Long, List<WindowSpending>> =
            raw.windowedSpend.groupBy { it.budgetId }

        // Build per-budget summaries. For each budget:
        //  - pick the displayed window (resolveBudgetWindow for current
        //    month; most recent window in the list for historical months);
        //  - build the previousWindows list (Weekly only, historical only)
        //    with the per-window spend;
        //  - run the per-window transactions through the same aggregation
        //    used by the single-currency path, but with currency conversion.
        val groupSpendings = raw.budgetsWithCategories.map { group ->
            // The per-budget current window. Falls back to a 1-day
            // "today" window if the repo didn't supply one (defensive
            // only — every active budget has a window from the repo).
            val perBudgetWindow = raw.currentWindows[group.budget.id]
                ?: com.pennywiseai.tracker.data.repository.BudgetWindow(
                    start = today, end = today, days = 1
                )
            buildUnifiedGroupSpending(
                group = group,
                today = today,
                isCurrentMonth = isCurrentMonth,
                windowedSpend = windowSpendByBudget[group.budget.id].orEmpty(),
                currentWindow = perBudgetWindow,
                displayCurrency = displayCurrency,
                baseCurrency = baseCurrency,
                parentOf = raw.parentOf,
                carry = raw.carryFor(group, displayCurrency, baseCurrency) { fromCurrency, amount ->
                    currencyConversionService.convertAmountOrNull(amount, fromCurrency, displayCurrency)
                }
            )
        }

        val minStart = groupSpendings.minOfOrNull { it.windowStart } ?: today
        val maxEnd = groupSpendings.maxOfOrNull { it.windowEnd } ?: today
        val pageWindowDays = if (groupSpendings.isNotEmpty()) {
            java.time.temporal.ChronoUnit.DAYS.between(minStart, maxEnd).toInt() + 1
        } else 1
        val pageWindow = com.pennywiseai.tracker.data.repository.BudgetWindow(
            start = minStart,
            end = maxEnd,
            days = pageWindowDays
        )

        // Compute totalIncome from raw.allTransactions bounded by the page window
        val totalIncome = raw.allTransactions
            .forTotals()
            .fold(BigDecimal.ZERO) { acc, txWithSplits ->
                val tx = txWithSplits.transaction
                val d = tx.dateTime.toLocalDate()
                val inWindow = !d.isBefore(minStart) && !d.isAfter(maxEnd)

                if (inWindow && tx.transactionType == TransactionType.INCOME &&
                    !(tx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT && tx.budgetCategory != null)
                ) currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)
                    ?.let { acc + it } ?: acc
                else acc
            }

        val limitGroups = groupSpendings.filter { it.group.budget.groupType == BudgetGroupType.LIMIT }
        val targetGroups = groupSpendings.filter { it.group.budget.groupType == BudgetGroupType.TARGET }
        val expectedGroups = groupSpendings.filter { it.group.budget.groupType == BudgetGroupType.EXPECTED }

        val totalLimitBudget = limitGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget }
        val totalLimitSpent = limitGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual }
        val totalTargetGoal = targetGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget }
        val totalTargetActual = targetGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual }
        val totalExpectedBudget = expectedGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalBudget }
        val totalExpectedActual = expectedGroups.fold(BigDecimal.ZERO) { acc, g -> acc + g.totalActual }

        val netSavings = totalIncome - totalLimitSpent
        val savingsRate = if (totalIncome > BigDecimal.ZERO) {
            (netSavings.toFloat() / totalIncome.toFloat() * 100f)
        } else 0f

        val limitRemaining = totalLimitBudget - totalLimitSpent
        val daysRemaining = (java.time.temporal.ChronoUnit.DAYS.between(today, maxEnd).toInt() + 1)
            .coerceIn(0, pageWindowDays)
        val dailyAllowance = if (daysRemaining > 0 && limitRemaining > BigDecimal.ZERO) {
            limitRemaining.divide(BigDecimal(daysRemaining), 0, RoundingMode.HALF_UP)
        } else BigDecimal.ZERO

        return BudgetOverallSummary(
            groups = groupSpendings,
            totalIncome = totalIncome,
            totalLimitBudget = totalLimitBudget,
            totalLimitSpent = totalLimitSpent,
            totalTargetGoal = totalTargetGoal,
            totalTargetActual = totalTargetActual,
            totalExpectedBudget = totalExpectedBudget,
            totalExpectedActual = totalExpectedActual,
            netSavings = netSavings,
            savingsRate = savingsRate,
            dailyAllowance = dailyAllowance,
            daysRemaining = daysRemaining,
            currency = displayCurrency,
            pageWindow = pageWindow
        )
    }

    /**
     * Build one [BudgetGroupSpending] in the unified-currency path. We
     * don't have raw transactions for each window — the repo returned
     * the per-window totals — so we synthesise a "single-currency-equivalent"
     * by treating [windowedSpend] as the source of truth for each window's
     * spend. The displayed window's [WindowSpending.spent] is the
     * `totalActual` for the budget; the previousWindows list carries the
     * per-week breakdown.
     */
    /**
     * Fallback: when the repo's windowedSpend list doesn't contain a
     * window that matches the displayed window's exact bounds (e.g. a
     * Monthly budget with monthStartDay=25 — the displayed window is
     * the full 30-day cycle but the repo clips to calendar months), sum
     * the spend of every windowed entry whose [start, end] range
     * overlaps the displayed window. Each per-month window's spend is
     * already in the page's currency, so no further conversion needed.
     */
    private suspend fun getBudgetWindowFilteredSpend(
        group: com.pennywiseai.tracker.data.database.entity.BudgetWithCategories,
        transactions: List<com.pennywiseai.tracker.data.database.entity.TransactionWithSplits>,
        displayCurrency: String,
        baseCurrency: String,
        parentOf: Map<String, String> = emptyMap()
    ): BigDecimal {
        val convert: suspend (String, BigDecimal) -> BigDecimal? = { fromCurrency, amount ->
            currencyConversionService.convertAmountOrNull(amount, fromCurrency, displayCurrency)
        }
        if (group.budget.rolloverEnabled) return budgetSpend(group, transactions, parentOf, convert).amount
        if (group.categories.isEmpty()) {
            return transactions.fold(BigDecimal.ZERO) { acc, txWithSplits ->
                val tx = txWithSplits.transaction.forTotals() ?: return@fold acc
                if (tx.transactionType != com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE && tx.transactionType != com.pennywiseai.tracker.data.database.entity.TransactionType.INVESTMENT) return@fold acc
                // Skip unconvertible amounts rather than counting them at face value (#670).
                convert(tx.currency, tx.amount)
                    ?.let { acc + it } ?: acc
            }
        }
        val (categoryAmounts, _, typeAmounts) = com.pennywiseai.tracker.data.repository.aggregateBudgetCategorySpending(
            transactions = transactions,
            convertSplit = convert,
            convertIncome = { tx -> convert(tx.currency, tx.amount) },
            parentOf = parentOf
        )
        val catNames = group.categories.filter { it.matchType == null }.map { it.categoryName }.toSet()
        val matchTypes = group.categories.mapNotNull { it.matchType }.toSet()
        val catTotal = categoryAmounts.filterKeys { it in catNames }.values.fold(BigDecimal.ZERO) { acc, v -> acc + v }
        val typeTotal = typeAmounts.filterKeys { it in matchTypes }.values.fold(BigDecimal.ZERO) { acc, v -> acc + v }
        return catTotal + typeTotal
    }

    private fun getTransactionsForOverlappingWindows(
        budgetId: Long,
        windowedSpend: List<WindowSpending>,
        displayedWindow: com.pennywiseai.tracker.data.repository.BudgetWindow
    ): List<com.pennywiseai.tracker.data.database.entity.TransactionWithSplits>? {
        val txs = mutableListOf<com.pennywiseai.tracker.data.database.entity.TransactionWithSplits>()
        var any = false
        for (ws in windowedSpend) {
            if (ws.budgetId != budgetId) continue
            val overlapStart = maxOf(ws.window.start, displayedWindow.start)
            val overlapEnd = minOf(ws.window.end, displayedWindow.end)
            if (overlapStart.isAfter(overlapEnd)) continue
            txs.addAll(ws.transactions)
            any = true
        }
        return if (any) txs.distinctBy { it.transaction.id } else null
    }

    private suspend fun buildUnifiedGroupSpending(
        group: BudgetWithCategories,
        today: LocalDate,
        isCurrentMonth: Boolean,
        // The per-budget current window resolved by the repo from
        // resolveBudgetWindow (for current month) or windowsForMonth.last
        // (for historical). Replaces the old hard-coded `resolveBudgetWindow(budget, today, 1)`
        // which always used the global start-day pref as a fallback
        // instead of the budget's own monthStartDay anchor.
        windowedSpend: List<WindowSpending>,
        currentWindow: com.pennywiseai.tracker.data.repository.BudgetWindow,
        displayCurrency: String,
        baseCurrency: String,
        parentOf: Map<String, String> = emptyMap(),
        carry: com.pennywiseai.tracker.data.repository.BudgetCarry = com.pennywiseai.tracker.data.repository.BudgetCarry.none(displayCurrency)
    ): BudgetGroupSpending {
        val budget = group.budget
        val displayedWindow = currentWindow
        // The windowedSpend list from the repo is keyed by the budget's
        // own cycle's per-week windows (for Weekly) or the single cycle
        // (for Monthly) or the literal range (for One-time). The
        // displayed window may not match any of those keys — e.g. a
        // Monthly budget with monthStartDay=25 has displayed window
        // (Sep 25, Oct 24) but windowedSpend keys are (Sep 1, Sep 30)
        // clipped per month. Match by containment: pick the window whose
        // [start, end] range fully contains displayedWindow.
        val matchedWindow = windowedSpend.firstOrNull { ws ->
            !ws.window.start.isAfter(displayedWindow.start) &&
                !ws.window.end.isBefore(displayedWindow.end)
        } ?: windowedSpend.firstOrNull { ws ->
            // Fallback: pick the window with the largest overlap.
            val overlapStart = maxOf(ws.window.start, displayedWindow.start)
            val overlapEnd = minOf(ws.window.end, displayedWindow.end)
            !overlapStart.isAfter(overlapEnd)
        }
        val txsInDisplay = matchedWindow?.transactions
            ?: getTransactionsForOverlappingWindows(group.budget.id, windowedSpend, displayedWindow)
            ?: emptyList()
        val convertedTotalActual = getBudgetWindowFilteredSpend(group, txsInDisplay, displayCurrency, baseCurrency, parentOf)

        // previousWindows: Weekly historical only. The displayed window
        // is the budget's own current window; older per-week windows
        // (in the same month) become the sub-list.
        val previous = if (budget.periodType == BudgetPeriodType.WEEKLY) {
            windowedSpend
                .filter { !it.window.overlaps(currentWindow) }
                .map { 
                    PastWindowSpending(
                        window = it.window, 
                        spent = getBudgetWindowFilteredSpend(group, it.transactions, displayCurrency, baseCurrency, parentOf),
                        capDate = it.window.end,
                        isLive = false
                    )
                }
        } else emptyList()

        val daysElapsed: Int
        val daysRemaining: Int
        if (isCurrentMonth) {
            daysElapsed = (ChronoUnit.DAYS.between(displayedWindow.start, today).toInt() + 1)
                .coerceIn(1, displayedWindow.days)
            daysRemaining = (ChronoUnit.DAYS.between(today, displayedWindow.end).toInt() + 1)
                .coerceIn(0, displayedWindow.days)
        } else {
            daysElapsed = displayedWindow.days
            daysRemaining = 0
        }

        val categorySpending = if (group.categories.isEmpty()) emptyList() else {
            val (categoryAmounts, categoryLimitBoosts, typeAmounts) = com.pennywiseai.tracker.data.repository.aggregateBudgetCategorySpending(
                transactions = txsInDisplay,
                convertSplit = { fromCurrency, amount ->
                    currencyConversionService.convertAmountOrNull(amount, fromCurrency, displayCurrency)
                },
                convertIncome = { tx ->
                    currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)
                },
                parentOf = if (budget.rolloverEnabled) group.lineParents(parentOf) else parentOf
            )
            val days = displayedWindow.days.coerceAtLeast(1)
            group.categories.map { cat ->
                val actual = if (cat.matchType != null) {
                    typeAmounts[cat.matchType] ?: BigDecimal.ZERO
                } else {
                    categoryAmounts[cat.categoryName] ?: BigDecimal.ZERO
                }
                val boost = if (cat.matchType != null) BigDecimal.ZERO
                    else categoryLimitBoosts[cat.categoryName] ?: BigDecimal.ZERO
                val convertedBudget = currencyConversionService.convertAmountOrNull(
                    cat.budgetAmount, baseCurrency, displayCurrency
                ) ?: BigDecimal.ZERO
                val effectiveBudget = convertedBudget + boost
                val pctUsed = if (effectiveBudget > BigDecimal.ZERO) {
                    (actual.toFloat() / effectiveBudget.toFloat() * 100f).coerceAtLeast(0f)
                } else 0f
                val dailySpend = if (actual > BigDecimal.ZERO) {
                    actual.divide(BigDecimal(days), 0, RoundingMode.HALF_UP)
                } else BigDecimal.ZERO

                com.pennywiseai.tracker.data.repository.BudgetCategorySpending(
                    categoryName = cat.categoryName,
                    budgetAmount = effectiveBudget,
                    actualAmount = actual,
                    percentageUsed = pctUsed,
                    dailySpend = dailySpend
                )
            }.filter { it.actualAmount > BigDecimal.ZERO }.sortedByDescending { it.actualAmount }
        }

        val convertedTotalBudget = carry.appliedTo(
            if (group.budget.limitAmount > BigDecimal.ZERO) {
                currencyConversionService.convertAmountOrNull(
                    group.budget.limitAmount, baseCurrency, displayCurrency
                ) ?: BigDecimal.ZERO
            } else {
                categorySpending.fold(BigDecimal.ZERO) { acc, c -> acc + c.budgetAmount }
            }
        )

        val remaining = convertedTotalBudget - convertedTotalActual
        val pctUsed = budgetPercentUsed(convertedTotalActual, convertedTotalBudget, carry.amount.amount)
        val dailyAllowance = if (daysRemaining > 0 && remaining > BigDecimal.ZERO) {
            remaining.divide(BigDecimal(daysRemaining), 0, RoundingMode.HALF_UP)
        } else BigDecimal.ZERO

        suspend fun buildGroupPace(
            categoryNames: Set<String>?,
            matchTypes: Set<String>,
            groupBudget: BigDecimal
        ): Pair<List<Double>, List<Double>> {
            if (daysElapsed < 1) return emptyList<Double>() to emptyList()
            val effectiveDays = daysElapsed
            val dailyAmounts = DoubleArray(displayedWindow.days)
            
            for (rawWithSplits in txsInDisplay) {
                val txWithSplits = rawWithSplits.forTotals() ?: continue
                val tx = txWithSplits.transaction
                if (tx.transactionType == com.pennywiseai.tracker.data.database.entity.TransactionType.INCOME ||
                    tx.transactionType == com.pennywiseai.tracker.data.database.entity.TransactionType.TRANSFER
                ) continue
                val dayIndex = (java.time.temporal.ChronoUnit.DAYS.between(displayedWindow.start, tx.dateTime.toLocalDate()).toInt())
                    .coerceIn(0, displayedWindow.days - 1)
                
                // Skip the whole txn if its currency has no rate — face value would
                // corrupt the pace chart (#670). Splits share the currency, so if the
                // total is unconvertible the per-category amounts are too.
                val convertedAmount = currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)?.toDouble() ?: continue

                if (tx.transactionType.name in matchTypes) {
                    dailyAmounts[dayIndex] += convertedAmount
                } else if (tx.transactionType !in com.pennywiseai.tracker.data.repository.BudgetGroupRepository.BUDGET_TYPE_BUCKETS) {
                    if (categoryNames == null) {
                        dailyAmounts[dayIndex] += convertedAmount
                    } else {
                        for ((cat, amount) in txWithSplits.getAmountByCategory()) {
                            val catName = cat.ifEmpty { "Others" }
                            if (catName in categoryNames) {
                                currencyConversionService.convertAmountOrNull(amount, tx.currency, displayCurrency)
                                    ?.let { dailyAmounts[dayIndex] += it.toDouble() }
                            }
                        }
                    }
                }
            }
            
            // Subtract Refund (DEDUCT_SPENT) income on the day it occurred.
            for (txWithSplits in txsInDisplay) {
                val tx = txWithSplits.transaction
                if (tx.transactionType != com.pennywiseai.tracker.data.database.entity.TransactionType.INCOME) continue
                if (tx.budgetImpactType != com.pennywiseai.tracker.data.database.entity.BudgetImpactType.DEDUCT_SPENT) continue
                
                val dayIndex = (java.time.temporal.ChronoUnit.DAYS.between(displayedWindow.start, tx.dateTime.toLocalDate()).toInt())
                    .coerceIn(0, displayedWindow.days - 1)
                    
                val convertedAmount = currencyConversionService.convertAmountOrNull(tx.amount, tx.currency, displayCurrency)?.toDouble() ?: continue

                if (categoryNames == null) {
                    dailyAmounts[dayIndex] -= convertedAmount
                } else {
                    for ((cat, amount) in txWithSplits.getAmountByCategory()) {
                        val catName = cat.ifEmpty { "Others" }
                        if (catName in categoryNames) {
                            currencyConversionService.convertAmountOrNull(amount, tx.currency, displayCurrency)
                                ?.let { dailyAmounts[dayIndex] -= it.toDouble() }
                        }
                    }
                }
            }
            
            val cumulative = mutableListOf<Double>()
            var runningTotal = 0.0
            for (i in 0 until effectiveDays) {
                runningTotal += dailyAmounts[i]
                cumulative.add(runningTotal)
            }
            val pace = mutableListOf<Double>()
            if (groupBudget > BigDecimal.ZERO && displayedWindow.days > 0) {
                val dailyPace = groupBudget.toDouble() / displayedWindow.days
                for (i in 0 until effectiveDays) {
                    pace.add(dailyPace * (i + 1))
                }
            }
            return cumulative to pace
        }

        val catNames = if (group.categories.isEmpty()) null else group.categories.filter { it.matchType == null }.map { it.categoryName }.toSet()
        val matchTypes = group.categories.mapNotNull { it.matchType }.toSet()
        val (cumSpending, budgetPace) = buildGroupPace(catNames, matchTypes, convertedTotalBudget)

        return BudgetGroupSpending(
            group = group,
            categorySpending = categorySpending,
            totalBudget = convertedTotalBudget,
            totalActual = convertedTotalActual,
            remaining = remaining,
            percentageUsed = pctUsed,
            dailyAllowance = dailyAllowance,
            daysRemaining = daysRemaining,
            daysElapsed = daysElapsed,
            isTrackingAllExpenses = group.categories.isEmpty(),
            dailyCumulativeSpending = cumSpending,
            dailyBudgetPace = budgetPace,
            windowStart = displayedWindow.start,
            windowEnd = displayedWindow.end,
            windowDays = displayedWindow.days,
            // The unified path only renders the current month, so the
            // displayed window is always live — cap is today.
            displayedCapDate = today,
            displayedIsLive = isCurrentMonth,
            periodType = budget.periodType,
            previousWindows = previous,
            carry = carry.amount.amount,
            carryGap = carry.gap
        )
    }

    fun toggleFilter() {
        _uiState.value = _uiState.value.copy(
            filterByWindowOverlap = !_uiState.value.filterByWindowOverlap
        )
    }

    fun setFilterByWindowOverlap(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(filterByWindowOverlap = enabled)
    }

    fun selectPreviousMonth() {
        _selectedYearMonth.value = selectedYearMonth.value.minusMonths(1)
    }

    fun selectNextMonth() {
        // Don't navigate past the current month — there's no spend data
        // for a future cycle. The chevron button in the UI is disabled
        // when the user is on the current month; this guard is defensive.
        val today = LocalDate.now()
        val current = YearMonth.of(today.year, today.monthValue)
        val next = selectedYearMonth.value.plusMonths(1)
        if (!next.isAfter(current)) {
            _selectedYearMonth.value = next
        }
    }

    fun selectCurrentMonth() {
        _selectedYearMonth.value = YearMonth.now()
    }

    fun deleteGroup(budgetId: Long) {
        viewModelScope.launch {
            budgetGroupRepository.deleteGroup(budgetId)
            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
        }
    }

    fun moveGroupUp(budgetId: Long) {
        viewModelScope.launch {
            budgetGroupRepository.moveGroupUp(budgetId)
            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
        }
    }

    fun moveGroupDown(budgetId: Long) {
        viewModelScope.launch {
            budgetGroupRepository.moveGroupDown(budgetId)
            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
        }
    }

    fun runSmartDefaults() {
        viewModelScope.launch {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            val res = context.inAppLanguage()
            budgetGroupRepository.createSmartDefaults(
                baseCurrency,
                spendingName = res.getString(R.string.budget_group_default_spending),
                fixedCostsName = res.getString(R.string.budget_group_default_fixed_costs),
                investmentsName = res.getString(R.string.budget_group_default_investments)
            )
            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
        }
    }

    fun runFinancialBrainBudgets() {
        viewModelScope.launch {
            val fb = financialBrainRepository.currentState()
            val plan = FinBrainBudgetAllocator.allocate(
                snapshot = fb.snapshot,
                normalizedTransactions = fb.normalizedTransactions,
                expenseCategoryNames = fb.expenseCategoryNames,
                countCreditCardAsExpense = fb.countCreditCardAsExpense
            )
            val targetCurrency = fb.snapshot.currencyCode.ifBlank {
                userPreferencesRepository.baseCurrency.first()
            }
            val res = context.inAppLanguage()
            budgetGroupRepository.createFromFinBrainPlan(
                baseCurrency = targetCurrency,
                spendingName = res.getString(R.string.budget_group_default_spending),
                fixedCostsName = res.getString(R.string.budget_group_default_fixed_costs),
                investmentsName = res.getString(R.string.budget_group_default_investments),
                plan = plan
            )
            com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker.enqueueOneShot(context)
        }
    }

    /**
     * Filter the [BudgetOverallSummary.groups] by the Overlap toggle.
     * When [filterByWindowOverlap] is true, a budget is shown only if any
     * of its resolved windows (against the selected year-month) intersect
     * that month. Weekly always shows (its window is the current week);
     * One-time Nov 5–Dec 4 shows for November and December; Monthly
     * Sep 25–Oct 24 shows for September and October.
     */
    fun visibleGroups(summary: BudgetOverallSummary?, filterByWindowOverlap: Boolean): List<BudgetGroupSpending> {
        if (summary == null) return emptyList()
        if (!filterByWindowOverlap) return summary.groups
        val ym = YearMonth.of(_uiState.value.selectedYear, _uiState.value.selectedMonth)
        val monthStart = ym.atDay(1)
        val monthEnd = ym.atEndOfMonth()
        val monthWindow = com.pennywiseai.tracker.data.repository.BudgetWindow(
            start = monthStart, end = monthEnd, days = monthEnd.dayOfMonth
        )
        return summary.groups.filter { g ->
            val candidate = g.periodType.let { _ ->
                // Use the displayed window + previousWindows to find any
                // overlap with the month. Weekly historical has multiple
                // windows in `previousWindows`; current view has just
                // the displayed window.
                val allWindows = buildList {
                    add(com.pennywiseai.tracker.data.repository.BudgetWindow(
                        start = g.windowStart, end = g.windowEnd, days = g.windowDays
                    ))
                    g.previousWindows.forEach { add(it.window) }
                }
                allWindows.any { it.overlaps(monthWindow) }
            }
            candidate
        }
    }

    // Unused — kept for backwards compat with code that referenced it.
    @Suppress("unused")
    private data class Params(
        val baseCurrency: String,
        val unifiedMode: Boolean,
        val displayCurrency: String,
        val yearMonth: YearMonth
    )

    @Suppress("unused")
    private data class SpendingParams(
        val displayCurrency: String,
        val baseCurrency: String,
        val unifiedMode: Boolean,
        val yearMonth: YearMonth
    )
}
