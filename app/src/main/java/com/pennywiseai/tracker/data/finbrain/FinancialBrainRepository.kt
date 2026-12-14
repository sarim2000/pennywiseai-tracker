package com.pennywiseai.tracker.data.finbrain

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.data.repository.RecurringTransactionRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionLinkRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.finbrain.BudgetingModelId
import com.pennywiseai.tracker.domain.finbrain.CityCostSnapshot
import com.pennywiseai.tracker.domain.finbrain.CityCostSource
import com.pennywiseai.tracker.domain.finbrain.CityTier
import com.pennywiseai.tracker.domain.finbrain.ExpenseBucket
import com.pennywiseai.tracker.domain.finbrain.FinBrainAlertCandidate
import com.pennywiseai.tracker.domain.finbrain.FinBrainProfile
import com.pennywiseai.tracker.domain.finbrain.FinBrainSnapshot
import com.pennywiseai.tracker.domain.finbrain.FinancialBrainEngine
import com.pennywiseai.tracker.domain.finbrain.NormalizedSplit
import com.pennywiseai.tracker.domain.finbrain.NormalizedTransaction
import com.pennywiseai.tracker.domain.finbrain.NormalizedTxnType
import com.pennywiseai.tracker.domain.finbrain.SinkingFundItem
import com.pennywiseai.tracker.domain.finbrain.UpcomingBillItem
import com.pennywiseai.tracker.domain.finbrain.WorldCityEntry
import com.pennywiseai.tracker.domain.spending.SafeToSpend
import com.pennywiseai.tracker.presentation.common.buildProfileAccountKeys
import com.pennywiseai.tracker.presentation.common.filterAccountsByProfile
import com.pennywiseai.tracker.presentation.common.filterTransactionsByProfile
import com.pennywiseai.tracker.utils.LocationFlavorBehavior
import com.pennywiseai.tracker.utils.forTotals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject
import javax.inject.Singleton

data class FinancialBrainDataState(
    val snapshot: FinBrainSnapshot,
    val isDemoMode: Boolean,
    val trackedLiquidCash: Double,
    val expenseCategoryNames: List<String>,
    val cooldownsByRule: Map<String, String>,
    val hasTransactions: Boolean = true,
    val normalizedTransactions: List<NormalizedTransaction> = emptyList(),
    val countCreditCardAsExpense: Boolean = false
)

@Singleton
class FinancialBrainRepository @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val transactionLinkRepository: TransactionLinkRepository,
    private val tagRepository: TagRepository,
    private val categoryRepository: CategoryRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val recurringTransactionRepository: RecurringTransactionRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val demoModeManager: DemoModeManager,
    private val worldCityRepository: WorldCityRepository,
    private val cityCostIndexProvider: CityCostIndexProvider,
    private val passiveCityDetector: PassiveCityDetector,
    private val offlineFxHelper: OfflineFxHelper
) {
    private val cooldownJson = Json { ignoreUnknownKeys = true }

    /**
     * Isolated in-memory Demo Brain profile so exploring Financial Brain in Demo Mode
     * never overwrites the real user's persisted DataStore profile.
     */
    private val demoProfileOverride = MutableStateFlow<FinBrainProfile?>(null)

    private data class LedgerInputs(
        val transactions: List<TransactionEntity>,
        val splitsMap: Map<Long, List<TransactionSplitEntity>>,
        val linkedSummaries: Map<Long, LinkedTransactionSummary>,
        val tagNamesMap: Map<Long, List<String>>,
        val categories: List<CategoryEntity>
    )

    private data class AccountInputs(
        val accounts: List<AccountBalanceEntity>,
        val ignoredKeys: Set<String>,
        val trackingOnlyKeys: Set<String>,
        val selectedProfileId: Long?
    )

    private data class CurrencyAndFlags(
        val baseCurrency: String,
        val unifiedCurrencyMode: Boolean,
        val displayCurrency: String,
        val countCreditCardAsExpense: Boolean,
        val isDemoMode: Boolean
    )

    private data class RecurringSchedulesInputs(
        val subscriptions: List<SubscriptionEntity>,
        val recurringTemplates: List<RecurringTransactionEntity>
    )

    private val ledgerInputsFlow: Flow<LedgerInputs> = combine(
        transactionRepository.getAllTransactions(),
        transactionRepository.observeAllSplits(),
        transactionLinkRepository.observeLinkedSummaryMap(),
        tagRepository.observeTransactionTagNames(),
        categoryRepository.getAllCategories()
    ) { transactions, splits, linked, tags, categories ->
        LedgerInputs(
            transactions = transactions,
            splitsMap = splits.groupBy { it.transactionId },
            linkedSummaries = linked,
            tagNamesMap = tags,
            categories = categories
        )
    }

    private val accountInputsFlow: Flow<AccountInputs> = combine(
        accountBalanceRepository.getAllLatestBalances(),
        ignoredAccountsStore.keysFlow,
        trackingOnlyAccountsStore.keysFlow,
        userPreferencesRepository.selectedProfileId
    ) { accounts, ignored, trackingOnly, profileId ->
        AccountInputs(
            accounts = accounts,
            ignoredKeys = ignored,
            trackingOnlyKeys = trackingOnly,
            selectedProfileId = profileId
        )
    }

    private val currencyFlagsFlow: Flow<CurrencyAndFlags> = combine(
        userPreferencesRepository.baseCurrency,
        userPreferencesRepository.unifiedCurrencyMode,
        userPreferencesRepository.displayCurrency,
        userPreferencesRepository.countCreditCardAsExpense,
        demoModeManager.isDemoModeActive
    ) { base, unified, display, countCc, isDemo ->
        CurrencyAndFlags(
            baseCurrency = base,
            unifiedCurrencyMode = unified,
            displayCurrency = display,
            countCreditCardAsExpense = countCc,
            isDemoMode = isDemo
        )
    }

    private val recurringInputsFlow: Flow<RecurringSchedulesInputs> = combine(
        subscriptionRepository.getActiveSubscriptions(),
        recurringTransactionRepository.getActive()
    ) { subs, recurring ->
        RecurringSchedulesInputs(subs, recurring)
    }

    val state: Flow<FinancialBrainDataState> = combine(
        ledgerInputsFlow,
        accountInputsFlow,
        combine(currencyFlagsFlow, recurringInputsFlow) { flags, rec -> flags to rec },
        userPreferencesRepository.finBrainProfile,
        combine(demoProfileOverride, userPreferencesRepository.finBrainCooldownsJson) { demoOverride, cooldownRaw ->
            demoOverride to cooldownRaw
        }
    ) { ledger, accountInputs, (flags, recurring), realProfile, (demoOverride, cooldownRaw) ->
        if (!flags.isDemoMode && demoOverride != null) {
            demoProfileOverride.value = null
        }

        val targetCurrency = resolveTargetCurrency(
            isDemoMode = flags.isDemoMode,
            accounts = accountInputs.accounts,
            baseCurrency = flags.baseCurrency,
            unifiedCurrencyMode = flags.unifiedCurrencyMode,
            displayCurrency = flags.displayCurrency
        )

        val trackedLiquidCash = computeTrackedLiquidCashInternal(
            accounts = accountInputs.accounts,
            ignoredKeys = accountInputs.ignoredKeys,
            trackingOnlyKeys = accountInputs.trackingOnlyKeys,
            selectedProfileId = if (flags.isDemoMode) null else accountInputs.selectedProfileId,
            targetCurrency = targetCurrency,
            unifiedCurrencyMode = flags.unifiedCurrencyMode
        )

        val effectiveProfile = if (flags.isDemoMode) {
            (demoOverride ?: defaultDemoProfile(trackedLiquidCash, targetCurrency))
        } else {
            realProfile
        }

        val asOfDate = LocalDate.now()
        val inrPerUnit = offlineFxHelper.inrPerUnit(targetCurrency)
        val normalized = normalizeTransactions(
            transactions = ledger.transactions,
            splitsMap = ledger.splitsMap,
            linkedSummaries = ledger.linkedSummaries,
            tagNamesMap = ledger.tagNamesMap,
            categories = ledger.categories,
            accounts = accountInputs.accounts,
            ignoredKeys = accountInputs.ignoredKeys,
            trackingOnlyKeys = accountInputs.trackingOnlyKeys,
            selectedProfileId = if (flags.isDemoMode) null else accountInputs.selectedProfileId,
            targetCurrency = targetCurrency,
            unifiedCurrencyMode = flags.unifiedCurrencyMode
        )

        val upcomingItems = computeUpcomingBillsRemainingThisMonth(
            asOfDate = asOfDate,
            subscriptions = recurring.subscriptions,
            recurringTemplates = if (flags.isDemoMode) emptyList() else recurring.recurringTemplates,
            hiddenAccounts = accountInputs.ignoredKeys + accountInputs.trackingOnlyKeys,
            selectedProfileId = if (flags.isDemoMode) null else accountInputs.selectedProfileId,
            targetCurrency = targetCurrency,
            unifiedCurrencyMode = flags.unifiedCurrencyMode
        )
        val upcomingTotal = upcomingItems.sumOf { it.amount }

        val snapshot = FinancialBrainEngine.evaluate(
            transactions = normalized,
            profile = effectiveProfile,
            currencyCode = targetCurrency,
            inrPerCurrencyUnit = inrPerUnit,
            countCreditCardAsExpense = flags.countCreditCardAsExpense,
            asOfDate = asOfDate,
            upcomingBillsRemainingThisMonth = upcomingTotal,
            upcomingBillItems = upcomingItems
        )

        val expenseCategories = ledger.categories
            .filter { !it.isIncome && !it.isInvestment }
            .map { it.name }
            .distinct()
            .sorted()

        FinancialBrainDataState(
            snapshot = snapshot,
            isDemoMode = flags.isDemoMode,
            trackedLiquidCash = trackedLiquidCash,
            expenseCategoryNames = expenseCategories,
            cooldownsByRule = decodeCooldowns(cooldownRaw),
            hasTransactions = normalized.isNotEmpty(),
            normalizedTransactions = normalized,
            countCreditCardAsExpense = flags.countCreditCardAsExpense
        )
    }

    suspend fun currentState(): FinancialBrainDataState = state.first()

    suspend fun computeTrackedLiquidCash(): Double = state.first().trackedLiquidCash

    fun updateDemoProfile(transform: (FinBrainProfile) -> FinBrainProfile) {
        val current = demoProfileOverride.value ?: defaultDemoProfile(0.0)
        demoProfileOverride.update { transform(it ?: current) }
    }

    fun resetDemoProfile(trackedLiquidCash: Double) {
        demoProfileOverride.value = defaultDemoProfile(trackedLiquidCash)
    }

    suspend fun addOrUpdateSinkingFund(item: SinkingFundItem) {
        if (demoModeManager.isDemoActive) {
            updateDemoProfile { profile ->
                val updated = profile.sinkingFunds.filterNot { it.id == item.id } + item
                profile.copy(sinkingFunds = updated)
            }
            return
        }
        val current = userPreferencesRepository.finBrainProfile.first().sinkingFunds
        val updated = current.filterNot { it.id == item.id } + item
        userPreferencesRepository.setFinBrainSinkingFunds(updated)
    }

    suspend fun removeSinkingFund(id: String) {
        if (demoModeManager.isDemoActive) {
            updateDemoProfile { profile ->
                profile.copy(sinkingFunds = profile.sinkingFunds.filterNot { it.id == id })
            }
            return
        }
        val current = userPreferencesRepository.finBrainProfile.first().sinkingFunds
        userPreferencesRepository.setFinBrainSinkingFunds(current.filterNot { it.id == id })
    }

    private fun defaultDemoProfile(
        trackedLiquidCash: Double,
        currencyCode: String = "USD"
    ): FinBrainProfile {
        val inUsd = !currencyCode.equals("INR", ignoreCase = true)
        val demoSinkingFunds = listOf(
            SinkingFundItem(
                id = "demo_laptop",
                name = "Laptop Upgrade",
                replacementCost = if (inUsd) 1_440.0 else 96_000.0,
                lifespanMonths = 48,
                bucket = ExpenseBucket.WANTS
            ),
            SinkingFundItem(
                id = "demo_insurance",
                name = "Annual Insurance & Service",
                replacementCost = if (inUsd) 720.0 else 24_000.0,
                lifespanMonths = 12,
                bucket = ExpenseBucket.NEEDS
            )
        )
        return FinBrainProfile(
            enabled = true,
            onlineEnrichmentEnabled = false,
            birthdate = LocalDate.now().minusYears(27).minusMonths(2),
            cityName = "Bengaluru",
            cityCountry = "India",
            cityTier = CityTier.TIER_1,
            isManualTier = false,
            cityCostSnapshot = CityCostSnapshot(
                cityName = "Bengaluru",
                country = "India",
                tier = CityTier.TIER_1,
                source = CityCostSource.BUNDLED
            ),
            liquidCash = trackedLiquidCash.takeIf { it > 0.0 } ?: 22_890.0,
            activeModel = BudgetingModelId.AUTO_ADAPTIVE,
            sinkingFunds = demoSinkingFunds
        )
    }

    private suspend fun computeUpcomingBillsRemainingThisMonth(
        asOfDate: LocalDate,
        subscriptions: List<SubscriptionEntity>,
        recurringTemplates: List<RecurringTransactionEntity>,
        hiddenAccounts: Set<String>,
        selectedProfileId: Long?,
        targetCurrency: String,
        unifiedCurrencyMode: Boolean
    ): List<UpcomingBillItem> {
        val currentMonth = YearMonth.from(asOfDate)
        val monthEnd = currentMonth.atEndOfMonth()
        val items = mutableListOf<UpcomingBillItem>()

        // 1. Active bank mandate / expense subscriptions due from today through end of month.
        // Note: credit-card bill entries live separately in HomeViewModel.safeToSpend via
        // CardBillsLoader, so keeping subscriptions-only here guarantees no double-subtraction.
        val unskippedSubs = subscriptions.filter { sub ->
            if (sub.state != SubscriptionState.ACTIVE || sub.direction != SubscriptionDirection.EXPENSE) {
                return@filter false
            }
            if (sub.bankName != null && sub.accountLast4 != null &&
                "${sub.bankName}_${sub.accountLast4}" in hiddenAccounts
            ) {
                return@filter false
            }
            val alreadyPaidThisMonth = sub.lastPaidAt != null &&
                YearMonth.from(sub.lastPaidAt) == currentMonth &&
                sub.billingCycle.equals("Monthly", ignoreCase = true)
            !alreadyPaidThisMonth
        }
        val bills = SafeToSpend.billsInWindow(
            bills = SafeToSpend.billsFrom(unskippedSubs),
            today = asOfDate,
            periodEnd = monthEnd
        )
        for (bill in bills) {
            val converted = convertAmountIfAllowed(
                amount = bill.amount.amount.coerceAtLeast(BigDecimal.ZERO),
                fromCurrency = bill.amount.currency,
                targetCurrency = targetCurrency,
                unifiedCurrencyMode = unifiedCurrencyMode
            ) ?: continue
            if (converted > 0.0) {
                items += UpcomingBillItem(
                    name = bill.name,
                    amount = converted,
                    dueDate = bill.dueDate
                )
            }
        }

        // 2. Scheduled manual recurring expense templates due from today through end of month.
        for (tpl in recurringTemplates) {
            if (!tpl.isActive) continue
            if (tpl.transactionType != TransactionType.EXPENSE && tpl.transactionType != TransactionType.CREDIT) {
                continue
            }
            if (selectedProfileId != null && tpl.profileId != selectedProfileId) continue
            if (tpl.bankName != null && tpl.accountLast4 != null &&
                "${tpl.bankName}_${tpl.accountLast4}" in hiddenAccounts
            ) {
                continue
            }
            val unitAmt = convertAmountIfAllowed(
                amount = tpl.amount.coerceAtLeast(BigDecimal.ZERO),
                fromCurrency = tpl.currency,
                targetCurrency = targetCurrency,
                unifiedCurrencyMode = unifiedCurrencyMode
            ) ?: continue
            if (unitAmt <= 0.0) continue

            var cursor = tpl.nextDueDate
            var steps = 0
            while (!cursor.isAfter(monthEnd) && steps < 31) {
                if (!cursor.isBefore(asOfDate)) {
                    items += UpcomingBillItem(
                        name = tpl.merchantName,
                        amount = unitAmt,
                        dueDate = cursor
                    )
                }
                cursor = tpl.nextDueAfter(cursor)
                steps++
            }
        }

        return items.sortedBy { it.dueDate }
    }

    suspend fun searchWorldCities(query: String, limit: Int = 8): List<WorldCityEntry> =
        worldCityRepository.search(query, limit)

    fun hasLocationPermission(): Boolean = passiveCityDetector.hasLocationPermission()

    fun hasInternetConnection(): Boolean = cityCostIndexProvider.hasInternetConnection()

    suspend fun detectAndApplyCityIfPermitted(): CityCostSnapshot? {
        if (demoModeManager.isDemoActive) return null
        val profile = userPreferencesRepository.finBrainProfile.first()
        val detected = passiveCityDetector.detectCityIfPermitted(
            allowOnlineGeocoder = LocationFlavorBehavior.allowOnlineGeocoder && profile.onlineEnrichmentEnabled
        ) ?: return null

        val bundled = detected.matchedEntry
        var snapshot = if (bundled != null) {
            CityCostSnapshot(
                cityName = bundled.city,
                country = bundled.country,
                tier = bundled.tier,
                costOfLivingIndex = bundled.costOfLivingIndex,
                rentIndex = bundled.rentIndex,
                source = CityCostSource.BUNDLED,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        } else {
            CityCostSnapshot(
                cityName = detected.city,
                country = detected.country,
                tier = profile.cityTier,
                source = CityCostSource.BUNDLED,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        }

        if (profile.onlineEnrichmentEnabled) {
            cityCostIndexProvider.fetchPublicCityIndices(snapshot.cityName, snapshot.country)?.let { live ->
                snapshot = live
            }
        }

        userPreferencesRepository.setFinBrainCitySelection(
            cityName = snapshot.cityName,
            country = snapshot.country,
            tier = snapshot.tier,
            isManualTier = false,
            snapshot = snapshot
        )
        return snapshot
    }

    suspend fun refreshCityAndFxOnlineIfAllowed(): CityCostSnapshot? {
        if (demoModeManager.isDemoActive) return null
        val profile = userPreferencesRepository.finBrainProfile.first()
        if (!profile.onlineEnrichmentEnabled || !cityCostIndexProvider.hasInternetConnection()) return null

        // Refresh FX rates only for currencies already present locally (zero personal data sent).
        val base = userPreferencesRepository.baseCurrency.first()
        val display = userPreferencesRepository.displayCurrency.first()
        val currencies = (listOf(base, display, "INR")).distinct()
        offlineFxHelper.refreshRatesIfOnline(currencies, allowOnlineEnrichment = true)

        val cityName = profile.cityName
        val country = profile.cityCountry
        if (cityName.isNullOrBlank() || country.isNullOrBlank() || profile.isManualTier) return null

        val live = cityCostIndexProvider.fetchPublicCityIndices(cityName, country) ?: return null
        userPreferencesRepository.setFinBrainCityCostSnapshot(live)
        return live
    }

    suspend fun recordAlertCooldowns(alerts: List<FinBrainAlertCandidate>, date: LocalDate) {
        if (alerts.isEmpty()) return
        val monthKey = YearMonth.from(date).toString()
        val current = decodeCooldowns(userPreferencesRepository.finBrainCooldownsJson.first()).toMutableMap()
        alerts.forEach { current[it.ruleKey] = monthKey }
        userPreferencesRepository.setFinBrainCooldownsJson(cooldownJson.encodeToString(current))
    }

    fun decodeCooldowns(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { cooldownJson.decodeFromString<Map<String, String>>(raw) }
            .getOrDefault(emptyMap())
    }

    private fun resolveTargetCurrency(
        isDemoMode: Boolean,
        accounts: List<AccountBalanceEntity>,
        baseCurrency: String,
        unifiedCurrencyMode: Boolean,
        displayCurrency: String
    ): String {
        if (isDemoMode) {
            return accounts.firstOrNull()?.currency?.takeIf { it.isNotBlank() } ?: baseCurrency
        }
        return if (unifiedCurrencyMode) displayCurrency else baseCurrency
    }

    private suspend fun computeTrackedLiquidCashInternal(
        accounts: List<AccountBalanceEntity>,
        ignoredKeys: Set<String>,
        trackingOnlyKeys: Set<String>,
        selectedProfileId: Long?,
        targetCurrency: String,
        unifiedCurrencyMode: Boolean
    ): Double {
        val visible = filterAccountsByProfile(
            accounts = accounts,
            hiddenAccounts = ignoredKeys + trackingOnlyKeys,
            selectedProfileId = selectedProfileId
        )
        var total = 0.0
        for (account in visible) {
            if (account.isCreditCard || account.isLoan) continue
            val type = account.accountType?.uppercase()
            if (type !in LIQUID_ACCOUNT_TYPES) continue
            val positiveBalance = account.balance.coerceAtLeast(BigDecimal.ZERO)
            val converted = convertAmountIfAllowed(
                amount = positiveBalance,
                fromCurrency = account.currency,
                targetCurrency = targetCurrency,
                unifiedCurrencyMode = unifiedCurrencyMode
            ) ?: continue
            total += converted
        }
        return total
    }

    private suspend fun normalizeTransactions(
        transactions: List<TransactionEntity>,
        splitsMap: Map<Long, List<TransactionSplitEntity>>,
        linkedSummaries: Map<Long, LinkedTransactionSummary>,
        tagNamesMap: Map<Long, List<String>>,
        categories: List<CategoryEntity>,
        accounts: List<AccountBalanceEntity>,
        ignoredKeys: Set<String>,
        trackingOnlyKeys: Set<String>,
        selectedProfileId: Long?,
        targetCurrency: String,
        unifiedCurrencyMode: Boolean
    ): List<NormalizedTransaction> {
        val hiddenAccounts = ignoredKeys + trackingOnlyKeys
        val profileAccountKeys = buildProfileAccountKeys(accounts)
        val profileFiltered = filterTransactionsByProfile(
            transactions = transactions,
            selectedProfileId = selectedProfileId,
            profileAccountKeys = profileAccountKeys
        )
        val loanAccountKeys = accounts
            .filter { it.isLoan }
            .map { "${it.bankName}_${it.accountLast4}" }
            .toSet()

        val categoryByName = categories.associateBy { it.name }
        val categoryById = categories.associateBy { it.id }

        val rateCache = mutableMapOf<String, Double?>()
        suspend fun rateFor(currency: String): Double? {
            val code = currency.uppercase()
            if (code.equals(targetCurrency, ignoreCase = true)) return 1.0
            if (!unifiedCurrencyMode) return null
            return rateCache.getOrPut(code) { offlineFxHelper.getOfflineRateOrNull(code, targetCurrency) }
        }

        val result = ArrayList<NormalizedTransaction>(profileFiltered.size)
        for (rawTx in profileFiltered) {
            if (rawTx.bankName != null && rawTx.accountNumber != null) {
                val accountKey = "${rawTx.bankName}_${rawTx.accountNumber}"
                if (accountKey in hiddenAccounts) continue
            }

            val cutTx = rawTx.forTotals() ?: continue
            val fxRate = rateFor(cutTx.currency) ?: continue

            val originalAmt = rawTx.amount.toDouble()
            val cutAmt = cutTx.amount.toDouble() * fxRate
            val cutScale = if (originalAmt > 0.0) (cutTx.amount.toDouble() / originalAmt) else 1.0

            val linkSummary = linkedSummaries[rawTx.id]
            val linkedExpenseOffset = (linkSummary?.totalExpenseOffset?.toDouble() ?: 0.0) * fxRate
            val linkedIncomeOffset = (linkSummary?.totalIncomeOffset?.toDouble() ?: 0.0) * fxRate

            val catEntity = categoryByName[cutTx.category]
            val parentEntity = catEntity?.parentId?.let { categoryById[it] }

            val rawSplits = splitsMap[rawTx.id].orEmpty()
            val normalizedSplits = rawSplits.map { split ->
                val splitCat = categoryByName[split.category]
                val splitParent = splitCat?.parentId?.let { categoryById[it] }
                NormalizedSplit(
                    category = split.category,
                    builtinKey = splitCat?.builtinKey,
                    parentCategory = splitParent?.name,
                    parentBuiltinKey = splitParent?.builtinKey,
                    amount = split.amount.toDouble() * fxRate * cutScale
                )
            }

            val isLoanAcc = cutTx.bankName != null &&
                cutTx.accountNumber != null &&
                "${cutTx.bankName}_${cutTx.accountNumber}" in loanAccountKeys

            result += NormalizedTransaction(
                id = cutTx.id,
                amount = cutAmt,
                merchantName = cutTx.merchantName,
                description = cutTx.description,
                category = cutTx.category,
                categoryBuiltinKey = catEntity?.builtinKey,
                parentCategory = parentEntity?.name,
                parentBuiltinKey = parentEntity?.builtinKey,
                categoryDefaultTag = catEntity?.defaultTag,
                type = when (cutTx.transactionType) {
                    TransactionType.INCOME -> NormalizedTxnType.INCOME
                    TransactionType.EXPENSE -> NormalizedTxnType.EXPENSE
                    TransactionType.CREDIT -> NormalizedTxnType.CREDIT
                    TransactionType.TRANSFER -> NormalizedTxnType.TRANSFER
                    TransactionType.INVESTMENT -> NormalizedTxnType.INVESTMENT
                },
                date = cutTx.dateTime.toLocalDate(),
                tags = tagNamesMap[cutTx.id].orEmpty().toSet(),
                splits = normalizedSplits,
                linkedExpenseOffset = linkedExpenseOffset,
                linkedIncomeOffset = linkedIncomeOffset,
                deductSpent = cutTx.budgetImpactType == BudgetImpactType.DEDUCT_SPENT,
                isLoanAccount = isLoanAcc,
                isInvestmentCategory = catEntity?.isInvestment == true,
                isRecurring = cutTx.isRecurring
            )
        }
        return result
    }

    private suspend fun convertAmountIfAllowed(
        amount: BigDecimal,
        fromCurrency: String,
        targetCurrency: String,
        unifiedCurrencyMode: Boolean
    ): Double? {
        if (fromCurrency.equals(targetCurrency, ignoreCase = true)) {
            return amount.toDouble()
        }
        if (!unifiedCurrencyMode) return null
        return offlineFxHelper.convertOfflineOrNull(amount, fromCurrency, targetCurrency)
    }

    private companion object {
        val LIQUID_ACCOUNT_TYPES = setOf("SAVINGS", "CURRENT", "CASH")
    }
}
