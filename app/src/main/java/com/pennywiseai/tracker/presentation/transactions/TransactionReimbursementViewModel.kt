package com.pennywiseai.tracker.presentation.transactions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.LinkedTransaction
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MoneyBack
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.refund.MoneyBackTotals
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Money back on the transaction screen (#1389, #1525). On a purchase: the incoming rows
 * linked to it, linking more from the "What paid it back?" sheet, or marking it waiting.
 * On money received: the purchases it paid back, linking more from the "What did it pay
 * back?" sheet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class TransactionReimbursementViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val userPreferencesRepository: com.pennywiseai.tracker.data.preferences.UserPreferencesRepository,
    private val ignoredAccountsStore: com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore,
) : ViewModel() {

    private val transaction = MutableStateFlow<TransactionEntity?>(null)

    fun setTransaction(txn: TransactionEntity?) { transaction.value = txn }

    private val id = transaction.map { it?.id }.distinctUntilChanged()

    /** The incoming rows linked to the open purchase, oldest first. */
    val moneyBack: StateFlow<List<LinkedTransaction>> = id
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else transactionRepository.observeMoneyBackOf(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The purchases the open row paid back, when it's money received. */
    val paysBack: StateFlow<List<LinkedTransaction>> = id
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else transactionRepository.observeMoneyBackFor(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Whether the open row can take (more) money back: a purchase the rules allow, with
     * something left, that counts in some total. A card purchase while card spend isn't
     * counted as an expense, or one on an ignored account, counts nowhere: linking money to
     * it would take that money out of income for nothing.
     */
    val canLink: StateFlow<Boolean> = combine(
        transaction, userPreferencesRepository.countCreditCardAsExpense, ignoredAccountsStore.keysFlow
    ) { txn, creditAsExpense, ignored -> Triple(txn, creditAsExpense, ignored) }
        .mapLatest { (txn, creditAsExpense, ignored) ->
            txn != null && MoneyBack.leftOn(txn).signum() > 0 &&
                MoneyBackTotals.countsInTotals(txn, creditAsExpense, ignored) && transactionRepository.canTakeMoneyBack(txn)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Why the open purchase counts in no total, when that is what keeps it from taking
     * money back: the "What paid it back?" sheet says so instead of an unexplained empty list.
     */
    val uncounted: StateFlow<MoneyBackTotals.Uncounted?> = combine(
        transaction, userPreferencesRepository.countCreditCardAsExpense, ignoredAccountsStore.keysFlow
    ) { txn, creditAsExpense, ignored ->
        txn?.takeIf { it.transactionType != TransactionType.INCOME }?.let { MoneyBackTotals.uncountedReason(it, creditAsExpense, ignored) }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The day the user's budget month starts, for the sheet's "comes off the spending of" line. */
    val cycleStartDay: StateFlow<Int> = userPreferencesRepository.budgetCycleStartDay
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.pennywiseai.tracker.domain.model.BudgetCycle.DEFAULT_START_DAY)

    /**
     * An old reimbursement link (#1389): kept as it was, never turned into money back, and
     * still shown as the payment that paid it.
     */
    val oldPayment: StateFlow<TransactionEntity?> = transaction
        .map { it?.reimbursedById }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else transactionRepository.observeReimbursementPayment(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Expenses an old reimbursement link (#1389) says the open payment paid back. */
    val oldPaidBack: StateFlow<List<TransactionEntity>> = transaction
        .map { txn -> txn?.takeIf { it.transactionType == TransactionType.INCOME }?.id }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else transactionRepository.observeReimbursedBy(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    /**
     * On money received with something free: the purchases it could have paid back that count
     * in some total, so a link takes the money off something ([MoneyBackTotals.countsInTotals]).
     * Null when the open row can't pay money back at all.
     */
    private val payable: StateFlow<List<TransactionEntity>?> = combine(
        transaction, userPreferencesRepository.countCreditCardAsExpense, ignoredAccountsStore.keysFlow
    ) { txn, creditAsExpense, ignored -> Triple(txn, creditAsExpense, ignored) }
        .mapLatest { (txn, creditAsExpense, ignored) -> purchasesFor(txn, creditAsExpense, ignored) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Whether the open row is money received that can pay (more) purchases back. One an old
     * reimbursement link (#1389) says paid expenses back stays as it was.
     */
    val canPay: StateFlow<Boolean> = combine(payable, oldPaidBack) { purchases, old -> purchases != null && old.isEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * How many purchases waiting to be paid back the open payment could link to. Only these
     * put the link row on the screen by themselves: any purchase at all would put it on every
     * salary. The menu's "Link to a purchase" reaches the rest.
     */
    val purchasesToLink: StateFlow<Int> = payable
        .map { purchases -> purchases.orEmpty().count { it.reimbursementStatus == ReimbursementStatus.PENDING } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private suspend fun purchasesFor(txn: TransactionEntity?, creditAsExpense: Boolean, ignored: Set<String>): List<TransactionEntity>? {
        if (txn == null || txn.transactionType != TransactionType.INCOME || MoneyBack.freeOn(txn).signum() <= 0) return null
        if (!transactionRepository.canPayMoneyBack(txn)) return null
        return transactionRepository.getPurchasesPaidBackCandidates(txn, includeCredit = creditAsExpense).filter { MoneyBackTotals.countsInTotals(it, creditAsExpense, ignored) }
    }

    /** The "What did it pay back?" sheet's choices; null while loading. */
    private val _purchaseCandidates = MutableStateFlow<List<TransactionEntity>?>(null)
    val purchaseCandidates: StateFlow<List<TransactionEntity>?> = _purchaseCandidates.asStateFlow()
    private var purchaseCandidatesJob: Job? = null

    fun loadPurchaseCandidates() {
        val txn = transaction.value ?: return
        purchaseCandidatesJob?.cancel()
        _purchaseCandidates.value = null
        purchaseCandidatesJob = viewModelScope.launch {
            // A cancelled load (a newer one replaced it) must not write its empty fallback.
            _purchaseCandidates.value = try {
                purchasesFor(txn, userPreferencesRepository.countCreditCardAsExpense.first(), ignoredAccountsStore.keysFlow.first()).orEmpty()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    /** Links the open payment to [purchaseIds], in the order they were ticked. */
    fun linkPurchases(purchaseIds: List<Long>) {
        val id = transaction.value?.id ?: return
        if (purchaseIds.isEmpty() || !canPay.value) return
        viewModelScope.launch {
            transactionRepository.linkPurchasesPaidBack(id, purchaseIds)
            _changed.tryEmit(Unit)
        }
    }

    /** The sheet's choices, with something free on each; null while loading. */
    private val _candidates = MutableStateFlow<List<TransactionEntity>?>(null)
    val candidates: StateFlow<List<TransactionEntity>?> = _candidates.asStateFlow()
    private var candidatesJob: Job? = null

    /** Fires after each change, so the screen reloads the transaction. */
    private val _changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changed: SharedFlow<Unit> = _changed.asSharedFlow()

    fun loadCandidates() {
        val txn = transaction.value ?: return
        candidatesJob?.cancel()
        _candidates.value = null
        candidatesJob = viewModelScope.launch {
            // A cancelled load (a newer one replaced it) must not write its empty fallback.
            _candidates.value = try {
                transactionRepository.getMoneyBackCandidates(txn)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    /** Links [refundIds] to the open purchase, in the order they were ticked. */
    fun link(refundIds: List<Long>) {
        val id = transaction.value?.id ?: return
        if (refundIds.isEmpty() || !canLink.value) return
        viewModelScope.launch {
            transactionRepository.linkMoneyBack(id, refundIds)
            _changed.tryEmit(Unit)
        }
    }

    /** Unlinks [otherId] from the open row, whichever side of the link it is on. */
    fun unlink(otherId: Long) {
        val txn = transaction.value ?: return
        viewModelScope.launch {
            if (txn.transactionType == TransactionType.INCOME) {
                transactionRepository.unlinkMoneyBack(otherId, txn.id)
            } else {
                transactionRepository.unlinkMoneyBack(txn.id, otherId)
            }
            _changed.tryEmit(Unit)
        }
    }

    /** Waiting to be paid back: what the menu's "Mark as reimbursable" sets. */
    fun markPending() = set(ReimbursementStatus.PENDING)

    /** Paid back by cash, or a payment PennyWise didn't record: nothing to link. */
    fun markReimbursedUnlinked() = set(ReimbursementStatus.REIMBURSED)

    fun clear() = set(null)

    private fun set(status: ReimbursementStatus?) {
        val id = transaction.value?.id ?: return
        viewModelScope.launch {
            transactionRepository.setReimbursement(id, status)
            _changed.tryEmit(Unit)
        }
    }
}
