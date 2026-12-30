package com.pennywiseai.tracker.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.homeBudgetSummary
import com.pennywiseai.tracker.domain.insights.scopedSubscriptions
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.review.PeriodReviewLoader
import com.pennywiseai.tracker.domain.spending.CardBillsLoader
import com.pennywiseai.tracker.domain.spending.safeToSpendCap
import com.pennywiseai.tracker.domain.spending.safeToSpendState
import com.pennywiseai.tracker.domain.spending.spendableAccounts
import com.pennywiseai.tracker.domain.spending.withResolvedCurrency
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.time.LocalDate
import javax.inject.Inject

/**
 * Safe to spend without Home open: the same accounts, bills, budgets and currency Home
 * reads, worked out by the same [safeToSpendState].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SafeToSpendWidgetLoader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val subscriptionRepository: SubscriptionRepository,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val cardBillsLoader: CardBillsLoader,
    private val periodReviewLoader: PeriodReviewLoader,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val preferences: UserPreferencesRepository,
    private val currencyConversionService: CurrencyConversionService,
) {
    private data class Currencies(val unified: Boolean, val display: String, val base: String)

    fun observe(today: LocalDate): Flow<SafeToSpendSnapshot> {
        // Re-run when a rate changes, as Home does.
        val currencies = combine(
            preferences.unifiedCurrencyMode,
            preferences.displayCurrency,
            preferences.baseCurrency,
            currencyConversionService.getAllRatesFlow(),
        ) { unified, display, base, _ -> Currencies(unified, display, base) }
        val accounts = combine(
            accountBalanceRepository.getAllLatestBalances().map(::withResolvedCurrency),
            ignoredAccountsStore.keysFlow,
            preferences.selectedProfileId,
        ) { all, ignored, profile ->
            all.filter { !IgnoredAccountsStore.isIgnored(ignored, it.bankName, it.accountLast4) && (profile == null || it.profileId == profile) }
        }
        val subscriptions = combine(
            subscriptionRepository.getActiveSubscriptions(),
            periodReviewLoader.ignoredKeys(),
            preferences.selectedProfileId,
            accountBalanceRepository.profileAccountKeys(),
            ::scopedSubscriptions,
        )
        val cardBills = accounts.map { list -> list.filter { it.isCreditCard } }
            .distinctUntilChanged()
            .flatMapLatest { cardBillsLoader.observe(it, today) }
        // The cycle's start day moves the budgets' windows too.
        val budgetLeft = combine(currencies, preferences.budgetCycleStartDay, ::Pair).flatMapLatest { (c, _) ->
            if (c.unified) {
                budgetGroupRepository.getGroupSpendingAllCurrencies(today.year, today.monthValue)
                    .map { homeBudgetSummary(it, c.display, c.base, ::convert) }
            } else {
                budgetGroupRepository.getGroupSpending(today.year, today.monthValue, c.base)
            }
        }.map { it.safeToSpendCap(today) }

        return combine(
            combine(accounts, subscriptions, cardBills, ::Triple),
            preferences.safeToSpendExcludedAccounts,
            preferences.budgetCycleStartDay,
            budgetLeft,
            currencies,
        ) { (all, bills, cards), excluded, startDay, cap, c ->
            val spendable = spendableAccounts(all)
            // As Home opens: a shortfall in the base currency must not hide behind another one's figure.
            val currency = if (c.unified) c.display else c.base
            val periodEnd = BudgetCycle.currentCycle(today, startDay).second
            safeToSpendSnapshot(
                safeToSpendState(spendable, bills, cards, excluded, periodEnd, today, cap, currency, c.unified, ::convert),
                today,
            )
        }.distinctUntilChanged()
    }

    private suspend fun convert(amount: BigDecimal, from: String, to: String) =
        currencyConversionService.convertAmountOrNull(amount, from, to)

    /**
     * Asks for a rebuild whenever the figure changes, until cancelled. Reads nothing until a
     * widget is placed: one already there, or the first one added while the app runs ([placed]).
     */
    suspend fun watch() {
        placed.flatMapLatest { added ->
            if (!added && GlanceAppWidgetManager(context).getGlanceIds(SafeToSpendWidget::class.java).isEmpty()) emptyFlow()
            // One date for the process: this only spots a change, the worker reads today.
            else observe(LocalDate.now()).drop(1)
        }.collect { SafeToSpendWidgetUpdateWorker.enqueueOneShot(context) }
    }

    companion object {
        /** Set when the first widget is added; see [watch]. */
        internal val placed = MutableStateFlow(false)
    }
}

/** Rebuilds the Safe to spend widget's snapshot; see [SafeToSpendWidgetLoader.watch] for what asks. */
@HiltWorker
class SafeToSpendWidgetUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val loader: SafeToSpendWidgetLoader,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val WORK_NAME = "safe_to_spend_widget_update"

        fun enqueueOneShot(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SafeToSpendWidgetUpdateWorker>().build()
            )
        }
    }

    override suspend fun doWork(): Result = try {
        // Every transaction write asks; with no widget placed there's nothing to draw.
        if (GlanceAppWidgetManager(applicationContext).getGlanceIds(SafeToSpendWidget::class.java).isNotEmpty()) {
            SafeToSpendWidgetDataStore.update(applicationContext, loader.observe(LocalDate.now()).first())
            SafeToSpendWidget().updateAll(applicationContext)
        }
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.retry()
    }
}
