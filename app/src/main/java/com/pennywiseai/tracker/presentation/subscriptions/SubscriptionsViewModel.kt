package com.pennywiseai.tracker.presentation.subscriptions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.myShare
import com.pennywiseai.tracker.data.events.MascotMoment
import com.pennywiseai.tracker.data.events.MascotMoments
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.domain.spending.RecurringSuggestion
import com.pennywiseai.tracker.domain.spending.SubscriptionCost
import com.pennywiseai.tracker.domain.usecase.MarkSubscriptionPaidUseCase
import com.pennywiseai.tracker.domain.usecase.RecurringSuggestionsUseCase
import com.pennywiseai.tracker.domain.usecase.TrackRepeatChargeUseCase
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumConvertedByCurrency
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal
import javax.inject.Inject

@HiltViewModel
class SubscriptionsViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val subscriptionRepository: SubscriptionRepository,
    private val userPreferencesRepository: CurrencyPreferences,
    private val currencyConversionService: CurrencyConversionService,
    private val markSubscriptionPaidUseCase: MarkSubscriptionPaidUseCase,
    private val transactionRepository: com.pennywiseai.tracker.data.repository.TransactionRepository,
    private val recurringSuggestionsUseCase: RecurringSuggestionsUseCase,
    private val trackRepeatChargeUseCase: TrackRepeatChargeUseCase,
    accountBalanceRepository: AccountBalanceRepository,
    private val mascotMoments: MascotMoments,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SubscriptionsUiState())
    val uiState: StateFlow<SubscriptionsUiState> = _uiState.asStateFlow()

    /** Accounts offered as the funding source in the edit dialog (#570). */
    val accounts: StateFlow<List<AccountBalanceEntity>> =
        accountBalanceRepository.getAllLatestBalances()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        loadSubscriptions()
        watchNewPrices()
        viewModelScope.launch {
            recurringSuggestionsUseCase.suggestions.collect { suggestions ->
                _uiState.value = _uiState.value.copy(suggestions = suggestions)
            }
        }
    }

    /** "Track" on a reviewed suggestion, at the amount the user confirmed. */
    fun acceptSuggestion(suggestion: RecurringSuggestion, amount: BigDecimal) {
        viewModelScope.launch {
            val tracked = recurringSuggestionsUseCase.accept(suggestion, amount)
            billTrackedMoment(tracked?.direction)?.let(mascotMoments::announce)
            _uiState.value = _uiState.value.copy(
                markPaidMessage = if (tracked != null) {
                    UiText.Res(R.string.subscriptions_suggestion_tracked, listOf(suggestion.merchantName))
                } else {
                    UiText.Res(R.string.subscriptions_suggestion_already_tracked, listOf(suggestion.merchantName))
                }
            )
        }
    }

    /**
     * The transactions behind [suggestion]'s payments, by id, for its review sheet:
     * read only when the sheet opens, so the suggestion lists (here and on Home)
     * don't carry every payment's SMS. A deleted one is left out, as if it were gone.
     */
    suspend fun suggestionPayments(suggestion: RecurringSuggestion): Map<Long, TransactionEntity> =
        transactionRepository.getTransactionsByIds(suggestion.payments.map { it.transactionId })
            .filterNot { it.isDeleted }
            .associateBy { it.id }

    /** "Not recurring": never suggested again (undoable from the snackbar). */
    fun dismissSuggestion(suggestion: RecurringSuggestion) {
        viewModelScope.launch {
            recurringSuggestionsUseCase.dismiss(suggestion)
            _uiState.value = _uiState.value.copy(lastDismissedSuggestion = suggestion)
        }
    }

    fun undoDismissSuggestion() {
        val suggestion = _uiState.value.lastDismissedSuggestion ?: return
        viewModelScope.launch {
            recurringSuggestionsUseCase.undoDismiss(suggestion)
            _uiState.value = _uiState.value.copy(lastDismissedSuggestion = null)
        }
    }

    fun clearDismissedSuggestion() {
        _uiState.value = _uiState.value.copy(lastDismissedSuggestion = null)
    }

    private fun loadSubscriptions() {
        viewModelScope.launch {
            combine(
                subscriptionRepository.getActiveSubscriptions(),
                subscriptionRepository.getEndedSubscriptions(),
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency,
                userPreferencesRepository.baseCurrency
            ) { subscriptions, endedSubscriptions, isUnified, displayCurrency, baseCurrency ->
                // Native mode keeps each currency apart — a ₹ + $ mix can't be one
                // figure — so the header renders a per-currency map, one line each.
                // The total is what you pay per month: expenses only (a salary
                // isn't a cost), each normalized by its billing cycle. A shared
                // bill counts only your share of it.
                val monthlyCosts = subscriptions
                    .filter { it.direction == SubscriptionDirection.EXPENSE }
                    .map { it to SubscriptionCost.monthlyEquivalent(it.myShare(), it.billingCycle) }
                // Unified mode converts into displayCurrency; a bill with no rate keeps its
                // own currency beside it rather than silently dropping out (#670).
                val totalByCurrency = monthlyCosts.sumConvertedByCurrency(
                    displayCurrency.takeIf { isUnified }, { it.first.currency }, { it.second }
                ) { amount, from, to -> currencyConversionService.convertAmountOrNull(amount, from, to) }

                val convertedAmounts = if (isUnified) {
                    val map = mutableMapOf<Long, BigDecimal>()
                    for (sub in subscriptions) {
                        if (!sub.currency.equals(displayCurrency, ignoreCase = true)) {
                            // Omit unconvertible subs; the row shows its native
                            // amount + currency rather than a mislabeled figure (#670).
                            currencyConversionService.convertAmountOrNull(
                                sub.amount, sub.currency, displayCurrency
                            )?.let { map[sub.id] = it }
                        }
                    }
                    map
                } else {
                    emptyMap()
                }

                // Order the active list so "needs attention" rises to the
                // top: unpaid-this-cycle subs first (sorted by next-payment
                // date ascending, nulls last), recently-paid subs at the
                // bottom (sorted by last-paid descending).
                //
                // Today-anchored cycle check (NOT schedule-anchored — the
                // schedule slides forward every time we advance, which used
                // to break this guard once any sub had been marked once).
                // Same rule as the mark-paid button (RecurringCharge.isRetap),
                // so a bill the button would accept never reads as paid.
                val today = java.time.LocalDate.now()
                val isPaidThisCycle: (com.pennywiseai.tracker.data.database.entity.SubscriptionEntity) -> Boolean = { sub ->
                    sub.lastPaidAt?.let { lastPaid ->
                        val nextLegitMark = subscriptionRepository.advance(lastPaid, sub.billingCycle)
                        sub.nextPaymentDate?.let { RecurringCharge.isRetap(lastPaid, nextLegitMark, it, today) }
                            ?: today.isBefore(nextLegitMark)
                    } ?: false
                }
                val (paid, unpaid) = subscriptions.partition(isPaidThisCycle)
                val ordered = unpaid.sortedWith(
                    compareBy(nullsLast()) { it.nextPaymentDate },
                ) + paid.sortedByDescending { it.lastPaidAt }
                val paidIds = paid.map { it.id }.toSet()

                _uiState.value = _uiState.value.copy(
                    activeSubscriptions = ordered,
                    paidThisCycleIds = paidIds,
                    endedSubscriptions = endedSubscriptions,
                    totalByCurrency = totalByCurrency,
                    convertedAmounts = convertedAmounts,
                    displayCurrency = if (isUnified) displayCurrency else baseCurrency,
                    isUnifiedMode = isUnified,
                    isLoading = false
                )
            }.collect()
        }
    }

    fun hideSubscription(subscriptionId: Long) {
        viewModelScope.launch {
            subscriptionRepository.hideSubscription(subscriptionId)
            _uiState.value = _uiState.value.copy(
                lastHiddenSubscription = _uiState.value.activeSubscriptions.find { it.id == subscriptionId }
            )
        }
    }

    fun undoHide() {
        _uiState.value.lastHiddenSubscription?.let { subscription ->
            viewModelScope.launch {
                subscriptionRepository.unhideSubscription(subscription.id)
                _uiState.value = _uiState.value.copy(lastHiddenSubscription = null)
            }
        }
    }

    fun markAsEnded(subscriptionId: Long) {
        viewModelScope.launch {
            val snapshot = _uiState.value.activeSubscriptions.find { it.id == subscriptionId }
            subscriptionRepository.markAsEnded(subscriptionId)
            _uiState.value = _uiState.value.copy(lastEndedSubscription = snapshot)
        }
    }

    fun undoEnd() {
        _uiState.value.lastEndedSubscription?.let { subscription ->
            viewModelScope.launch {
                subscriptionRepository.reactivateSubscription(subscription.id)
                _uiState.value = _uiState.value.copy(lastEndedSubscription = null)
            }
        }
    }

    fun reactivateSubscription(subscriptionId: Long) {
        viewModelScope.launch {
            subscriptionRepository.reactivateSubscription(subscriptionId)
        }
    }

    fun updateSubscription(
        id: Long,
        merchantName: String,
        amount: BigDecimal,
        nextPaymentDate: java.time.LocalDate?,
        category: String?,
        account: AccountBalanceEntity?,
        accountChanged: Boolean,
        totalPayments: Int?,
        paymentsMade: Int,
        share: BillShareInput,
    ) {
        viewModelScope.launch {
            val existing = subscriptionRepository.getSubscriptionById(id) ?: return@launch
            val (myShareAmount, shareSplitCount) = share.toColumns(existing, amount)
            subscriptionRepository.updateSubscription(
                existing.copy(
                    merchantName = merchantName.trim(),
                    amount = amount,
                    nextPaymentDate = nextPaymentDate,
                    category = category?.trim()?.takeIf { it.isNotEmpty() },
                    // Only re-key the funding account when the user actually touched
                    // the picker. Otherwise keep what's stored — the dialog can't
                    // pre-select an account that isn't in the balance list yet (e.g.
                    // one auto-captured from an SMS mandate), so blindly writing the
                    // picker's null would wipe that assignment. Picking clears via
                    // "No account" still work because that flips accountChanged. (#570)
                    bankName = if (accountChanged) account?.bankName ?: "Manual Entry" else existing.bankName,
                    accountLast4 = if (accountChanged) account?.accountLast4 else existing.accountLast4,
                    // The count runs only while the plan has an end, so removing the end resets it.
                    totalPayments = totalPayments,
                    paymentsMade = if (totalPayments == null) 0 else paymentsMade,
                    myShareAmount = myShareAmount,
                    shareSplitCount = shareSplitCount,
                    updatedAt = java.time.LocalDateTime.now()
                )
            )
        }
    }

    fun deleteSubscription(subscriptionId: Long) {
        viewModelScope.launch {
            subscriptionRepository.deleteSubscription(subscriptionId)
        }
    }

    /**
     * #412 — user-initiated "mark as paid" (or "mark as received" for
     * income-direction subscriptions). Creates the transaction + advances
     * the schedule, then publishes a snackbar message the UI consumes.
     */
    fun markAsPaid(subscriptionId: Long, paymentDate: java.time.LocalDate) {
        viewModelScope.launch {
            val result = markSubscriptionPaidUseCase.execute(subscriptionId, paymentDate)
            if (result is MarkSubscriptionPaidUseCase.Result.Created) {
                com.pennywiseai.tracker.worker.MoneyAlertWorker.enqueue(appContext)
            }
            val merchant = _uiState.value.activeSubscriptions.find { it.id == subscriptionId }?.merchantName
                ?: UiText.Res(R.string.calendar_kind_subscription)
            val message = when (result) {
                is MarkSubscriptionPaidUseCase.Result.Created ->
                    UiText.Res(R.string.subscriptions_msg_marked_paid, listOf(merchant, result.nextPaymentDate.format(com.pennywiseai.tracker.utils.AppDates.dateFormatter())))
                is MarkSubscriptionPaidUseCase.Result.Linked ->
                    UiText.Res(R.string.subscriptions_msg_linked, listOf(merchant, result.nextPaymentDate.format(com.pennywiseai.tracker.utils.AppDates.dateFormatter())))
                is MarkSubscriptionPaidUseCase.Result.AlreadyMarked ->
                    UiText.Res(R.string.subscriptions_msg_already_marked, listOf(merchant, result.nextPaymentDate.format(com.pennywiseai.tracker.utils.AppDates.dateFormatter())))
                MarkSubscriptionPaidUseCase.Result.NoScheduledDate ->
                    UiText.Res(R.string.subscriptions_msg_no_scheduled_date, listOf(merchant))
                MarkSubscriptionPaidUseCase.Result.SubscriptionNotFound ->
                    UiText.Res(R.string.subscriptions_msg_not_found)
                MarkSubscriptionPaidUseCase.Result.PaysAnotherBill ->
                    UiText.Res(R.string.price_update_failed, listOf(merchant))
            }
            val paid = result is MarkSubscriptionPaidUseCase.Result.Created || result is MarkSubscriptionPaidUseCase.Result.Linked
            // Read before the copy: a refresh during this wait would be overwritten by it.
            val finished = if (paid) finishedPlan(subscriptionId) else null
            _uiState.value = _uiState.value.copy(
                markPaidMessage = finished ?: message,
                settledSubscriptionId = subscriptionId.takeIf { paid } ?: _uiState.value.settledSubscriptionId,
            )
            announceBillPaid(subscriptionId, result)
        }
    }

    /** Tells the Chat tab about a payment the user just recorded or linked, at its own amount. */
    private suspend fun announceBillPaid(subscriptionId: Long, result: MarkSubscriptionPaidUseCase.Result) {
        val paymentId = when (result) {
            is MarkSubscriptionPaidUseCase.Result.Created -> result.transactionId
            is MarkSubscriptionPaidUseCase.Result.Linked -> result.transactionId
            else -> return
        }
        // The sheet offers expense rows to link even for an income subscription, so the
        // payment's own type isn't enough: the subscription must be a bill.
        val direction = subscriptionRepository.getSubscriptionById(subscriptionId)?.direction
        billPaidMoment(direction, transactionRepository.getTransactionById(paymentId))?.let(mascotMoments::announce)
    }

    /** "All 12 payments made" when that payment was a plan's last (#1061): its row has moved to Cancelled. */
    private suspend fun finishedPlan(subscriptionId: Long): UiText? =
        subscriptionRepository.getSubscriptionById(subscriptionId)
            ?.takeIf(RecurringCharge::isPlanDone)
            ?.let(::planDoneMessage)

    private fun planDoneMessage(sub: SubscriptionEntity): UiText =
        UiText.Res(R.string.subscriptions_msg_plan_done, listOf(sub.merchantName, sub.paymentsMade))

    /** Ends the settled check on [subscriptionId]'s row, unless a newer one took over. */
    fun clearSettled(subscriptionId: Long) {
        if (_uiState.value.settledSubscriptionId == subscriptionId) {
            _uiState.value = _uiState.value.copy(settledSubscriptionId = null)
        }
    }

    /** UI calls this after consuming the snackbar message. */
    fun clearMarkPaidMessage() {
        _uiState.value = _uiState.value.copy(markPaidMessage = null)
    }

    /**
     * Suggested-payment candidates for the mark-as-paid sheet (#412
     * follow-up). When an EXPENSE subscription is on auto-pay, the bank
     * SMS already created a transaction — we surface those here so the
     * user can link instead of creating a duplicate phantom.
     *
     * Matching: case-insensitive merchant exact, in the bill's currency, over
     * the last 30 days and after the bill's last payment, EXPENSE only, excluding
     * phantoms we've created ourselves and charges already recorded against a
     * bill (or marked recurring by hand, which looks the same). Of those,
     * [RecurringCharge.linkCandidates]: charges at the bill's price first, then any
     * at another price around its due date, which the sheet marks as a new price,
     * unless it's another bill's payment.
     * None for an income subscription, which an expense never pays.
     */
    suspend fun candidatesFor(
        sub: SubscriptionEntity,
    ): List<com.pennywiseai.tracker.data.database.entity.TransactionEntity> {
        if (sub.direction == SubscriptionDirection.INCOME) return emptyList()
        // A charge on or before the last payment is that payment, or older than it.
        val cutoff = listOfNotNull(java.time.LocalDate.now().minusDays(30), sub.lastPaidAt?.plusDays(1))
            .max().atStartOfDay()
        val charges = transactionRepository.findRecentExpensesByMerchant(
            merchant = sub.merchantName,
            currency = sub.currency,
            since = cutoff,
        )
        val bills = subscriptionRepository.activeExpenseSubscriptionsFor(sub.merchantName, sub.currency)
        return RecurringCharge.linkCandidates(sub, charges, bills, limit = 5)
    }

    /**
     * "Link and update" on a candidate at another price: link it as this cycle's
     * payment, and bill its amount from now on, every [billingCycle] (null keeps it).
     */
    fun linkWithNewPrice(subscriptionId: Long, transactionId: Long, billingCycle: String?) {
        viewModelScope.launch {
            val result = runCatching {
                markSubscriptionPaidUseCase.linkWithNewPrice(subscriptionId, transactionId, billingCycle)
            }.getOrElse { return@launch showError(subscriptionId) }
            val updated = subscriptionRepository.getSubscriptionById(subscriptionId)
            val message = if (result is MarkSubscriptionPaidUseCase.Result.Linked && updated != null) {
                priceUpdatedMessage(updated)
            } else {
                linkMessage(subscriptionId, result)
            }
            showLinkResult(subscriptionId, result, message)
        }
    }

    /**
     * Each active bill's charge at a new price that nothing has settled yet
     * ([RecurringCharge.pendingNewPrice]), for its row menu's "Update price".
     * Reads only the last [NEW_PRICE_LOOKBACK_DAYS] days, off the main thread, and
     * again only when the bills or those days' transactions change.
     */
    private fun watchNewPrices() {
        val from = java.time.LocalDate.now().minusDays(NEW_PRICE_LOOKBACK_DAYS).atStartOfDay()
        viewModelScope.launch {
            combine(
                subscriptionRepository.getActiveSubscriptions(),
                transactionRepository.getTransactionsBetweenDates(from, java.time.LocalDateTime.of(9999, 12, 31, 0, 0)),
            ) { subscriptions, transactions ->
                val spends = transactions.filter { it.transactionType in RecurringCharge.SPEND_TYPES }
                subscriptions.mapNotNull { sub ->
                    RecurringCharge.pendingNewPrice(sub, spends, bills = subscriptions)?.let { sub.id to it }
                }.toMap()
            }.flowOn(Dispatchers.Default).collect { pending ->
                _uiState.value = _uiState.value.copy(newPrices = pending)
            }
        }
    }

    /** "Update price" from a bill's menu: [transactionId] is its payment at a new price. */
    fun updatePrice(subscriptionId: Long, transactionId: Long) {
        viewModelScope.launch {
            val updated = runCatching { trackRepeatChargeUseCase.applyPriceChangeTo(subscriptionId, transactionId) }
                .getOrElse { return@launch showError(subscriptionId) }
            val merchant = _uiState.value.activeSubscriptions.find { it.id == subscriptionId }?.merchantName
                ?: UiText.Res(R.string.calendar_kind_subscription)
            _uiState.value = _uiState.value.copy(
                markPaidMessage = updated?.let(::priceUpdatedMessage)
                    ?: UiText.Res(R.string.price_update_failed, listOf(merchant)),
                settledSubscriptionId = subscriptionId.takeIf { updated != null } ?: _uiState.value.settledSubscriptionId,
            )
        }
    }

    private fun showError(subscriptionId: Long) {
        val merchant = _uiState.value.activeSubscriptions.find { it.id == subscriptionId }?.merchantName
            ?: UiText.Res(R.string.calendar_kind_subscription)
        _uiState.value = _uiState.value.copy(markPaidMessage = UiText.Res(R.string.price_update_error, listOf(merchant)))
    }

    private fun priceUpdatedMessage(sub: SubscriptionEntity): UiText =
        if (RecurringCharge.isPlanDone(sub)) {
            planDoneMessage(sub)
        } else {
            UiText.Res(
                R.string.recurring_alert_price_updated,
                listOf(
                    sub.merchantName,
                    CurrencyFormatter.formatCurrency(sub.amount, sub.currency),
                    sub.nextPaymentDate?.let(AppDates::dayMonth).orEmpty(),
                )
            )
        }

    /**
     * Link an existing bank-derived transaction as this subscription's
     * current-cycle payment. Advances the schedule; doesn't duplicate.
     */
    fun linkExistingTransaction(subscriptionId: Long, transactionId: Long) {
        viewModelScope.launch {
            val result = markSubscriptionPaidUseCase.linkExisting(subscriptionId, transactionId)
            showLinkResult(subscriptionId, result, linkMessage(subscriptionId, result))
        }
    }

    private fun linkMessage(subscriptionId: Long, result: MarkSubscriptionPaidUseCase.Result): UiText {
        val merchant = _uiState.value.activeSubscriptions.find { it.id == subscriptionId }?.merchantName
            ?: UiText.Res(R.string.calendar_kind_subscription)
        return when (result) {
            is MarkSubscriptionPaidUseCase.Result.Linked ->
                UiText.Res(R.string.subscriptions_msg_linked_existing, listOf(merchant, result.nextPaymentDate.format(AppDates.dateFormatter())))
            is MarkSubscriptionPaidUseCase.Result.AlreadyMarked ->
                UiText.Res(R.string.subscriptions_msg_already_marked, listOf(merchant, result.nextPaymentDate.format(AppDates.dateFormatter())))
            MarkSubscriptionPaidUseCase.Result.NoScheduledDate ->
                UiText.Res(R.string.subscriptions_msg_no_scheduled_date, listOf(merchant))
            MarkSubscriptionPaidUseCase.Result.SubscriptionNotFound ->
                UiText.Res(R.string.subscriptions_msg_not_found)
            MarkSubscriptionPaidUseCase.Result.PaysAnotherBill ->
                UiText.Res(R.string.price_update_failed, listOf(merchant))
            else -> UiText.Res(R.string.subscriptions_msg_linked_generic)
        }
    }

    private suspend fun showLinkResult(subscriptionId: Long, result: MarkSubscriptionPaidUseCase.Result, message: UiText) {
        val linked = result is MarkSubscriptionPaidUseCase.Result.Linked
        // Read before the copy: a refresh during this wait would be overwritten by it.
        val finished = if (linked) finishedPlan(subscriptionId) else null
        _uiState.value = _uiState.value.copy(
            markPaidMessage = finished ?: message,
            settledSubscriptionId = subscriptionId.takeIf { linked }
                ?: _uiState.value.settledSubscriptionId,
        )
        announceBillPaid(subscriptionId, result)
    }

    private companion object {
        /** A quarterly bill's cycle and its window, so an unanswered new price is still found. */
        const val NEW_PRICE_LOOKBACK_DAYS = 100L
    }
}

/**
 * The Chat tab's moment for a subscription the user just started tracking: a bill, so only
 * one the user pays. Null when nothing new was tracked, or for income.
 */
internal fun billTrackedMoment(direction: SubscriptionDirection?): MascotMoment.BillTracked? =
    MascotMoment.BillTracked.takeIf { direction == SubscriptionDirection.EXPENSE }

/**
 * The Chat tab's moment for a bill the user marked paid, carrying the [payment] recorded or
 * linked for it, in its own currency. Null when there's no payment, it's money coming in, or
 * the subscription ([direction]) isn't a bill: an expense linked to an income one isn't.
 */
internal fun billPaidMoment(direction: SubscriptionDirection?, payment: TransactionEntity?): MascotMoment.BillPaid? =
    payment?.takeIf { direction == SubscriptionDirection.EXPENSE && it.transactionType == TransactionType.EXPENSE }
        ?.let { MascotMoment.BillPaid(Money(it.amount, it.currency)) }

data class SubscriptionsUiState(
    val activeSubscriptions: List<SubscriptionEntity> = emptyList(),
    /** IDs of subs in [activeSubscriptions] whose current cycle is paid — used to drive the row badge. */
    val paidThisCycleIds: Set<Long> = emptySet(),
    val endedSubscriptions: List<SubscriptionEntity> = emptyList(),
    /** Header totals per currency (unified mode: [displayCurrency] plus any bill with no rate). */
    val totalByCurrency: Map<String, Money> = emptyMap(),
    val convertedAmounts: Map<Long, BigDecimal> = emptyMap(),
    val displayCurrency: String? = null,
    val isUnifiedMode: Boolean = false,
    val isLoading: Boolean = true,
    val lastHiddenSubscription: SubscriptionEntity? = null,
    val lastEndedSubscription: SubscriptionEntity? = null,
    /** Snackbar text after a mark-as-paid action; cleared by [SubscriptionsViewModel.clearMarkPaidMessage]. */
    val markPaidMessage: UiText? = null,
    /** The row the user just marked paid (or linked a payment to): its avatar settles into a check. */
    val settledSubscriptionId: Long? = null,
    /** Repeating payments found in history that aren't tracked yet. Never counted in the totals. */
    val suggestions: List<RecurringSuggestion> = emptyList(),
    val lastDismissedSuggestion: RecurringSuggestion? = null,
    /** Bill id → its charge at a new price nothing has settled yet: the row menu offers "Update price". */
    val newPrices: Map<Long, TransactionEntity> = emptyMap(),
)
