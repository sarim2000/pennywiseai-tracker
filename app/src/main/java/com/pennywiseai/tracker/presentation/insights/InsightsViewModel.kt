package com.pennywiseai.tracker.presentation.insights

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.core.DefaultDispatcher
import com.pennywiseai.tracker.data.preferences.InsightPreferences
import com.pennywiseai.tracker.domain.insights.Insight
import com.pennywiseai.tracker.domain.insights.InsightAction
import com.pennywiseai.tracker.domain.insights.InsightFact
import com.pennywiseai.tracker.domain.insights.InsightsLoader
import com.pennywiseai.tracker.domain.insights.InsightsSnapshot
import com.pennywiseai.tracker.domain.insights.PaydayProjectionLoader
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.review.CurrencyReview
import com.pennywiseai.tracker.domain.review.CycleTotal
import com.pennywiseai.tracker.domain.review.ReviewRange
import com.pennywiseai.tracker.domain.spending.PaydayProjection
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.domain.spending.Runway
import com.pennywiseai.tracker.domain.usecase.TrackRepeatChargeUseCase
import com.pennywiseai.tracker.utils.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** One currency's page: amounts in different currencies never share a screen. */
data class InsightsUiState(
    val range: ReviewRange,
    /** Currencies with something to show, the busiest first. */
    val currencies: List<String>,
    val currency: String?,
    val review: CurrencyReview?,
    /** The selected currency's last cycles, oldest first, ending with this one. */
    val cycles: List<CycleTotal>,
    /** The type view [cycles]' spend is counted as: a cycle's transactions open in it. */
    val spendFilter: TransactionTypeFilter = TransactionTypeFilter.EXPENSE,
    /** The profile the figures were worked out in (null for every profile): a cycle's list keeps to it. */
    val profileId: Long? = null,
    val insights: List<Insight>,
    val dismissed: List<Insight>,
    /** What active subscriptions in this currency cost a month; null without any. */
    val subscriptionsMonthly: Money? = null,
    /** Something was recorded before this cycle: an empty page is a quiet start, not a new user. */
    val hasHistory: Boolean = false,
    /** How long this currency's money would last; null without enough history. */
    val runway: Runway? = null,
    /** Whether this currency's balance covers the bills due before payday; null without a known balance. */
    val paydayProjection: PaydayProjection? = null,
) {
    /** Nothing recorded this cycle and nothing to say. */
    val isEmpty: Boolean get() = currencies.isEmpty()
}

/** What the Insights card's "Update price" did. */
sealed interface PriceUpdateOutcome {
    data class Updated(val name: String, val price: Money, val nextPayment: LocalDate?) : PriceUpdateOutcome

    /** The charge was a plan's last payment, so there's no next one to name. */
    data class PlanDone(val name: String, val payments: Int) : PriceUpdateOutcome

    /** Paid, edited or ended since the card was worked out: nothing changed. */
    data class Unchanged(val name: String) : PriceUpdateOutcome

    /** Saving it failed: worth another try. */
    data class Failed(val name: String) : PriceUpdateOutcome
}

/**
 * The list behind a cycle's bar: its days in its [currency], the [type] view its spend was
 * counted as, and the [profileId] it was worked out in (null for every profile).
 */
data class CycleDrillDown(
    val currency: String,
    val start: LocalDate,
    val end: LocalDate,
    val type: TransactionTypeFilter,
    val profileId: Long?,
)

/** [chosen] when it still has something to show, else the busiest currency. */
internal fun insightsUiState(
    snapshot: InsightsSnapshot,
    chosen: String?,
    projections: Map<String, PaydayProjection> = emptyMap(),
): InsightsUiState {
    val reviewed = snapshot.review.currencies.filter { it.hasActivity }
    // A currency with only a subscription in it (an annual bill, say) still gets a page for its monthly cost,
    // and a runway stands on earlier months, so a quiet cycle still has it to show. So does a payday
    // projection with a bill or an income in it; a balance alone, flat until the cycle ends, says nothing.
    val currencies = (
        reviewed.map { it.currency } + snapshot.insights.map { it.currency } +
            snapshot.subscriptionsMonthly.keys + snapshot.runways.keys +
            projections.filterValues { it.hasSomethingDue }.keys
        ).distinct()
    val currency = chosen?.takeIf { it in currencies } ?: currencies.firstOrNull()
    val inCurrency = snapshot.insights.filter { it.currency == currency }
    return InsightsUiState(
        range = snapshot.review.range,
        currencies = currencies,
        currency = currency,
        review = reviewed.firstOrNull { it.currency == currency },
        cycles = currency?.let { snapshot.review.detail?.cycles?.get(it) }.orEmpty(),
        spendFilter = snapshot.review.detail?.spendFilter ?: TransactionTypeFilter.EXPENSE,
        profileId = snapshot.profileId,
        insights = inCurrency.filter { it.id !in snapshot.dismissed },
        dismissed = inCurrency.filter { it.id in snapshot.dismissed },
        subscriptionsMonthly = currency?.let { snapshot.subscriptionsMonthly[it] },
        hasHistory = snapshot.review.hasOlder,
        runway = currency?.let { snapshot.runways[it] },
        paydayProjection = currency?.let { projections[it] }?.takeIf { it.hasSomethingDue },
    )
}

/**
 * Home's card: the two that matter most, in any currency (each carries its own). With
 * the Budgets card on Home too, budget insights stay on the Insights page, so Home
 * doesn't say the same pace twice.
 */
internal fun homeInsights(active: List<Insight>, budgetsOnHome: Boolean): List<Insight> =
    active.filterNot { budgetsOnHome && it.isAboutBudgets }.take(HOME_COUNT)

private val Insight.isAboutBudgets: Boolean
    get() = fact is InsightFact.BudgetOver || fact is InsightFact.BudgetPace || fact is InsightFact.BudgetsOnTrack

private const val HOME_COUNT = 2

@HiltViewModel
class InsightsViewModel @Inject constructor(
    loader: InsightsLoader,
    paydayProjectionLoader: PaydayProjectionLoader,
    private val insightPreferences: InsightPreferences,
    private val savedStateHandle: SavedStateHandle,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    private val trackRepeatChargeUseCase: TrackRepeatChargeUseCase,
) : ViewModel() {

    private val _priceUpdate = MutableStateFlow<PriceUpdateOutcome?>(null)

    /** What the last "Update price" did, for a snackbar; cleared by [priceUpdateShown]. */
    val priceUpdate: StateFlow<PriceUpdateOutcome?> = _priceUpdate

    /**
     * Home keeps this ViewModel for days: moved on by [refreshDate] on resume, so the
     * cycle, the bills window and budget pace follow the calendar, as Home's figures do.
     */
    private val today = MutableStateFlow(LocalDate.now())

    /** Worked out off the main thread: Home holds this too, and its first frame mustn't wait on it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val snapshot = today.flatMapLatest { loader.observe(it) }
        .flowOn(defaultDispatcher)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Only the Insights page reads it, through [state]: Home's card never starts it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val projections = today.flatMapLatest { paydayProjectionLoader.observe(it) }
        .onStart { emit(emptyMap()) }

    /** Null while loading. */
    val state: StateFlow<InsightsUiState?> =
        combine(snapshot, savedStateHandle.getStateFlow<String?>(KEY_CURRENCY, null), projections) { loaded, chosen, payday ->
            loaded?.let { insightsUiState(it, chosen, payday) }
        }.flowOn(defaultDispatcher).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Not dismissed, what matters most first; Home picks its card from these with [homeInsights]. */
    val active: StateFlow<List<Insight>> = snapshot
        .map { it?.active.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Called on resume; a new day reloads, the same day does nothing. */
    fun refreshDate() {
        today.value = LocalDate.now()
    }

    fun selectCurrency(currency: String) {
        savedStateHandle[KEY_CURRENCY] = currency
    }

    // A failed write (a full disk) leaves the card where it was; it mustn't crash the app.
    fun dismiss(id: String) {
        viewModelScope.launch {
            runCatching { insightPreferences.dismissInsight(id) }.onFailure { Log.w(TAG, "Couldn't dismiss $id", it) }
        }
    }

    fun restore(id: String) {
        viewModelScope.launch {
            runCatching { insightPreferences.restoreInsight(id) }.onFailure { Log.w(TAG, "Couldn't restore $id", it) }
        }
    }

    /**
     * The card's "Update price", once confirmed: re-checked at tap time, so a bill
     * paid or edited since is left alone. The card goes once the bill bills the new price.
     */
    fun updatePrice(action: InsightAction.UpdatePrice, merchantName: String) {
        viewModelScope.launch {
            val updated = runCatching { trackRepeatChargeUseCase.applyPriceChangeTo(action.subscriptionId, action.transactionId) }
                .onFailure { Log.w(TAG, "Couldn't update a subscription price", it) }
                .getOrElse {
                    _priceUpdate.value = PriceUpdateOutcome.Failed(merchantName)
                    return@launch
                }
            _priceUpdate.value = when {
                updated == null -> PriceUpdateOutcome.Unchanged(merchantName)
                RecurringCharge.isPlanDone(updated) -> PriceUpdateOutcome.PlanDone(updated.merchantName, updated.paymentsMade)
                else ->
                    PriceUpdateOutcome.Updated(updated.merchantName, Money(updated.amount, updated.currency), updated.nextPaymentDate)
            }
        }
    }

    fun priceUpdateShown() {
        _priceUpdate.value = null
    }

    private companion object {
        const val KEY_CURRENCY = "insightsCurrency"
        const val TAG = "InsightsViewModel"
    }
}
