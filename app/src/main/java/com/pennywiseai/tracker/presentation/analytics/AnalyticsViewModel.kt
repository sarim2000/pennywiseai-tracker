package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.domain.security.AppAuthManager

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.utils.countingTransferPairsOnce
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.AccountOption
import com.pennywiseai.tracker.presentation.common.accountOptions
import com.pennywiseai.tracker.presentation.common.buildProfileAccountKeys
import com.pennywiseai.tracker.presentation.common.filterTransactionsByProfile
import com.pennywiseai.tracker.data.database.entity.expandWithChildren
import com.pennywiseai.tracker.data.database.entity.parentNameOf
import com.pennywiseai.tracker.presentation.common.getCycleAwareDateRange
import com.pennywiseai.tracker.presentation.common.getDateRangeForPeriod
import com.pennywiseai.tracker.presentation.common.isCategoryCompatibleWithType
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.forTotals
import com.pennywiseai.tracker.R
import androidx.annotation.StringRes
import com.pennywiseai.tracker.utils.AppDates
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import androidx.compose.ui.graphics.Color
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.spending.SpendForecast
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import com.pennywiseai.tracker.ui.components.BalancePoint

enum class ChartType { LINE, BAR }

/**
 * The rows an Analytics type view totals: those of [filter]'s types (Spending =
 * expense + card spend, #898), cut to what counts toward totals — loan-linked and
 * analytics-excluded parts drop out (#451, #800); they stay in history and balance.
 *
 * The Income view also drops refunds (INCOME + DEDUCT_SPENT): they offset spending
 * and are netted out of the spend views instead, so counting them as income too
 * would double-count them. Mirrors the Home card (#629).
 */
internal fun analyticsRowsFor(
    rows: List<TransactionWithSplits>,
    typesFilter: Set<TransactionTypeFilter>
): List<TransactionWithSplits> {
    if (typesFilter.isEmpty() || TransactionTypeFilter.ALL in typesFilter) {
        return rows.forTotals().countingTransferPairsOnce { it.transaction }
    }
    val allowedTypes = typesFilter.flatMap { it.transactionTypes ?: emptySet() }.toSet()
    val includesIncome = TransactionTypeFilter.INCOME in typesFilter
    // Typed after forTotals: a loan EMI (#1830) is a transfer stored, an expense counted.
    return rows.forTotals()
        .filter { it.transaction.transactionType in allowedTypes }
        .filter {
            !(includesIncome && typesFilter.size == 1 &&
                it.transaction.budgetImpactType == BudgetImpactType.DEDUCT_SPENT)
        }
        .countingTransferPairsOnce { it.transaction }
}

internal fun analyticsRowsFor(
    rows: List<TransactionWithSplits>,
    filter: TransactionTypeFilter
): List<TransactionWithSplits> =
    analyticsRowsFor(rows, if (filter == TransactionTypeFilter.ALL) emptySet() else setOf(filter))

/** [gross] less [refund], floored at zero: a spend bucket never shows negative spend. */
internal fun netOf(gross: BigDecimal, refund: BigDecimal?): BigDecimal =
    (gross - (refund ?: BigDecimal.ZERO)).coerceAtLeast(BigDecimal.ZERO)

/** Refund value to net off each spend surface, keyed like that surface's rows. */
internal class RefundNetting(
    val total: BigDecimal = BigDecimal.ZERO,
    val byCategory: Map<String, BigDecimal> = emptyMap(),
    /** Keyed "bankName_accountNumber". */
    val byAccount: Map<String, BigDecimal> = emptyMap(),
    val byMerchant: Map<String, BigDecimal> = emptyMap(),
    val byDay: Map<LocalDate, BigDecimal> = emptyMap()
)

/**
 * The type view Analytics opens on. With "count credit card as expense" on, Home's
 * "Spent" is Expense + Card, so open on Spending to show the same figure. Off, open
 * on Expense: those users count the card bill payment instead, and adding card
 * spends would count the same money twice.
 */
internal fun defaultTypeFilter(countCreditCardAsExpense: Boolean): TransactionTypeFilter =
    if (countCreditCardAsExpense) TransactionTypeFilter.SPENDING else TransactionTypeFilter.EXPENSE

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

/**
 * Refunds (INCOME + DEDUCT_SPENT) to net out of a spend view ([TransactionTypeFilter.netsRefunds]:
 * Expense and Spending), so every spend surface (total, category, account, merchant
 * and the trend) agrees with the Home card and the Transactions page, which are net
 * of refunds. Other views get nothing to net.
 */
internal suspend fun refundNetting(
    rows: List<TransactionWithSplits>,
    typesFilter: Set<TransactionTypeFilter>,
    categoryFilter: Set<String>?,
    parentOf: Map<String, String>,
    amountOf: suspend (TransactionEntity) -> BigDecimal?
): RefundNetting {
    val netsRefunds = typesFilter.isEmpty() || TransactionTypeFilter.ALL in typesFilter || typesFilter.any { it.netsRefunds }
    if (!netsRefunds) return RefundNetting()
    var total = BigDecimal.ZERO
    val byCategory = mutableMapOf<String, BigDecimal>()
    val byAccount = mutableMapOf<String, BigDecimal>()
    val byMerchant = mutableMapOf<String, BigDecimal>()
    val byDay = mutableMapOf<LocalDate, BigDecimal>()
    fun <K> MutableMap<K, BigDecimal>.add(key: K, amount: BigDecimal) { this[key] = (this[key] ?: BigDecimal.ZERO) + amount }
    for (tw in rows) {
        val tx = tw.transaction.forTotals() ?: continue
        if (tx.transactionType != TransactionType.INCOME || tx.budgetImpactType != BudgetImpactType.DEDUCT_SPENT) continue
        val rawCategory = (tx.budgetCategory ?: "").ifEmpty { "Others" }
        if (categoryFilter != null && rawCategory !in categoryFilter) continue
        val amount = amountOf(tx) ?: continue
        if (amount <= BigDecimal.ZERO) continue
        total += amount
        byCategory.add(parentOf[rawCategory] ?: rawCategory, amount)
        byAccount.add("${tx.bankName}_${tx.accountNumber}", amount)
        byMerchant.add(tx.merchantName, amount)
        byDay.add(tx.dateTime.toLocalDate(), amount)
    }
    return RefundNetting(total, byCategory, byAccount, byMerchant, byDay)
}

internal suspend fun refundNetting(
    rows: List<TransactionWithSplits>,
    filter: TransactionTypeFilter,
    categoryFilter: Set<String>?,
    parentOf: Map<String, String>,
    amountOf: suspend (TransactionEntity) -> BigDecimal?
): RefundNetting =
    refundNetting(rows, if (filter == TransactionTypeFilter.ALL) emptySet() else setOf(filter), categoryFilter, parentOf, amountOf)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AnalyticsViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
    private val transactionRepository: TransactionRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val profileRepository: ProfileRepository,
    private val categoryRepository: CategoryRepository,
    private val tagRepository: TagRepository,
    private val transactionLinkRepository: com.pennywiseai.tracker.data.repository.TransactionLinkRepository,
    private val ignoredAccountsStore: com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore,
    entitlementGate: com.pennywiseai.tracker.billing.EntitlementGate,
    private val savedStateHandle: androidx.lifecycle.SavedStateHandle,
    private val biometricAuthManager: com.pennywiseai.tracker.domain.security.BiometricAuthManager,
    private val appAuthManager: AppAuthManager
) : ViewModel() {

    val isIncomeHiddenByDefault: StateFlow<Boolean> = userPreferencesRepository.isIncomeHiddenByDefault
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    private val _privacyNonce = MutableStateFlow(0)

    fun refreshPrivacy() {
        _privacyNonce.value += 1
    }

    fun unlockIncome(
        activity: androidx.fragment.app.FragmentActivity,
        onSuccess: () -> Unit = {}
    ) {
        if (com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked) {
            _privacyNonce.value += 1
            onSuccess()
            return
        }
        appAuthManager.authenticate(
            activity = activity,
            title = context.getString(R.string.income_privacy_prompt_title),
            onSuccess = {
                com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked = true
                _privacyNonce.value += 1
                onSuccess()
            },
            onError = { /* ignored */ }
        )
    }

    // The tag and day-of-week groupings are Pro (#422); basic tagging (create /
    // apply / filter-by-tag) stays free.
    val isProEntitled: StateFlow<Boolean> = entitlementGate.isProEntitled

    val linkedSummaryMap: StateFlow<Map<Long, com.pennywiseai.tracker.data.repository.LinkedTransactionSummary>> =
        transactionLinkRepository.observeLinkedSummaryMap()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // name -> hex color for the user's categories (incl. recolored built-ins), so
    // Analytics renders each category in its assigned color instead of gray (#586).
    private val categoryColors: Flow<Map<String, String>> =
        categoryRepository.getAllCategories()
            .map { cats -> cats.associate { it.name to it.color } }

    // Colors plus the sub-category → parent map (#374): Analytics rolls each
    // sub-category into its parent, and a parent filter includes its children.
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
    
    private val _selectedPeriod = MutableStateFlow(TimePeriod.THIS_MONTH)
    val selectedPeriod: StateFlow<TimePeriod> = _selectedPeriod.asStateFlow()

    /** Drives the period chip's date label (#686). */
    val budgetCycleStartDay: StateFlow<Int> = userPreferencesRepository.budgetCycleStartDay
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1)
    
    private var userHasCustomizedTypeFilter = false
    private var userHasCustomizedPeriod = false
    private var userHasCustomizedGranularity = false
    private var userHasCustomizedGroupBy = false
    private var userHasCustomizedCategories = false
    private var userHasCustomizedAccounts = false
    private var userHasCustomizedTags = false

    private val _trendGranularity = MutableStateFlow(TrendGranularity.WEEKLY)
    val trendGranularity: StateFlow<TrendGranularity> = _trendGranularity.asStateFlow()

    private val _typesFilter = MutableStateFlow<Set<TransactionTypeFilter>>(emptySet())
    val typesFilter: StateFlow<Set<TransactionTypeFilter>> = _typesFilter.asStateFlow()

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

    val defaultPeriodFlow: StateFlow<TimePeriod> = userPreferencesRepository.defaultPeriod
        .map { name ->
            try { TimePeriod.valueOf(name) } catch (_: Exception) { TimePeriod.THIS_MONTH }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TimePeriod.THIS_MONTH)

    val defaultTrendGranularityFlow: StateFlow<TrendGranularity> = userPreferencesRepository.defaultTrendGranularity
        .map { name ->
            try { TrendGranularity.valueOf(name) } catch (_: Exception) { TrendGranularity.WEEKLY }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TrendGranularity.WEEKLY)

    val defaultCategories: StateFlow<Set<String>> = userPreferencesRepository.defaultCategories
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val defaultAccounts: StateFlow<Set<String>> = userPreferencesRepository.defaultAccounts
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val defaultTags: StateFlow<Set<String>> = userPreferencesRepository.defaultTags
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val transactionTypeFilter: StateFlow<TransactionTypeFilter> = _typesFilter.map { types ->
        when {
            types.isEmpty() || TransactionTypeFilter.ALL in types -> TransactionTypeFilter.ALL
            types.size == 1 -> types.first()
            types == setOf(TransactionTypeFilter.EXPENSE, TransactionTypeFilter.CREDIT) -> TransactionTypeFilter.SPENDING
            else -> TransactionTypeFilter.ALL
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TransactionTypeFilter.EXPENSE)

    /** The type view Analytics opens on and resets to; follows the card-spend setting. */
    val defaultTypeFilter: StateFlow<TransactionTypeFilter> = userPreferencesRepository.countCreditCardAsExpense
        .map { defaultTypeFilter(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TransactionTypeFilter.EXPENSE)

    private val _selectedCurrency = MutableStateFlow("")
    val selectedCurrency: StateFlow<String> = _selectedCurrency.asStateFlow()

    private val _categoriesFilter = MutableStateFlow<Set<String>?>(null)
    val categoriesFilter: StateFlow<Set<String>?> = _categoriesFilter.asStateFlow()

    val categoryFilter: StateFlow<String?> = _categoriesFilter.map {
        it?.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Account filter — null means "All accounts". Key is "bankName_accountLast4".
    private val _accountsFilter = MutableStateFlow<Set<String>?>(null)
    val accountsFilter: StateFlow<Set<String>?> = _accountsFilter.asStateFlow()

    val accountFilter: StateFlow<String?> = _accountsFilter.map {
        it?.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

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
            ignoredAccountsStore.keysFlow,
            trackingOnlyAccountsStore.keysFlow
        ) { balances, ignored, trackingOnly ->
            val visibleBalances = balances.filter { account ->
                val key = "${account.bankName}_${account.accountLast4}"
                key !in ignored && key !in trackingOnly
            }
            accountOptions(visibleBalances)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isUnifiedMode = MutableStateFlow(false)
    val isUnifiedMode: StateFlow<Boolean> = _isUnifiedMode.asStateFlow()

    private val _groupBy = MutableStateFlow(AnalyticsGroupBy.CATEGORY)

    /**
     * The saved default grouping (#422). A stored Pro grouping falls back to
     * Category while the user isn't Pro (e.g. a lapsed subscription).
     */
    val defaultGroupByFlow: StateFlow<AnalyticsGroupBy> = combine(
        userPreferencesRepository.getAnalyticsGroupBy(),
        isProEntitled
    ) { saved, isPro -> AnalyticsGroupBy.fromSaved(saved).allowedFor(isPro) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AnalyticsGroupBy.CATEGORY)

    /** Active grouping for the current Analytics session (resets to [defaultGroupByFlow]). */
    val groupBy: StateFlow<AnalyticsGroupBy> = combine(
        _groupBy,
        isProEntitled
    ) { selected, isPro -> selected.allowedFor(isPro) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AnalyticsGroupBy.CATEGORY)

    /** Picks a grouping for this session. A Pro one without Pro is ignored; the screen shows the upgrade sheet instead. */
    fun setGroupBy(groupBy: AnalyticsGroupBy) {
        if (groupBy.allowedFor(isProEntitled.value) != groupBy) return
        userHasCustomizedGroupBy = true
        _groupBy.value = groupBy
    }

    private val _selectedChartType = MutableStateFlow(ChartType.LINE)
    val selectedChartType: StateFlow<ChartType> = _selectedChartType.asStateFlow()

    init {
        viewModelScope.launch {
            defaultTypes.collect { defTypes ->
                if (!userHasCustomizedTypeFilter) {
                    _typesFilter.value = defTypes
                }
            }
        }

        viewModelScope.launch {
            defaultPeriodFlow.collect { defPeriod ->
                if (!userHasCustomizedPeriod) {
                    _selectedPeriod.value = defPeriod
                }
            }
        }

        viewModelScope.launch {
            defaultTrendGranularityFlow.collect { defGran ->
                if (!userHasCustomizedGranularity) {
                    _trendGranularity.value = defGran
                }
            }
        }

        viewModelScope.launch {
            defaultGroupByFlow.collect { defGroupBy ->
                if (!userHasCustomizedGroupBy) {
                    _groupBy.value = defGroupBy
                }
            }
        }

        viewModelScope.launch {
            defaultCategories.collect { def ->
                if (!userHasCustomizedCategories) {
                    _categoriesFilter.value = def.ifEmpty { null }
                }
            }
        }

        viewModelScope.launch {
            defaultAccounts.collect { def ->
                if (!userHasCustomizedAccounts) {
                    _accountsFilter.value = def.ifEmpty { null }
                }
            }
        }

        viewModelScope.launch {
            defaultTags.collect { def ->
                if (!userHasCustomizedTags) {
                    _tagsFilter.value = def.ifEmpty { null }
                }
            }
        }

        viewModelScope.launch {
            userPreferencesRepository.getAnalyticsChartType().collect { saved ->
                if (saved != null) {
                    try {
                        _selectedChartType.value = ChartType.valueOf(saved)
                    } catch (_: IllegalArgumentException) { }
                }
            }
        }

        // Load unified mode and baseCurrency preferences
        viewModelScope.launch {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            _selectedCurrency.value = baseCurrency
            combine(
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency
            ) { unifiedMode, displayCurrency ->
                unifiedMode to displayCurrency
            }.collect { (unifiedMode, displayCurrency) ->
                _isUnifiedMode.value = unifiedMode
                if (unifiedMode) {
                    _selectedCurrency.value = displayCurrency
                }
            }
        }
    }

    internal fun wouldProduceSingleBucket(
        period: TimePeriod,
        customRange: Pair<LocalDate, LocalDate>?,
        granularity: TrendGranularity
    ): Boolean = wouldProduceSingleBucket(period, customRange, granularity, budgetCycleStartDay.value)

    fun setTrendGranularity(granularity: TrendGranularity) {
        userHasCustomizedGranularity = true
        _trendGranularity.value = granularity

        val adjustedPeriod = resolveLeastDeviatedPeriod(
            _selectedPeriod.value,
            customDateRange.value,
            granularity,
            budgetCycleStartDay.value
        )
        if (adjustedPeriod != _selectedPeriod.value) {
            savedStateHandle["customDateRange"] = null
            _selectedPeriod.value = adjustedPeriod
        }
    }

    private val _selectedTrendBucket = MutableStateFlow<TrendPeriodBucket?>(null)
    val selectedTrendBucket: StateFlow<TrendPeriodBucket?> = _selectedTrendBucket.asStateFlow()

    fun selectTrendBucket(bucket: TrendPeriodBucket) {
        _selectedTrendBucket.value = bucket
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

    private val filterParamsFlow = combine(
        _trendGranularity,
        _selectedPeriod,
        _customDateRangeEpochDays,
        _typesFilter,
        _selectedCurrency
    ) { granularity, period, customRangeEpochs, typesFilter, currency ->
        TrendFilterParams(granularity, period, customRangeEpochs, typesFilter, currency)
    }

    private val acctParamsFlow = combine(
        _isUnifiedMode,
        accountBalanceRepository.getAllLatestBalances(),
        transactionLinkRepository.observeLinkedSummaryMap(),
        userPreferencesRepository.selectedProfileId,
        _accountsFilter
    ) { isUnified, balances, linkMap, profileId, accountsFilter ->
        TrendAccountParams(isUnified, balances, linkMap, profileId, accountsFilter)
    }

    private val catTagParamsFlow = combine(
        _categoriesFilter,
        _tagsFilter,
        categoryIndex,
        tagRepository.observeTransactionTagNames()
    ) { categoriesFilter, tagsFilter, catIndex, tagMap ->
        TrendCatTagParams(categoriesFilter, tagsFilter, catIndex, tagMap)
    }

    val trendBuckets: StateFlow<List<TrendPeriodBucket>> = combine(
        filterParamsFlow,
        acctParamsFlow,
        catTagParamsFlow
    ) { filterParams, acctParams, catTagParams ->
        FullTrendInputs(filterParams, acctParams, catTagParams)
    }.flatMapLatest { inputs ->
        val period = inputs.filterParams.period
        val customRange = inputs.filterParams.customRangeEpochs?.let { (start, end) ->
            LocalDate.ofEpochDay(start) to LocalDate.ofEpochDay(end)
        }
        val dateRange = if (period == TimePeriod.CUSTOM) {
            customRange ?: getCycleRange(TimePeriod.THIS_MONTH)
        } else if (period.followsBudgetCycle) {
            getCycleRange(period)
        } else {
            getDateRangeForPeriod(period) ?: (LocalDate.now().minusMonths(1) to LocalDate.now())
        }
        val queryStart = if (period == TimePeriod.ALL) LocalDate.now().minusYears(15) else dateRange.first
        val queryEnd = dateRange.second
        transactionRepository.getTransactionsWithSplitsFiltered(queryStart, queryEnd).map { rows ->
            calculateTrendBuckets(
                rows = rows,
                granularity = inputs.filterParams.granularity,
                period = period,
                activeRange = dateRange,
                typesFilter = inputs.filterParams.typesFilter,
                selectedCurrency = inputs.filterParams.currency.ifEmpty { "INR" },
                isUnified = inputs.acctParams.isUnified,
                accountsFilter = inputs.acctParams.accountsFilter,
                tagsFilter = inputs.catTagParams.tagsFilter,
                categoriesFilter = inputs.catTagParams.categoriesFilter,
                profileId = inputs.acctParams.profileId,
                balances = inputs.acctParams.balances,
                linkMap = inputs.acctParams.linkMap,
                tagMap = inputs.catTagParams.tagMap,
                catIndex = inputs.catTagParams.catIndex
            )
        }
    }.onEach { buckets ->
        val current = _selectedTrendBucket.value
        if (current == null || buckets.none { it.id == current.id }) {
            _selectedTrendBucket.value = buckets.lastOrNull()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val multiSeriesTrend: StateFlow<List<MultiSeriesLine>> = combine(trendBuckets, _typesFilter) { buckets, types ->
        if (buckets.isEmpty()) emptyList()
        else {
            val expensePoints = buckets.map { BalancePoint(it.startDate.atStartOfDay(), it.expense, it.currency) }
            val incomePoints = buckets.map { BalancePoint(it.startDate.atStartOfDay(), it.income, it.currency) }
            val investmentPoints = buckets.map { BalancePoint(it.startDate.atStartOfDay(), it.investment, it.currency) }
            val creditPoints = buckets.map { BalancePoint(it.startDate.atStartOfDay(), it.credit, it.currency) }
            val spendingPoints = buckets.map { BalancePoint(it.startDate.atStartOfDay(), it.spending, it.currency) }
            val transferPoints = buckets.map { BalancePoint(it.startDate.atStartOfDay(), it.transfer, it.currency) }

            val allSeries = listOf(
                MultiSeriesLine("Expense", expensePoints, Color(0xFF6750A4)),
                MultiSeriesLine("Income", incomePoints, Color(0xFF4CAF50)),
                MultiSeriesLine("Investments", investmentPoints, Color(0xFF9E9E9E)),
                MultiSeriesLine("Credit", creditPoints, Color(0xFF009688)),
                MultiSeriesLine("Spending", spendingPoints, Color(0xFFFF9800)),
                MultiSeriesLine("Transfer", transferPoints, Color(0xFFB0BEC5))
            )
            if (types.isEmpty() || TransactionTypeFilter.ALL in types) {
                allSeries
            } else {
                val filtered = allSeries.filter { line ->
                    when (line.label) {
                        "Expense" -> TransactionTypeFilter.EXPENSE in types
                        "Income" -> TransactionTypeFilter.INCOME in types
                        "Investments" -> TransactionTypeFilter.INVESTMENT in types
                        "Credit" -> TransactionTypeFilter.CREDIT in types
                        "Spending" -> TransactionTypeFilter.SPENDING in types
                        "Transfer" -> TransactionTypeFilter.TRANSFER in types
                        else -> false
                    }
                }
                if (filtered.isNotEmpty()) filtered else allSeries
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cumulativeState: StateFlow<CumulativeSeriesState> = combine(
        combine(
            _selectedPeriod,
            budgetCycleStartDay,
            _customDateRangeEpochDays,
            _typesFilter,
            _selectedCurrency
        ) { period, _, customRangeEpochs, typesFilter, currency ->
            TrendFilterParams(TrendGranularity.MONTHLY, period, customRangeEpochs, typesFilter, currency)
        },
        acctParamsFlow,
        catTagParamsFlow,
        combine(isIncomeHiddenByDefault, _privacyNonce) { hiddenByDefault, _ -> hiddenByDefault }
    ) { filterParams, acctParams, catTagParams, hiddenByDefault ->
        CumulativeInputs(filterParams, acctParams, catTagParams, hiddenByDefault)
    }.flatMapLatest { inputs ->
        val period = inputs.filterParams.period
        val customRange = inputs.filterParams.customRangeEpochs?.let { (start, end) ->
            LocalDate.ofEpochDay(start) to LocalDate.ofEpochDay(end)
        }
        val dateRange = if (period == TimePeriod.CUSTOM) {
            customRange ?: getCycleRange(TimePeriod.THIS_MONTH)
        } else if (period.followsBudgetCycle) {
            getCycleRange(period)
        } else {
            getDateRangeForPeriod(period) ?: (LocalDate.now().minusMonths(1) to LocalDate.now())
        }
        val queryStart = LocalDate.of(1970, 1, 1)
        val queryEnd = dateRange.second
        val isUnified = inputs.acctParams.isUnified
        val selectedCurrency = inputs.filterParams.currency.ifEmpty { "INR" }
        val rowsFlow = if (isUnified) {
            transactionRepository.getTransactionsWithSplitsFiltered(queryStart, queryEnd)
        } else {
            transactionRepository.getTransactionsWithSplitsFiltered(queryStart, queryEnd, selectedCurrency)
        }
        rowsFlow.map { rows ->
            val hiddenAccountKeys = ignoredAccountsStore.keys() + trackingOnlyAccountsStore.keys()
            val isIncomeMasked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(inputs.isIncomeHiddenByDefault)
            buildCumulativeSeries(
                rows = rows,
                period = period,
                activeRange = dateRange,
                typesFilter = inputs.filterParams.typesFilter,
                selectedCurrency = selectedCurrency,
                isUnified = isUnified,
                accountsFilter = inputs.acctParams.accountsFilter,
                tagsFilter = inputs.catTagParams.tagsFilter,
                categoriesFilter = inputs.catTagParams.categoriesFilter,
                profileId = inputs.acctParams.profileId,
                balances = inputs.acctParams.balances,
                linkMap = inputs.acctParams.linkMap,
                tagMap = inputs.catTagParams.tagMap,
                allCategories = inputs.catTagParams.catIndex.all,
                hiddenAccountKeys = hiddenAccountKeys,
                isIncomeMasked = isIncomeMasked,
                convertAmountOrNull = { amt, from, to ->
                    currencyConversionService.convertAmountOrNull(amt, from, to)
                }
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = CumulativeSeriesState(isLoading = true)
    )

    private val _availableCurrencies = MutableStateFlow<List<String>>(emptyList())
    val availableCurrencies: StateFlow<List<String>> = _availableCurrencies.asStateFlow()

    // Reactive UI state that automatically updates when any filter changes
    // Uses flatMapLatest to cancel previous data loads when filters change (prevents race conditions)
    val uiState: StateFlow<AnalyticsUiState> = combine(
        // Re-emit the period when the cycle start day changes so the data
        // reloads along with the chip label (#686).
        combine(_selectedPeriod, budgetCycleStartDay) { period, _ -> period },
        customDateRange,
        _typesFilter,
        _selectedCurrency,
        combine(_isUnifiedMode, _categoriesFilter, selectedProfileId, _accountsFilter, _tagsFilter) { u, c, p, a, t ->
            UnifiedCatProfileAccount(u, c, p, a, t)
        }
    ) { period, customRange, typesFilter, currency, extra ->
        FilterState(
            period,
            customRange,
            typesFilter,
            currency,
            extra.isUnified,
            extra.categoriesFilter,
            extra.profileId,
            extra.accountsFilter,
            extra.tagsFilter
        )
    }.combine(accountBalanceRepository.getAllLatestBalances()) { fs, balances ->
        fs to balances
    }.combine(categoryIndex) { (fs, balances), index ->
        Triple(fs, balances, index)
    }.combine(tagRepository.observeTransactionTagNames()) { triple, tagMap ->
        triple to tagMap
    }.combine(transactionLinkRepository.observeLinkedSummaryMap()) { (triple, tagMap), linkMap ->
        Triple(triple, tagMap, linkMap)
    }.flatMapLatest { (triple, tagMap, linkMap) ->
        val (filterState, balances, catIndex) = triple
        val categoryColorMap = catIndex.colors
        // Roll sub-categories into their parent — except when the user filtered
        // on a sub-category itself: then the row should be that leaf, not its parent.
        // Only the selected sub-category is exempt; other children (e.g. the
        // Groceries half of a Coffee/Groceries split) still roll into their parent.
        val parentOf = catIndex.parentOf - (filterState.categoriesFilter ?: emptySet())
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

        if (dateRange == null) {
            // No valid date range, return empty state
            flowOf(AnalyticsUiState(isLoading = false))
        } else {
            // Scope a loaded transaction list to the selected profile and exclude
            // hidden accounts (mirrors the Home screen's account scoping).
            fun scopeTransactions(
                txs: List<TransactionWithSplits>
            ): List<TransactionWithSplits> {
                val hidden = ignoredAccountsStore.keys() + trackingOnlyAccountsStore.keys()
                val profileKeys = buildProfileAccountKeys(balances)
                val keptIds = filterTransactionsByProfile(
                    txs.map { it.transaction },
                    filterState.profileId,
                    profileKeys
                ).mapTo(HashSet()) { it.id }
                val accounts = filterState.accountsFilter
                val tags = filterState.tagsFilter
                return txs.filter { tw ->
                    val txAccountKey =
                        "${tw.transaction.bankName}_${tw.transaction.accountNumber}"
                    val matchesAccount = accounts.isNullOrEmpty() || txAccountKey in accounts
                    val matchesTag = tags.isNullOrEmpty() || (tagMap[tw.transaction.id]?.any { it in tags } == true)
                    tw.transaction.id in keptIds &&
                        txAccountKey !in hidden &&
                        matchesAccount &&
                        matchesTag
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

                // Auto-select primary currency if not already selected or if current currency no longer exists
                val currentSelectedCurrency = filterState.currency
                if (!allCurrencies.contains(currentSelectedCurrency) && allCurrencies.isNotEmpty()) {
                    val baseCurrency = _selectedCurrency.value.ifEmpty { allCurrencies.first() }
                    _selectedCurrency.value = if (allCurrencies.contains(baseCurrency)) baseCurrency else allCurrencies.first()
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
                    analyticsRowsFor(allTransactionsWithSplits, filterState.typesFilter)

                // Compute available categories BEFORE applying category filter
                val allCategoryNames = filteredTransactionsWithSplits
                    .map { txWithSplits -> txWithSplits.getAmountByCategory().keys }
                    .flatten()
                    .map { it.ifEmpty { "Others" } }
                    .distinct()
                    .sorted()

                // Apply category filter
                // A parent category filter includes its sub-categories (#374).
                val categoryFilterSet = filterState.categoriesFilter?.let { catIndex.all.expandWithChildren(it.toList()) }
                val categoryFilteredWithSplits = categoryFilterSet?.let { set ->
                    filteredTransactionsWithSplits.filter { txWithSplits ->
                        txWithSplits.getAmountByCategory().keys
                            .map { it.ifEmpty { "Others" } }
                            .any { it in set }
                    }
                } ?: filteredTransactionsWithSplits

                val filteredTransactions = categoryFilteredWithSplits.map { it.transaction }
                val displayCurrency = _selectedCurrency.value

                // Calculate total — convert if unified mode
                var totalSpending = BigDecimal.ZERO
                // In unified mode, count only rows that actually converted, so the
                // count and average stay consistent with totalSpending rather than
                // including rows whose amount was skipped (#670).
                var unifiedConvertedCount = 0
                if (isUnified) {
                    for (tx in filteredTransactions) {
                        val summary = linkMap[tx.id]
                        val effective = if (summary != null) {
                            when (tx.transactionType) {
                                TransactionType.INCOME -> summary.netIncome(tx.amount)
                                TransactionType.EXPENSE, TransactionType.CREDIT ->
                                    summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                                else -> tx.amount
                            }
                        } else tx.amount
                        // No known rate ever → leave the row out; face-valuing a
                        // foreign amount into displayCurrency corrupts the total (#670).
                        totalSpending += currencyConversionService
                            .convertAmountOrNull(effective, tx.currency, displayCurrency) ?: continue
                        unifiedConvertedCount++
                    }
                } else {
                    totalSpending = filteredTransactions.sumOf { tx ->
                        val summary = linkMap[tx.id]
                        if (summary != null) {
                            when (tx.transactionType) {
                                TransactionType.INCOME -> summary.netIncome(tx.amount)
                                TransactionType.EXPENSE, TransactionType.CREDIT ->
                                    summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                                else -> tx.amount
                            }
                        } else tx.amount
                    }
                }
                val effectiveCount = if (isUnified) unifiedConvertedCount else filteredTransactions.size

                // Build category breakdown considering splits
                val categoryAmounts = mutableMapOf<String, BigDecimal>()
                val categoryTransactionCounts = mutableMapOf<String, Int>()

                for (txWithSplits in categoryFilteredWithSplits) {
                    val fromCurrency = txWithSplits.transaction.currency
                    val summary = linkMap[txWithSplits.transaction.id]
                    txWithSplits.getAmountByCategory(summary).forEach { (category, amount) ->
                        // Sub-categories roll up into their parent row (#374).
                        val categoryName = category.ifEmpty { "Others" }.let { parentOf[it] ?: it }
                        val converted = if (isUnified) {
                            currencyConversionService.convertAmountOrNull(amount, fromCurrency, displayCurrency)
                                ?: return@forEach // never-rated pair — skip, don't face-value (#670)
                        } else {
                            amount
                        }
                        categoryAmounts[categoryName] = (categoryAmounts[categoryName] ?: BigDecimal.ZERO) + converted
                        categoryTransactionCounts[categoryName] = (categoryTransactionCounts[categoryName] ?: 0) + 1
                    }
                }

                // Net refunds out of the spend views (Expense, Spending) — see [refundNetting].
                val refunds = refundNetting(
                    allTransactionsWithSplits, filterState.typesFilter, categoryFilterSet, parentOf
                ) { tx ->
                    val summary = linkMap[tx.id]
                    val effective = if (summary != null) {
                        summary.netIncome(tx.amount)
                    } else tx.amount
                    if (isUnified) {
                        // never-rated pair → null: skip, don't face-value (#670)
                        currencyConversionService.convertAmountOrNull(effective, tx.currency, displayCurrency)
                    } else effective
                }
                refunds.byCategory.forEach { (category, refund) ->
                    categoryAmounts[category] = netOf(categoryAmounts[category] ?: BigDecimal.ZERO, refund)
                }
                val netsRefunds = filterState.typesFilter.isEmpty() || filterState.typesFilter.any { it.netsRefunds }
                if (netsRefunds) totalSpending = netOf(totalSpending, refunds.total)
                // Total refund value netted off the headline total. Used to explain the
                // gap when the per-category floor leaves the bars summing above the total (#704).
                val refundNettedTotal = refunds.total

                val categoryBreakdown = categoryAmounts.map { (categoryName, categoryTotal) ->
                    val catEntity = catIndex.all.firstOrNull { it.name.equals(categoryName, ignoreCase = true) }
                    val isCatSensitive = catEntity?.isIncome == true || catEntity?.isInvestment == true
                    CategoryData(
                        name = categoryName,
                        amount = categoryTotal,
                        // Clamp at 100%: when an over-refund pushes the total below a
                        // category's floored spend, the raw ratio can exceed 100%, which
                        // reads as nonsensical. A category is never "more than all spending".
                        percentage = if (totalSpending > BigDecimal.ZERO) {
                            (categoryTotal.divide(totalSpending, 4, java.math.RoundingMode.HALF_UP) * BigDecimal(100)).toFloat().coerceAtMost(100f)
                        } else 0f,
                        transactionCount = categoryTransactionCounts[categoryName] ?: 0,
                        color = categoryColorMap[categoryName],
                        isSensitive = isCatSensitive
                    )
                }.sortedByDescending { it.amount }

                // When refunds over-net a category, its bar floors at zero while the full
                // refund still comes off the total — so the bars can sum above the headline
                // total. Surface the netted refund only when that actually happens, so the
                // UI can explain why the "Spending by category" bars don't add up (#704).
                val categorySum = categoryBreakdown.fold(BigDecimal.ZERO) { acc, c -> acc + c.amount }
                val refundNettedFromTotal =
                    if (refundNettedTotal > BigDecimal.ZERO && categorySum > totalSpending) refundNettedTotal
                    else BigDecimal.ZERO

                // Every counted row with its amount in the view's currency, converted
                // once for the tag, account and weekday groups (#422). Unified mode
                // leaves out a never-rated pair rather than face-value it (#670).
                val counted = filteredTransactions.mapNotNull { tx ->
                    val summary = linkMap[tx.id]
                    val effective = if (summary != null) {
                        when (tx.transactionType) {
                            TransactionType.INCOME -> summary.netIncome(tx.amount)
                            TransactionType.EXPENSE, TransactionType.CREDIT ->
                                summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                            else -> tx.amount
                        }
                    } else tx.amount
                    if (isUnified) {
                        currencyConversionService.convertAmountOrNull(effective, tx.currency, displayCurrency)
                            ?.let { CountedRow(tx, Money(it, displayCurrency)) }
                    } else {
                        CountedRow(tx, Money(effective, tx.currency))
                    }
                }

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

                // Group by merchant — convert if unified
                val merchantBreakdown = filteredTransactions
                    .groupBy { it.merchantName }
                    .entries
                    .map { (merchant, txns) ->
                        var convertedCount = 0
                        val gross = if (isUnified) {
                            var sum = BigDecimal.ZERO
                            for (tx in txns) {
                                val summary = linkMap[tx.id]
                                val effective = if (summary != null) {
                                    when (tx.transactionType) {
                                        TransactionType.INCOME -> summary.netIncome(tx.amount)
                                        TransactionType.EXPENSE, TransactionType.CREDIT ->
                                            summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                                        else -> tx.amount
                                    }
                                } else tx.amount
                                sum += currencyConversionService
                                    .convertAmountOrNull(effective, tx.currency, displayCurrency) ?: continue
                                convertedCount++
                            }
                            sum
                        } else {
                            convertedCount = txns.size
                            txns.sumOf { tx ->
                                val summary = linkMap[tx.id]
                                if (summary != null) {
                                    when (tx.transactionType) {
                                        TransactionType.INCOME -> summary.netIncome(tx.amount)
                                        TransactionType.EXPENSE, TransactionType.CREDIT ->
                                            summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                                        else -> tx.amount
                                    }
                                } else tx.amount
                            }
                        }
                        // Net any refund that carries this merchant's name (floored at zero).
                        val merchantAmount = netOf(gross, refunds.byMerchant[merchant])
                        val isMerchantSensitive = txns.all {
                            it.transactionType == TransactionType.INCOME || it.transactionType == TransactionType.INVESTMENT
                        }
                        MerchantData(
                            name = merchant,
                            amount = merchantAmount,
                            // Count only converted rows so it matches the amount (#670).
                            transactionCount = convertedCount,
                            isSubscription = txns.any { it.isRecurring },
                            isSensitive = isMerchantSensitive
                        )
                    }
                    .sortedByDescending { it.amount }
                    .take(10)

                // Group by account. Labels prefer the alias, as the account filter does.
                val accountLabels = accountOptions(balances).associate { it.key to it.label }
                val accountBreakdown = groupTotals(counted) { listOf(accountKeyOf(it)) }
                    .map { (accountKey, group) ->
                        // Net refunds credited back to this account (floored at zero) so
                        // the account total — and its % of the net grand total — stay sane.
                        val accountAmount = netOf(group.amountIn(displayCurrency), refunds.byAccount[accountKey])
                        AccountBreakdownData(
                            key = accountKey,
                            label = accountLabelFor(accountKey, group.rows.first().tx, accountLabels),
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

                // Calculate average amount — divide by the converted count so the
                // average isn't dragged down by rows excluded from totalSpending (#670).
                val averageAmount = if (effectiveCount > 0) {
                    totalSpending.divide(BigDecimal(effectiveCount), 2, java.math.RoundingMode.HALF_UP)
                } else {
                    BigDecimal.ZERO
                }

                // Get top category info
                val topCategory = categoryBreakdown.firstOrNull()

                // Month-end forecast: this cycle only, in a spend view. "Usual" re-runs this
                // view's total (same filters, refunds netted) over the previous cycles.
                val forecast = if (filterState.period == TimePeriod.THIS_MONTH && netsRefunds) {
                    val startDay = userPreferencesRepository.getBudgetCycleStartDay()
                    val previous = generateSequence(BudgetCycle.previousCycle(dateRange, startDay)) {
                        BudgetCycle.previousCycle(it, startDay)
                    }.take(SpendForecast.USUAL_PERIODS).toList().map { (start, end) ->
                        val rows = scopeTransactions(
                            if (isUnified) {
                                transactionRepository.getTransactionsWithSplitsFiltered(start, end).first()
                            } else {
                                transactionRepository.getTransactionsWithSplitsFiltered(start, end, displayCurrency).first()
                            }
                        )
                        if (rows.isEmpty()) null else netSpend(rows, filterState.typesFilter, categoryFilterSet, parentOf, isUnified, displayCurrency, linkMap)
                    }
                    SpendForecast.of(totalSpending, displayCurrency, dateRange.first, dateRange.second, LocalDate.now(), previous)
                } else null

                val activeTypes = filterState.typesFilter
                val compatibleDefinedCats = catIndex.all.filter { cat ->
                    activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes || activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
                }.map { it.name }
                val availableCategories = (allCategoryNames + compatibleDefinedCats).distinct().sorted()

                AnalyticsUiState(
                    totalSpending = totalSpending,
                    categoryBreakdown = categoryBreakdown,
                    topMerchants = merchantBreakdown,
                    transactionCount = effectiveCount,
                    averageAmount = averageAmount,
                    topCategory = topCategory?.name,
                    topCategoryPercentage = topCategory?.percentage ?: 0f,
                    currency = displayCurrency,
                    isLoading = false,
                    spendingTrend = calculateSpendingTrend(
                        filteredTransactions, dateRange.first, dateRange.second, isUnified, displayCurrency, refunds.byDay, linkMap
                    ),
                    availableCategories = availableCategories,
                    refundNettedFromTotal = refundNettedFromTotal,
                    accountBreakdown = accountBreakdown,
                    tagBreakdown = tagBreakdown,
                    tagsOverlap = tagsOverlap,
                    dayOfWeekBreakdown = dayOfWeekBreakdown,
                    forecast = forecast
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AnalyticsUiState(isLoading = true)
    )

    /** A view's headline total over [rows] (already scoped), computed like totalSpending. */
    private suspend fun netSpend(
        rows: List<TransactionWithSplits>,
        typesFilter: Set<TransactionTypeFilter>,
        categoryFilter: Set<String>?,
        parentOf: Map<String, String>,
        isUnified: Boolean,
        displayCurrency: String,
        linkedSummaryMap: Map<Long, com.pennywiseai.tracker.data.repository.LinkedTransactionSummary> = emptyMap()
    ): BigDecimal {
        val amountOf: suspend (TransactionEntity) -> BigDecimal? = { tx ->
            val summary = linkedSummaryMap[tx.id]
            val effective = if (summary != null) {
                when (tx.transactionType) {
                    TransactionType.INCOME -> summary.netIncome(tx.amount)
                    TransactionType.EXPENSE, TransactionType.CREDIT ->
                        summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                    else -> tx.amount
                }
            } else tx.amount
            if (isUnified) currencyConversionService.convertAmountOrNull(effective, tx.currency, displayCurrency)
            else effective
        }
        var total = BigDecimal.ZERO
        for (tw in analyticsRowsFor(rows, typesFilter)) {
            val summary = linkedSummaryMap[tw.transaction.id]
            if (categoryFilter != null &&
                tw.getAmountByCategory(summary).keys.none { it.ifEmpty { "Others" } in categoryFilter }
            ) continue
            total += amountOf(tw.transaction) ?: continue // never-rated pair (#670)
        }
        return netOf(total, refundNetting(rows, typesFilter, categoryFilter, parentOf, amountOf).total)
    }

    fun selectPeriod(period: TimePeriod) {
        userHasCustomizedPeriod = true
        _selectedPeriod.value = period
        savedStateHandle["customDateRange"] = null

        _trendGranularity.value = resolveLeastDeviatedGranularity(
            period,
            null,
            _trendGranularity.value,
            budgetCycleStartDay.value
        )
    }

    fun toggleType(type: TransactionTypeFilter) {
        userHasCustomizedTypeFilter = true
        val current = _typesFilter.value
        val next = if (type in current) current - type else current + type
        _typesFilter.value = next
        pruneIncompatibleCategories(next)
    }

    fun clearTypeFilter() {
        userHasCustomizedTypeFilter = true
        _typesFilter.value = emptySet()
        pruneIncompatibleCategories(emptySet())
    }

    /** Back to the default view, which follows defaultTypes. */
    fun resetTransactionTypeFilter() {
        userHasCustomizedTypeFilter = false
        val next = defaultTypes.value
        _typesFilter.value = next
        pruneIncompatibleCategories(next)
    }

    fun resetFilters() {
        userHasCustomizedTypeFilter = false
        userHasCustomizedPeriod = false
        userHasCustomizedGranularity = false
        userHasCustomizedGroupBy = false
        userHasCustomizedCategories = false
        userHasCustomizedAccounts = false
        userHasCustomizedTags = false
        val nextTypes = defaultTypes.value
        _typesFilter.value = nextTypes
        pruneIncompatibleCategories(nextTypes)
        val defP = defaultPeriodFlow.value
        val defG = defaultTrendGranularityFlow.value
        _selectedPeriod.value = defP
        _trendGranularity.value = resolveLeastDeviatedGranularity(defP, null, defG, budgetCycleStartDay.value)
        _groupBy.value = defaultGroupByFlow.value
        savedStateHandle["customDateRange"] = null
        _categoriesFilter.value = defaultCategories.value.ifEmpty { null }
        _accountsFilter.value = defaultAccounts.value.ifEmpty { null }
        _tagsFilter.value = defaultTags.value.ifEmpty { null }
        viewModelScope.launch {
            userPreferencesRepository.updateSelectedProfileId(null)
        }
    }

    fun saveFiltersAsDefault() {
        userHasCustomizedTypeFilter = false
        userHasCustomizedPeriod = false
        userHasCustomizedGroupBy = false
        userHasCustomizedCategories = false
        userHasCustomizedAccounts = false
        userHasCustomizedTags = false
        viewModelScope.launch {
            if (_selectedPeriod.value != TimePeriod.CUSTOM) {
                userPreferencesRepository.updateDefaultPeriod(_selectedPeriod.value.name)
            }
            userPreferencesRepository.saveAnalyticsGroupBy(_groupBy.value.name)
            val typesToSave = if (_typesFilter.value.isEmpty() || TransactionTypeFilter.ALL in _typesFilter.value) {
                setOf("ALL")
            } else {
                _typesFilter.value.map { it.name }.toSet()
            }
            userPreferencesRepository.updateDefaultTransactionTypes(typesToSave)
            userPreferencesRepository.updateDefaultCategories(_categoriesFilter.value ?: emptySet())
            userPreferencesRepository.updateDefaultAccounts(_accountsFilter.value ?: emptySet())
            userPreferencesRepository.updateDefaultTags(_tagsFilter.value ?: emptySet())
        }
    }

    fun saveDefaultTrendGranularity(granularity: TrendGranularity) {
        userHasCustomizedGranularity = false
        viewModelScope.launch {
            userPreferencesRepository.updateDefaultTrendGranularity(granularity.name)
        }
    }

    fun setTransactionTypeFilter(filter: TransactionTypeFilter) {
        userHasCustomizedTypeFilter = true
        if (filter == TransactionTypeFilter.ALL) {
            _typesFilter.value = emptySet()
            pruneIncompatibleCategories(emptySet())
        } else if (filter == TransactionTypeFilter.SPENDING) {
            val next = setOf(TransactionTypeFilter.EXPENSE, TransactionTypeFilter.CREDIT)
            _typesFilter.value = next
            pruneIncompatibleCategories(next)
        } else {
            val next = setOf(filter)
            _typesFilter.value = next
            pruneIncompatibleCategories(next)
        }
    }

    fun setTypesFilter(types: Set<TransactionTypeFilter>) {
        userHasCustomizedTypeFilter = true
        _typesFilter.value = types
        pruneIncompatibleCategories(types)
    }

    private fun pruneIncompatibleCategories(activeTypes: Set<TransactionTypeFilter>) {
        if (activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes) return
        val currentCats = _categoriesFilter.value ?: return
        viewModelScope.launch {
            val allCats = categoryRepository.getAllCategories().first()
            val compatibleCats = allCats.filter { cat ->
                activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
            }.map { it.name }.toSet()
            val pruned = currentCats.filter { it in compatibleCats || it.equals("Others", ignoreCase = true) }.toSet()
            _categoriesFilter.value = if (pruned.isEmpty() || pruned.size == compatibleCats.size) null else pruned
        }
    }

    fun selectCurrency(currency: String) {
        _selectedCurrency.value = currency
    }

    fun toggleCategory(category: String) {
        userHasCustomizedCategories = true
        val current = _categoriesFilter.value ?: emptySet()
        val next = if (category in current) current - category else current + category
        _categoriesFilter.value = if (next.isEmpty()) null else next
    }

    fun setCategoryFilter(category: String) {
        userHasCustomizedCategories = true
        _categoriesFilter.value = if (category.isBlank()) null else setOf(category)
    }

    fun setCategoriesFilter(categories: Set<String>?) {
        userHasCustomizedCategories = true
        _categoriesFilter.value = categories?.takeIf { it.isNotEmpty() }
    }

    fun clearCategoryFilter() {
        userHasCustomizedCategories = true
        _categoriesFilter.value = null
    }

    fun toggleAccount(accountKey: String) {
        userHasCustomizedAccounts = true
        val current = _accountsFilter.value ?: emptySet()
        val next = if (accountKey in current) current - accountKey else current + accountKey
        _accountsFilter.value = if (next.isEmpty()) null else next
    }

    fun clearAccountFilter() {
        userHasCustomizedAccounts = true
        _accountsFilter.value = null
    }

    /** Sets the account filter; null clears it ("All accounts"). */
    fun setAccountFilter(accountKey: String?) {
        userHasCustomizedAccounts = true
        _accountsFilter.value = accountKey?.takeIf { it.isNotBlank() }?.let { setOf(it) }
    }

    fun setAccountsFilter(accounts: Set<String>?) {
        userHasCustomizedAccounts = true
        _accountsFilter.value = accounts?.takeIf { it.isNotEmpty() }
    }

    fun toggleTag(tag: String) {
        userHasCustomizedTags = true
        val current = _tagsFilter.value ?: emptySet()
        val next = if (tag in current) current - tag else current + tag
        _tagsFilter.value = if (next.isEmpty()) null else next
    }

    fun clearTagFilter() {
        userHasCustomizedTags = true
        _tagsFilter.value = null
    }

    fun setTagFilter(tag: String?) {
        userHasCustomizedTags = true
        _tagsFilter.value = tag?.takeIf { it.isNotBlank() }?.let { setOf(it) }
    }

    fun setTagsFilter(tags: Set<String>?) {
        userHasCustomizedTags = true
        _tagsFilter.value = tags?.takeIf { it.isNotEmpty() }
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
        userHasCustomizedPeriod = true
        // Store as epoch days for process death survival
        savedStateHandle["customDateRange"] = startDate.toEpochDay() to endDate.toEpochDay()
        _selectedPeriod.value = TimePeriod.CUSTOM

        _trendGranularity.value = resolveLeastDeviatedGranularity(
            TimePeriod.CUSTOM,
            startDate to endDate,
            _trendGranularity.value,
            budgetCycleStartDay.value
        )
    }

    /**
     * Clears the custom date range and resets to default period.
     * Always safe to call - ensures we never have CUSTOM period with null dates.
     */
    fun clearCustomDateRange() {
        savedStateHandle["customDateRange"] = null
        // Always reset to a valid period to prevent CUSTOM with null dates
        if (_selectedPeriod.value == TimePeriod.CUSTOM) {
            _selectedPeriod.value = defaultPeriodFlow.value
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

    private suspend fun calculateSpendingTrend(
        transactions: List<com.pennywiseai.tracker.data.database.entity.TransactionEntity>,
        startDate: LocalDate,
        endDate: LocalDate,
        isUnified: Boolean,
        displayCurrency: String,
        refundByDay: Map<LocalDate, BigDecimal> = emptyMap(),
        linkedSummaryMap: Map<Long, com.pennywiseai.tracker.data.repository.LinkedTransactionSummary> = emptyMap()
    ): List<BalancePoint> {
        val selectedPeriod = _selectedPeriod.value
        val trend = mutableListOf<BalancePoint>()
        // In unified mode the list is multi-currency, so the points are denominated
        // in displayCurrency (each amount converted below). In native mode the list
        // is already single-currency.
        val currency = if (isUnified) {
            displayCurrency
        } else {
            transactions.firstOrNull()?.currency ?: _selectedCurrency.value
        }
        // Pre-convert once (convertAmount is suspend, so it can't run inside the
        // non-suspend map{} below). In unified mode each amount is converted to
        // displayCurrency; in native mode the list is already single-currency.
        val convertedById: Map<Long, Double> = if (isUnified) {
            val byId = HashMap<Long, Double>(transactions.size)
            for (tx in transactions) {
                // Absent from the map = never-rated pair; amountIn treats it as 0
                // so the row is excluded from the trend, matching the totals (#670).
                val summary = linkedSummaryMap[tx.id]
                val effective = if (summary != null) {
                    when (tx.transactionType) {
                        TransactionType.INCOME -> summary.netIncome(tx.amount)
                        TransactionType.EXPENSE, TransactionType.CREDIT ->
                            summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                        else -> tx.amount
                    }
                } else tx.amount
                val converted = currencyConversionService
                    .convertAmountOrNull(effective, tx.currency, displayCurrency) ?: continue
                byId[tx.id] = converted.toDouble()
            }
            byId
        } else {
            emptyMap()
        }
        val amountIn: (com.pennywiseai.tracker.data.database.entity.TransactionEntity) -> Double = { tx ->
            if (isUnified) {
                convertedById[tx.id] ?: 0.0
            } else {
                val summary = linkedSummaryMap[tx.id]
                val effective = if (summary != null) {
                    when (tx.transactionType) {
                        TransactionType.INCOME -> summary.netIncome(tx.amount)
                        TransactionType.EXPENSE, TransactionType.CREDIT ->
                            summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                        else -> tx.amount
                    }
                } else tx.amount
                effective.toDouble()
            }
        }
        // Refunds already netted out of the total/category/etc. are passed here as a
        // per-day map and subtracted from each bucket below. Each bucket floors at zero
        // so a refund larger than that bucket's spend can't render a negative point.
        fun refundsInRange(start: LocalDate, end: LocalDate): BigDecimal =
            refundByDay.entries
                .filter { !it.key.isBefore(start) && !it.key.isAfter(end) }
                .fold(BigDecimal.ZERO) { acc, e -> acc + e.value }

        when {
            selectedPeriod == TimePeriod.ALL || selectedPeriod == TimePeriod.CURRENT_FY || selectedPeriod == TimePeriod.LAST_FY -> {
                val actualStartDate = if (selectedPeriod == TimePeriod.ALL && transactions.isNotEmpty()) {
                    val firstTxDate = transactions.minByOrNull { it.dateTime }?.dateTime?.toLocalDate() ?: startDate
                    if (firstTxDate.isAfter(startDate)) firstTxDate.withDayOfMonth(1) else startDate
                } else {
                    startDate
                }

                val yearsInRange = ChronoUnit.YEARS.between(actualStartDate, endDate)
                val aggregateByYear = selectedPeriod == TimePeriod.ALL && yearsInRange >= 2

                if (aggregateByYear) {
                    var currentYear = actualStartDate.withDayOfYear(1)
                    val lastYear = endDate.withDayOfYear(1)
                    while (!currentYear.isAfter(lastYear) && !currentYear.isAfter(LocalDate.now().withDayOfYear(1))) {
                        val endOfYear = currentYear.withDayOfYear(currentYear.lengthOfYear())
                        val totalAmount = transactions.filter {
                            !it.dateTime.toLocalDate().isBefore(currentYear) && !it.dateTime.toLocalDate().isAfter(endOfYear)
                        }.map(amountIn).sum().toBigDecimal()
                            .minus(refundsInRange(currentYear, endOfYear)).coerceAtLeast(BigDecimal.ZERO)
                        trend.add(BalancePoint(timestamp = currentYear.atStartOfDay(), balance = totalAmount, currency = currency))
                        currentYear = currentYear.plusYears(1)
                    }
                } else {
                    var currentMonth = actualStartDate.withDayOfMonth(1)
                    val lastMonth = endDate.withDayOfMonth(1)
                    while (!currentMonth.isAfter(lastMonth) && !currentMonth.isAfter(LocalDate.now().withDayOfMonth(1))) {
                        val endOfMonth = currentMonth.withDayOfMonth(currentMonth.lengthOfMonth())
                        val totalAmount = transactions.filter {
                            !it.dateTime.toLocalDate().isBefore(currentMonth) && !it.dateTime.toLocalDate().isAfter(endOfMonth)
                        }.map(amountIn).sum().toBigDecimal()
                            .minus(refundsInRange(currentMonth, endOfMonth)).coerceAtLeast(BigDecimal.ZERO)
                        trend.add(BalancePoint(timestamp = currentMonth.atStartOfDay(), balance = totalAmount, currency = currency))
                        currentMonth = currentMonth.plusMonths(1)
                    }
                }
            }
            else -> {
                val transactionsByDate = transactions.groupBy { it.dateTime.toLocalDate() }
                var currentDate = startDate
                while (!currentDate.isAfter(endDate) && !currentDate.isAfter(LocalDate.now())) {
                    val totalAmount = ((transactionsByDate[currentDate] ?: emptyList()).map(amountIn).sum().toBigDecimal() -
                        (refundByDay[currentDate] ?: BigDecimal.ZERO)).coerceAtLeast(BigDecimal.ZERO)
                    trend.add(BalancePoint(timestamp = currentDate.atStartOfDay(), balance = totalAmount, currency = currency))
                    currentDate = currentDate.plusDays(1)
                }
            }
        }
        return trend
    }

    private suspend fun calculateTrendBuckets(
        rows: List<TransactionWithSplits>,
        granularity: TrendGranularity,
        period: TimePeriod,
        activeRange: Pair<LocalDate, LocalDate>,
        typesFilter: Set<TransactionTypeFilter>,
        selectedCurrency: String,
        isUnified: Boolean,
        accountsFilter: Set<String>?,
        tagsFilter: Set<String>?,
        categoriesFilter: Set<String>?,
        profileId: Long?,
        balances: List<com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity>,
        linkMap: Map<Long, com.pennywiseai.tracker.data.repository.LinkedTransactionSummary>,
        tagMap: Map<Long, List<String>>,
        catIndex: CategoryIndex
    ): List<TrendPeriodBucket> {
        val hidden = ignoredAccountsStore.keys() + trackingOnlyAccountsStore.keys()
        val profileKeys = buildProfileAccountKeys(balances)
        val keptIds = filterTransactionsByProfile(
            rows.map { it.transaction },
            profileId,
            profileKeys
        ).mapTo(HashSet()) { it.id }

        val categoryFilterSet = categoriesFilter?.let { catIndex.all.expandWithChildren(it.toList()) }

        val scopedRows = rows.filter { tw ->
            val tx = tw.transaction
            val txAccountKey = "${tx.bankName}_${tx.accountNumber}"
            val matchesAccount = accountsFilter.isNullOrEmpty() || txAccountKey in accountsFilter
            val matchesTag = tagsFilter.isNullOrEmpty() || (tagMap[tx.id]?.any { it in tagsFilter } == true)
            val matchesCat = categoryFilterSet == null || tw.getAmountByCategory().keys.map { it.ifEmpty { "Others" } }.any { it in categoryFilterSet }
            tx.id in keptIds &&
                txAccountKey !in hidden &&
                matchesAccount &&
                matchesTag &&
                matchesCat
        }

        val effectiveStart = if (period == TimePeriod.ALL && scopedRows.isNotEmpty()) {
            val firstTxDate = scopedRows.minOfOrNull { it.transaction.dateTime.toLocalDate() } ?: activeRange.first
            if (firstTxDate.isBefore(activeRange.first)) firstTxDate else activeRange.first
        } else {
            activeRange.first
        }
        val effectiveEnd = activeRange.second

        val periods: List<TrendPeriodDef> = when (granularity) {
            TrendGranularity.MONTHLY -> {
                val startYm = YearMonth.from(effectiveStart)
                val endYm = YearMonth.from(effectiveEnd)
                var currentYm = startYm
                val months = mutableListOf<YearMonth>()
                while (!currentYm.isAfter(endYm)) {
                    months.add(currentYm)
                    currentYm = currentYm.plusMonths(1)
                }
                val spansYears = months.firstOrNull()?.year != months.lastOrNull()?.year
                val pattern = if (spansYears) AppDates.pattern("MMM yy") else AppDates.pattern("MMM")
                val fullFmt = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())
                months.map { ym ->
                    TrendPeriodDef(
                        id = ym.toString(),
                        label = ym.format(pattern),
                        fullLabel = ym.format(fullFmt),
                        start = ym.atDay(1),
                        end = ym.atEndOfMonth()
                    )
                }
            }
            TrendGranularity.WEEKLY -> {
                val weekDefs = mutableListOf<TrendPeriodDef>()
                var wStart = effectiveStart.minusDays((effectiveStart.dayOfWeek.value - 1).toLong())
                val wPattern = AppDates.pattern("dd MMM")
                val yPattern = AppDates.pattern("dd MMM yyyy")
                while (!wStart.isAfter(effectiveEnd)) {
                    val wEnd = wStart.plusDays(6)
                    weekDefs.add(
                        TrendPeriodDef(
                            id = "W_$wStart",
                            label = wStart.format(wPattern),
                            fullLabel = "${wStart.format(wPattern)} – ${wEnd.format(yPattern)}",
                            start = wStart,
                            end = wEnd
                        )
                    )
                    wStart = wStart.plusWeeks(1)
                }
                weekDefs
            }
            TrendGranularity.QUARTERLY -> {
                val qDefs = mutableListOf<TrendPeriodDef>()
                var qStart = LocalDate.of(effectiveStart.year, ((effectiveStart.monthValue - 1) / 3) * 3 + 1, 1)
                while (!qStart.isAfter(effectiveEnd)) {
                    val qNum = (qStart.monthValue - 1) / 3 + 1
                    val qEnd = YearMonth.of(qStart.year, qStart.monthValue + 2).atEndOfMonth()
                    qDefs.add(
                        TrendPeriodDef(
                            id = "Q_${qStart.year}_$qNum",
                            label = "Q$qNum '${qStart.year % 100}",
                            fullLabel = "Q$qNum ${qStart.year} (${qStart.format(AppDates.pattern("MMM"))} – ${qEnd.format(AppDates.pattern("MMM"))})",
                            start = qStart,
                            end = qEnd
                        )
                    )
                    qStart = qStart.plusMonths(3)
                }
                qDefs
            }
            TrendGranularity.YEARLY -> {
                val startYear = effectiveStart.year
                val endYear = effectiveEnd.year
                (startYear..endYear).map { y ->
                    TrendPeriodDef(
                        id = "Y_$y",
                        label = y.toString(),
                        fullLabel = "Year $y",
                        start = LocalDate.of(y, 1, 1),
                        end = LocalDate.of(y, 12, 31)
                    )
                }
            }
        }

        val getAmount: suspend (TransactionEntity) -> BigDecimal? = { tx ->
            val summary = linkMap[tx.id]
            val effective = if (summary != null) {
                when (tx.transactionType) {
                    TransactionType.INCOME -> summary.netIncome(tx.amount)
                    TransactionType.EXPENSE, TransactionType.CREDIT ->
                        summary.netExpense(tx.amount).coerceAtLeast(BigDecimal.ZERO)
                    else -> tx.amount
                }
            } else tx.amount

            if (isUnified) {
                currencyConversionService.convertAmountOrNull(effective, tx.currency, selectedCurrency)
            } else if (tx.currency.equals(selectedCurrency, ignoreCase = true)) {
                effective
            } else null
        }

        return periods.map { periodDef ->
            val inPeriod = scopedRows.filter { tw ->
                val d = tw.transaction.dateTime.toLocalDate()
                d in periodDef.start..periodDef.end
            }

            var expenseTotal = BigDecimal.ZERO
            var incomeTotal = BigDecimal.ZERO
            var creditTotal = BigDecimal.ZERO
            var investmentTotal = BigDecimal.ZERO
            var transferTotal = BigDecimal.ZERO

            for (tw in inPeriod) {
                val tx = tw.transaction.forTotals() ?: continue
                val amt = getAmount(tx) ?: continue
                if (amt <= BigDecimal.ZERO) continue

                when (tx.transactionType) {
                    TransactionType.EXPENSE -> expenseTotal += amt
                    TransactionType.CREDIT -> creditTotal += amt
                    TransactionType.INVESTMENT -> investmentTotal += amt
                    TransactionType.TRANSFER -> transferTotal += amt
                    TransactionType.INCOME -> {
                        if (tx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT) {
                            expenseTotal = (expenseTotal - amt).coerceAtLeast(BigDecimal.ZERO)
                        } else {
                            incomeTotal += amt
                        }
                    }
                }
            }

            val spendingTotal = expenseTotal + creditTotal

            TrendPeriodBucket(
                id = periodDef.id,
                label = periodDef.label,
                fullLabel = periodDef.fullLabel,
                startDate = periodDef.start,
                endDate = periodDef.end,
                expense = expenseTotal,
                income = incomeTotal,
                investment = investmentTotal,
                credit = creditTotal,
                spending = spendingTotal,
                transfer = transferTotal,
                currency = selectedCurrency
            )
        }
    }
}

/**
 * Internal state for combining all filter parameters.
 * Used in reactive Flow to trigger data reload when any filter changes.
 */
private data class FilterState(
    val period: TimePeriod,
    val customRange: Pair<LocalDate, LocalDate>?,
    val typesFilter: Set<TransactionTypeFilter>,
    val currency: String,
    val isUnifiedMode: Boolean = false,
    val categoriesFilter: Set<String>? = null,
    val profileId: Long? = null,
    val accountsFilter: Set<String>? = null,
    val tagsFilter: Set<String>? = null
)

/**
 * Helper tuple for combining the unified-mode, category, profile, account, and tag
 * filter flows (Kotlin's [combine] caps at a small arity).
 */
private data class UnifiedCatProfileAccount(
    val isUnified: Boolean,
    val categoriesFilter: Set<String>?,
    val profileId: Long?,
    val accountsFilter: Set<String>?,
    val tagsFilter: Set<String>?
)

data class AnalyticsUiState(
    val totalSpending: BigDecimal = BigDecimal.ZERO,
    val categoryBreakdown: List<CategoryData> = emptyList(),
    val topMerchants: List<MerchantData> = emptyList(),
    val transactionCount: Int = 0,
    val averageAmount: BigDecimal = BigDecimal.ZERO,
    val topCategory: String? = null,
    val topCategoryPercentage: Float = 0f,
    val currency: String = "",
    val isLoading: Boolean = true,
    val spendingTrend: List<BalancePoint> = emptyList(),
    val availableCategories: List<String> = emptyList(),
    // Refund value netted off the total when the per-category floor makes the
    // "Spending by category" bars sum above the headline total (#704). Zero when
    // the bars reconcile; the UI shows an explainer only when this is positive.
    val refundNettedFromTotal: BigDecimal = BigDecimal.ZERO,
    val accountBreakdown: List<AccountBreakdownData> = emptyList(),
    val tagBreakdown: List<TagData> = emptyList(),
    // A counted row carries several tags, so the tag totals can add up to more
    // than the total; the tag view says so in a footnote (#422).
    val tagsOverlap: Boolean = false,
    // Mon–Sun in the locale's week order; reuses TagData's name/amount/share shape.
    val dayOfWeekBreakdown: List<TagData> = emptyList(),
    val forecast: SpendForecast? = null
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
    val isSensitive: Boolean = false
)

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
    val isSubscription: Boolean,
    val isSensitive: Boolean = false
)

data class TrendPeriodBucket(
    val id: String,
    val label: String,
    val fullLabel: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val expense: BigDecimal = BigDecimal.ZERO,
    val income: BigDecimal = BigDecimal.ZERO,
    val investment: BigDecimal = BigDecimal.ZERO,
    val credit: BigDecimal = BigDecimal.ZERO,
    val spending: BigDecimal = BigDecimal.ZERO,
    val transfer: BigDecimal = BigDecimal.ZERO,
    val currency: String
) {
    val spends: BigDecimal get() = expense
}

data class MultiSeriesLine(
    val label: String,
    val points: List<BalancePoint>,
    val color: Color
)

private data class TrendPeriodDef(
    val id: String,
    val label: String,
    val fullLabel: String,
    val start: LocalDate,
    val end: LocalDate
)

internal class CategoryIndex(
    val colors: Map<String, String>,
    val parentOf: Map<String, String>,
    val all: List<com.pennywiseai.tracker.data.database.entity.CategoryEntity>
)

private data class CumulativeInputs(
    val filterParams: TrendFilterParams,
    val acctParams: TrendAccountParams,
    val catTagParams: TrendCatTagParams,
    val isIncomeHiddenByDefault: Boolean
)

private data class TrendFilterParams(
    val granularity: TrendGranularity,
    val period: TimePeriod,
    val customRangeEpochs: Pair<Long, Long>?,
    val typesFilter: Set<TransactionTypeFilter>,
    val currency: String
)

private data class TrendAccountParams(
    val isUnified: Boolean,
    val balances: List<com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity>,
    val linkMap: Map<Long, com.pennywiseai.tracker.data.repository.LinkedTransactionSummary>,
    val profileId: Long?,
    val accountsFilter: Set<String>?
)

private data class TrendCatTagParams(
    val categoriesFilter: Set<String>?,
    val tagsFilter: Set<String>?,
    val catIndex: CategoryIndex,
    val tagMap: Map<Long, List<String>>
)

private data class FullTrendInputs(
    val filterParams: TrendFilterParams,
    val acctParams: TrendAccountParams,
    val catTagParams: TrendCatTagParams
)

