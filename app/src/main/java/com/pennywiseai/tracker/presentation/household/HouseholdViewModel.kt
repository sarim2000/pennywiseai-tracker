package com.pennywiseai.tracker.presentation.household

import androidx.annotation.StringRes
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdAccount
import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryMapEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdPreviewRow
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.database.entity.HouseholdSharingMode
import com.pennywiseai.tracker.data.household.BillStatus
import com.pennywiseai.tracker.data.household.HouseholdBills
import com.pennywiseai.tracker.data.household.HouseholdCategories
import com.pennywiseai.tracker.data.household.HouseholdGoals
import com.pennywiseai.tracker.data.household.HouseholdMailbox
import com.pennywiseai.tracker.data.household.HouseholdMonth
import com.pennywiseai.tracker.data.household.HouseholdOverview
import com.pennywiseai.tracker.data.household.HouseholdPairing
import com.pennywiseai.tracker.data.household.HouseholdSettle
import com.pennywiseai.tracker.data.household.HouseholdSync
import com.pennywiseai.tracker.data.household.PairingException
import com.pennywiseai.tracker.data.household.SettleUp
import com.pennywiseai.tracker.data.household.SharedGoal
import com.pennywiseai.tracker.data.household.width
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.loan.SplitRules
import com.pennywiseai.tracker.presentation.subscriptions.parseAmount
import com.pennywiseai.tracker.ui.security.BiometricAuthManager
import com.pennywiseai.tracker.utils.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/** One of my accounts with its share setting (off when it has no row yet). */
data class AccountShare(val account: HouseholdAccount, val shared: Boolean, val delay: HouseholdShareDelay)

/** What the Household screen shows about the household itself; null [household] means none yet. */
data class HouseholdState(
    val loaded: Boolean = false,
    val household: HouseholdEntity? = null,
    val me: HouseholdMemberEntity? = null,
    val partner: HouseholdMemberEntity? = null,
    val accounts: List<AccountShare> = emptyList(),
    val paused: Boolean = false,
) {
    val pairingPending get() = household?.let { it.epoch == 0L || it.nameEditedBy == null || (partner?.profileRevision ?: 0) == 0L } == true
}

/** Where a pairing in progress stands. Nothing of it survives leaving the screen. */
sealed interface PairingStep {
    data object None : PairingStep
    data object CreateForm : PairingStep
    data object JoinForm : PairingStep

    /** A shows QR1 and waits for QR2. */
    data class ShowInvite(val qr: String, val expiresAt: Long) : PairingStep

    /** B shows QR2 and the code. */
    data class ShowReply(val qr: String, val code: String) : PairingStep

    /** A scanned QR2: compare the code. */
    data class CompareCode(val code: String) : PairingStep
}

/** A change that shares more than before: shown with what it sends, then confirmed with the screen lock. */
sealed interface Broadening {
    data class Share(val account: HouseholdAccount, val delay: HouseholdShareDelay) : Broadening
    data object OnePot : Broadening
    data object Resume : Broadening
}

data class BroadeningPrompt(val change: Broadening, val preview: List<HouseholdPreviewRow>)

/**
 * A typed amount the partner's phone accepts too: locale separators read (Arabic "١٬٢٣٤٫٥" included),
 * positive, at most 18 whole digits.
 */
private fun typedAmount(text: String): BigDecimal? {
    val western = text.mapNotNull { c ->
        when {
            c == '٫' -> '.'
            // Only ever groups: as a comma it would read as the point ("١٬٠٠٠" as 1.000).
            c == '٬' -> null
            Character.isDigit(c) -> '0' + Character.digit(c, 10)
            else -> c
        }
    }.joinToString("")
    return parseAmount(western)?.takeIf { it.precision() - it.scale() <= 18 }
}

/** A household category to pick for a budget or a missing charge: one that exists, or one of mine not made yet. */
data class CategoryOption(val uid: String, val name: String)

/** The household month and what the Household screen edits it with. Empty until a household is active. */
data class HouseholdOverviewState(
    val month: HouseholdMonth? = null,
    /** Household category uid → name. */
    val names: Map<String, String> = emptyMap(),
    /** My entries "ask me" holds for a tap, newest first. */
    val held: List<HouseholdEntryEntity> = emptyList(),
    /** Budget and missing-charge choices: household categories, then mine that would make a new one. */
    val options: List<CategoryOption> = emptyList(),
    /** My categories with the household category each feeds. */
    val mapping: List<Pair<String, String>> = emptyList(),
    val myUid: String = "",
    /** Member uid → display name, for "Set by". */
    val members: Map<String, String> = emptyMap(),
    /** For a new budget or missing charge: what the household already uses, else my own. */
    val defaultCurrency: String = "INR",
    /** The household time zone: months and expense times follow it. */
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** The shared bills, soonest due first, and who can handle them. */
data class HouseholdBillsState(
    val bills: List<BillStatus> = emptyList(),
    val myUid: String = "",
    /** The other adult, to hand a bill to. */
    val partnerUid: String? = null,
    /** Member uid → display name. */
    val members: Map<String, String> = emptyMap(),
    /** The last complete fetch is old (or never happened): a partner's payment may not show yet. */
    val stale: Boolean = false,
    val lastSynced: Long? = null,
    /** The household time zone: due dates and marks follow it. */
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** Who owes whom, when this phone keeps track. Empty until a household with a partner is active. */
data class HouseholdSettleState(
    val on: Boolean = false,
    val settle: SettleUp? = null,
    val myUid: String = "",
    val partnerUid: String? = null,
    val partnerName: String = "",
    /** My share, in percent, of what either of us pays by the household default. */
    val myShare: Int = HouseholdSettle.HALF,
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** The shared goals, with what each member put in. Empty until a household is active. */
data class HouseholdGoalsState(
    val goals: List<SharedGoal> = emptyList(),
    val myUid: String = "",
    /** Member uid → display name. */
    val members: Map<String, String> = emptyMap(),
    val zone: ZoneId = ZoneId.systemDefault(),
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HouseholdViewModel @Inject constructor(
    private val sync: HouseholdSync,
    private val pairing: HouseholdPairing,
    private val biometric: BiometricAuthManager,
    private val conversion: CurrencyConversionService,
    preferences: UserPreferencesRepository,
) : ViewModel() {

    /** Bumped after pause/resume, which live outside Room. */
    private val pauseTick = MutableStateFlow(0)

    val state: StateFlow<HouseholdState> = sync.observeHousehold().flatMapLatest { hh ->
        if (hh == null) return@flatMapLatest flowOf(HouseholdState(loaded = true))
        combine(sync.observeMembers(hh.id), sync.observeAccounts(), sync.observeShares(), pauseTick) { members, accounts, shares, _ ->
            val byKey = shares.associateBy { it.bankName to it.accountLast4 }
            // An account turned on before its first transaction still shows.
            val all = (accounts + shares.map { HouseholdAccount(it.bankName, it.accountLast4) }).distinct()
            HouseholdState(
                loaded = true,
                household = hh,
                me = members.find { it.uid == hh.myMemberUid },
                partner = members.firstOrNull { it.uid != hh.myMemberUid && it.leftAt == null } ?: members.firstOrNull { it.uid != hh.myMemberUid },
                accounts = all.map { a ->
                    val s = byKey[a.bankName to a.accountLast4]
                    AccountShare(a, s?.shared == true, s?.delay ?: HouseholdShareDelay.ASK)
                },
                paused = sync.isPaused(hh.id),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HouseholdState())

    val overview: StateFlow<HouseholdOverviewState> = sync.observeHousehold().flatMapLatest { hh ->
        if (hh == null || hh.epoch == 0L) return@flatMapLatest flowOf(HouseholdOverviewState())
        val records = combine(
            sync.observeEntries(hh.id), sync.observeBudgets(hh.id), sync.observeCategories(hh.id), sync.observeHeld(hh.id), ::Records
        )
        val mine = combine(sync.observeLocalCategories(), sync.observeCategoryMap(), sync.observeMembers(hh.id), preferences.baseCurrency, ::Mine)
        val ticks = flow {
            while (true) {
                emit(Unit)
                delay(60_000)
            }
        }
        combine(records, mine, ticks) { r, m, _ -> overviewOf(hh, r, m) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HouseholdOverviewState())

    val bills: StateFlow<HouseholdBillsState> = sync.observeHousehold().flatMapLatest { hh ->
        if (hh == null || hh.epoch == 0L) return@flatMapLatest flowOf(HouseholdBillsState())
        // The minute tick moves the stale line and the due dates on while the screen stays open.
        val ticks = flow {
            while (true) {
                emit(Unit)
                delay(60_000)
            }
        }
        combine(sync.observeBills(hh.id), sync.observeEvents(hh.id), sync.observeMembers(hh.id), ticks) { bills, events, members, _ ->
            val zone = runCatching { ZoneId.of(hh.timeZone) }.getOrDefault(ZoneId.systemDefault())
            val byUid = events.associateBy { it.uid }
            val today = LocalDate.now(zone)
            HouseholdBillsState(
                bills = bills.filter { !it.tombstone }.map { HouseholdBills.status(it, byUid, today) }.sortedWith(compareBy({ it.due }, { it.bill.name })),
                myUid = hh.myMemberUid,
                partnerUid = members.firstOrNull { it.uid != hh.myMemberUid && it.leftAt == null }?.uid,
                members = members.associate { it.uid to it.displayName },
                // Also while a catch-up is still arriving: a payment made in the gap isn't here yet.
                stale = hh.catchupRequestId != null || hh.lastReceivedAt.let { it == null || System.currentTimeMillis() - it > STALE_AFTER_MS },
                lastSynced = hh.lastReceivedAt,
                zone = zone,
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HouseholdBillsState())

    val settle: StateFlow<HouseholdSettleState> = sync.observeHousehold().flatMapLatest { hh ->
        if (hh == null || hh.epoch == 0L) return@flatMapLatest flowOf(HouseholdSettleState())
        combine(sync.observeEntries(hh.id), sync.observeEvents(hh.id), sync.observeMembers(hh.id), sync.observeSettleUp(hh)) { entries, events, members, on ->
            val partner = members.firstOrNull { it.uid != hh.myMemberUid && it.leftAt == null }
            HouseholdSettleState(
                on = on,
                settle = partner?.let { HouseholdSettle.of(entries, events, hh.myMemberUid, it.uid) },
                myUid = hh.myMemberUid,
                partnerUid = partner?.uid,
                partnerName = partner?.displayName.orEmpty(),
                myShare = HouseholdSettle.shareOf(hh.defaultSplit, hh.myMemberUid),
                zone = runCatching { ZoneId.of(hh.timeZone) }.getOrDefault(ZoneId.systemDefault()),
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HouseholdSettleState())

    val goals: StateFlow<HouseholdGoalsState> = sync.observeHousehold().flatMapLatest { hh ->
        if (hh == null || hh.epoch == 0L) return@flatMapLatest flowOf(HouseholdGoalsState())
        combine(sync.observeGoals(hh.id), sync.observeEvents(hh.id), sync.observeMembers(hh.id)) { goals, events, members ->
            HouseholdGoalsState(
                goals = HouseholdGoals.of(goals, events),
                myUid = hh.myMemberUid,
                members = members.associate { it.uid to it.displayName },
                zone = runCatching { ZoneId.of(hh.timeZone) }.getOrDefault(ZoneId.systemDefault()),
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HouseholdGoalsState())

    private data class Records(
        val entries: List<HouseholdEntryEntity>,
        val budgets: List<HouseholdBudgetEntity>,
        val categories: List<HouseholdCategoryEntity>,
        val held: List<HouseholdEntryEntity>,
    )

    private data class Mine(
        val local: List<CategoryEntity>,
        val map: List<HouseholdCategoryMapEntity>,
        val members: List<HouseholdMemberEntity>,
        val baseCurrency: String,
    )

    private fun overviewOf(hh: HouseholdEntity, r: Records, m: Mine): HouseholdOverviewState {
        val zone = runCatching { ZoneId.of(hh.timeZone) }.getOrDefault(ZoneId.systemDefault())
        val live = r.categories.filter { !it.tombstone }
        val names = live.associate { it.uid to it.name }
        val mapped = m.map.associate { it.localCategory to it.householdCategoryUid }
        val target = m.local.associate { it.name to (mapped[it.name] ?: HouseholdCategories.uidFor(it.name)) }
        val newOnes = m.local.filter { it.name !in mapped }.map { CategoryOption(HouseholdCategories.uidFor(it.name), it.name) }
        val used = (r.entries.filter { !it.tombstone } + r.held).map { it.currency } + r.budgets.map { it.currency }
        return HouseholdOverviewState(
            month = HouseholdOverview.month(r.entries, r.budgets, zone, System.currentTimeMillis()),
            names = names,
            held = r.held,
            options = (live.map { CategoryOption(it.uid, it.name) } + newOnes).distinctBy { it.uid }.sortedBy { it.name.lowercase() },
            mapping = m.local.map { it.name to (names[target.getValue(it.name)] ?: it.name) },
            myUid = hh.myMemberUid,
            members = m.members.associate { it.uid to it.displayName },
            defaultCurrency = used.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: m.baseCurrency,
            zone = zone,
        )
    }

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _step = MutableStateFlow<PairingStep>(PairingStep.None)
    val step: StateFlow<PairingStep> = _step.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<Int?>(null)
    val error: StateFlow<Int?> = _error.asStateFlow()

    private val _prompt = MutableStateFlow<BroadeningPrompt?>(null)
    val prompt: StateFlow<BroadeningPrompt?> = _prompt.asStateFlow()

    /** Pairing is offered only where a mailbox is set (debug builds until one is deployed). */
    val available: Boolean = HouseholdMailbox.DEFAULT_URL.isNotEmpty()

    // The ceremony's objects stay here, never in saved state: a closed screen abandons the pairing.
    private var invitation: HouseholdPairing.Invitation? = null
    private var accepted: HouseholdPairing.Accepted? = null
    private var joining: HouseholdPairing.Joining? = null
    private var pairingJob: Job? = null
    private var form = Form("", "", "")

    private data class Form(val name: String, val timeZone: String, val displayName: String)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            sync.onOpen()
            state.map { value -> value.household?.takeIf { value.pairingPending && it.syncStopped == null }?.id }
                .distinctUntilChanged()
                .collectLatest { id ->
                    if (id == null) return@collectLatest
                    repeat(WAIT_POLLS) {
                        sync.onOpen()
                        delay(5_000)
                    }
                }
        }
    }

    fun clearError() {
        _error.value = null
    }

    // ---- pairing ----

    fun startCreate() = _step.update { PairingStep.CreateForm }

    fun startJoin() = _step.update { PairingStep.JoinForm }

    fun cancelPairing() {
        // A mailbox request still running must not bring the QR back.
        pairingJob?.cancel()
        clearPairing()
    }

    private fun clearPairing() {
        invitation = null
        accepted = null
        joining = null
        _step.value = PairingStep.None
    }

    /** A: shows a fresh QR1. Also used for "new code" after one expired. */
    fun createInvite(name: String, timeZone: String, displayName: String) {
        pairingWork {
            form = Form(name, timeZone, displayName)
            val inv = withContext(Dispatchers.IO) { pairing.invite() }
            invitation = inv
            _step.value = PairingStep.ShowInvite(inv.text, inv.expiresAt)
        }
    }

    fun newInvite() = createInvite(form.name, form.timeZone, form.displayName)

    /** A: QR2 scanned or pasted. */
    fun accept(text: String) = pairingWork {
        val inv = invitation ?: return@pairingWork
        val acc = withContext(Dispatchers.IO) { pairing.accept(inv, text) }
        accepted = acc
        _step.value = PairingStep.CompareCode(acc.code)
    }

    /** B: QR1 scanned or pasted. */
    fun join(text: String, displayName: String) = pairingWork {
        form = form.copy(displayName = displayName)
        val j = withContext(Dispatchers.IO) { pairing.join(text) }
        joining = j
        _step.value = PairingStep.ShowReply(j.text, j.code)
    }

    /** Both people saw the same code. */
    fun codesMatch() = pairingWork {
        try {
            val invite = accepted
            val reply = joining
            val details = form
            withContext(Dispatchers.IO) {
                if (invite != null) pairing.confirm(invite, details.name, details.timeZone, details.displayName)
                else if (reply != null) pairing.confirm(reply, details.displayName)
            }
        } catch (e: PairingException) {
            // Too late to confirm: back to the expired invite, which offers a new code.
            if (e.reason == PairingException.Reason.EXPIRED) {
                val inv = invitation
                if (inv != null) {
                    _step.value = PairingStep.ShowInvite(inv.text, inv.expiresAt)
                } else {
                    joining = null
                    _step.value = PairingStep.JoinForm
                }
            }
            throw e
        }
        clearPairing()
    }

    // ---- sharing ----

    /** Turning an account off or giving it a longer delay narrows sharing: no prompt. Anything wider asks first. */
    fun setShare(share: AccountShare, shared: Boolean, delay: HouseholdShareDelay) {
        val wider = (shared && !share.shared) || (shared && delay.width > share.delay.width)
        if (wider) {
            ask(Broadening.Share(share.account, delay))
            return
        }
        viewModelScope.launch {
            // Checked again against what is stored: this screen's state may lag a change still being written.
            sync.setShare(share.account.bankName, share.account.accountLast4, shared, delay, narrowOnly = true)
            // Turning one off leaves "one pot".
            if (!shared && state.value.household?.sharingMode == HouseholdSharingMode.ONE_POT) {
                sync.setMode(HouseholdSharingMode.SELECTED, emptyList())
            }
        }
    }

    fun setMode(mode: HouseholdSharingMode) {
        if (mode == HouseholdSharingMode.ONE_POT) {
            ask(Broadening.OnePot)
            return
        }
        viewModelScope.launch { sync.setMode(mode, emptyList()) }
    }

    fun pause() = viewModelScope.launch {
        withContext(Dispatchers.IO) { sync.pause() }
        pauseTick.update { it + 1 }
    }

    fun resume() = ask(Broadening.Resume)

    private fun ask(change: Broadening) {
        viewModelScope.launch { prompt(change) }
    }

    private suspend fun prompt(change: Broadening) {
        val account = (change as? Broadening.Share)?.account
        val rows = when (change) {
            is Broadening.Share -> sync.preview(account)
            Broadening.OnePot -> sync.preview(null)
            Broadening.Resume -> state.value.household?.let { hh -> sync.pausedAccounts(hh.id).flatMap { sync.preview(it) } }.orEmpty()
                .sortedByDescending { it.dateTime }.take(3)
        }
        _prompt.value = BroadeningPrompt(change, rows)
    }

    fun dismissPrompt() {
        _prompt.value = null
    }

    /** Broadening needs the screen lock (the app lock's prompt); a phone without one just goes ahead. */
    fun confirmPrompt(activity: FragmentActivity, displayed: BroadeningPrompt) {
        if (_prompt.value !== displayed) return
        val change = displayed.change
        biometric.authenticate(
            activity = activity,
            title = activity.getString(R.string.household_reauth_title),
            subtitle = activity.getString(R.string.household_reauth_subtitle),
            description = "",
            onSuccess = {
                if (_prompt.value === displayed && _prompt.compareAndSet(displayed, null)) {
                    viewModelScope.launch { apply(change) }
                }
            },
            onError = { _error.value = R.string.household_error_auth }
        )
    }

    private suspend fun apply(change: Broadening) {
        when (change) {
            is Broadening.Share -> sync.setShare(change.account.bankName, change.account.accountLast4, true, change.delay)
            Broadening.OnePot -> sync.setMode(HouseholdSharingMode.ONE_POT, state.value.accounts.map { it.account })
            Broadening.Resume -> {
                withContext(Dispatchers.IO) { sync.resume() }
                pauseTick.update { it + 1 }
            }
        }
    }

    // ---- the household month ----

    /** Pull to refresh: one sync now, waited for. */
    fun refresh() {
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            try {
                if (withContext(Dispatchers.IO) { sync.sync() }) _error.value = R.string.household_error_network
            } finally {
                _refreshing.value = false
            }
        }
    }

    fun share(entryUid: String) = viewModelScope.launch(Dispatchers.IO) { sync.release(entryUid) }

    /** "Keep mine" on a held entry, or "This is a duplicate" on one of mine: it's taken back. */
    fun withdraw(entryUid: String) = viewModelScope.launch(Dispatchers.IO) { sync.withdraw(entryUid) }

    /** Saves a budget line; an empty [amount] removes it. Returns false when [amount] isn't a positive amount. */
    fun setBudget(category: CategoryOption, currency: String, amount: String): Boolean {
        val value = amount.takeIf { it.isNotBlank() }?.let { typedAmount(it) ?: return false }
        viewModelScope.launch(Dispatchers.IO) { sync.setBudget(category.uid, category.name, currency, value) }
        return true
    }

    /** Returns false when [amount] isn't a positive amount. */
    fun addMissing(amount: String, currency: String, description: String, category: CategoryOption?): Boolean {
        val value = typedAmount(amount) ?: return false
        viewModelScope.launch(Dispatchers.IO) {
            if (category != null) sync.setCategoryIfMissing(category.uid, category.name)
            sync.addMissing(value, currency, description, category?.uid)
        }
        return true
    }

    fun mapCategory(localCategory: String, householdCategory: CategoryOption?) = viewModelScope.launch(Dispatchers.IO) {
        if (householdCategory != null) sync.setCategoryIfMissing(householdCategory.uid, householdCategory.name)
        sync.mapCategory(localCategory, householdCategory?.uid)
    }

    // ---- shared bills ----

    /**
     * Adds a bill ([old] null) or changes the fields that differ from [old], the bill as the form opened it,
     * so a partner's change synced meanwhile (a hand-over, say) stands. An empty [amount] means it varies.
     * Returns false when [amount] isn't a positive amount.
     */
    fun saveBill(old: HouseholdBillEntity?, name: String, amount: String, currency: String, firstDue: LocalDate, everyMonths: Int, assignee: String): Boolean {
        val value = amount.takeIf { it.isNotBlank() }?.let { typedAmount(it) ?: return false }
        viewModelScope.launch(Dispatchers.IO) {
            if (old == null) {
                sync.addBill(name, value, currency, firstDue, everyMonths, assignee)
                return@launch
            }
            val amountChanged = if (value == null || old.amount == null) value != old.amount else value.compareTo(old.amount) != 0
            val moneyChanged = amountChanged || currency != old.currency
            val scheduleChanged = firstDue != old.firstDue || everyMonths != old.everyMonths
            sync.editBill(old.uid) { live ->
                live.copy(
                    name = if (name != old.name) name else live.name,
                    amount = if (moneyChanged) value else live.amount,
                    currency = if (moneyChanged) currency else live.currency,
                    firstDue = if (scheduleChanged) firstDue else live.firstDue,
                    everyMonths = if (scheduleChanged) everyMonths else live.everyMonths,
                    assigneeMemberUid = if (assignee != old.assigneeMemberUid) assignee else live.assigneeMemberUid
                )
            }
        }
        return true
    }

    /** Paid (with the bill's amount when fixed) or skipped, for the occurrence the screen shows. */
    fun markBill(status: BillStatus, skipped: Boolean) = viewModelScope.launch(Dispatchers.IO) { sync.markBill(status.bill.uid, status.due, skipped) }

    fun reassignBill(uid: String, assignee: String) = viewModelScope.launch(Dispatchers.IO) { sync.editBill(uid) { it.copy(assigneeMemberUid = assignee) } }

    fun endBill(uid: String) = viewModelScope.launch(Dispatchers.IO) { sync.editBill(uid) { it.copy(tombstone = true) } }

    // ---- settle-up ----

    fun setSettleUp(on: Boolean) {
        state.value.household?.let { sync.setSettleUp(it.id, on) }
    }

    fun setDefaultSplit(myShare: Int) = viewModelScope.launch(Dispatchers.IO) { sync.setDefaultSplit(myShare) }

    /** The split of one of my entries: the payer's share in percent, [HouseholdSettle.JOINT], or null for half each. */
    fun setSplit(entryUid: String, rule: String?) = viewModelScope.launch(Dispatchers.IO) { sync.setSplit(entryUid, rule) }

    /**
     * Records [amount] of [balance] as paid, from whoever owes it, then tells [done] whether it was stored.
     * Returns false when [amount] can't be paid in its currency or is more than is owed.
     */
    fun settle(balance: Money, amount: String, done: (Boolean) -> Unit): Boolean {
        val value = typedAmount(amount)?.takeIf { HouseholdSettle.payable(it, balance.currency) && it <= balance.amount.abs() } ?: return false
        val s = settle.value
        val partner = s.partnerUid
        viewModelScope.launch {
            done(
                partner != null && withContext(Dispatchers.IO) {
                    val (from, to) = if (balance.amount.signum() > 0) partner to s.myUid else s.myUid to partner
                    sync.settle(from, to, value, balance.currency)
                }
            )
        }
        return true
    }

    fun undoSettlement(uid: String) = viewModelScope.launch(Dispatchers.IO) { sync.undoSettlement(uid) }

    // ---- shared goals ----

    /**
     * Adds a goal ([old] null) or changes the fields that differ from [old], the goal as the form opened it, so a
     * partner's edit synced meanwhile stands. Returns false when [target] isn't a positive amount whole in
     * [currency]'s minor unit, so the form stays open rather than closing on a target that would round away.
     */
    fun saveGoal(old: HouseholdGoalEntity?, name: String, target: String, currency: String, deadline: LocalDate?): Boolean {
        val value = typedAmount(target)?.takeIf { HouseholdSettle.payable(it, currency) } ?: return false
        viewModelScope.launch(Dispatchers.IO) {
            if (old == null) {
                sync.addGoal(name, value, currency, deadline)
                return@launch
            }
            sync.editGoal(old.uid) { live ->
                live.copy(
                    name = if (name != old.name) name else live.name,
                    target = if (value.compareTo(old.target) != 0) value else live.target,
                    deadline = if (deadline != old.deadline) deadline else live.deadline
                )
            }
        }
        return true
    }

    fun removeGoal(uid: String) = viewModelScope.launch(Dispatchers.IO) { sync.editGoal(uid) { it.copy(tombstone = true) } }

    /**
     * Records that I put [amount] in [currency] toward [goal]. Another currency is converted into the goal's
     * here, at the app's latest rate, and frozen. Returns false when [amount] isn't a positive amount; [done] gets null
     * once it's stored, else what to tell me.
     */
    fun contribute(goal: HouseholdGoalEntity, amount: String, currency: String, done: (Int?) -> Unit): Boolean {
        val value = typedAmount(amount) ?: return false
        if (currency == goal.currency && !HouseholdSettle.payable(value, currency)) return false
        viewModelScope.launch {
            done(
                withContext(Dispatchers.IO) {
                    if (currency == goal.currency) {
                        return@withContext if (sync.contribute(goal.uid, value)) null else R.string.household_settle_failed
                    }
                    val rate = runCatching { conversion.getExchangeRate(currency, goal.currency) }.getOrNull() ?: return@withContext R.string.household_goal_no_rate
                    // Rounded once, to the goal currency's minor unit as the partner's phone checks it.
                    val converted = value.multiply(rate).setScale(SplitRules.fractionDigits(goal.currency), RoundingMode.HALF_UP)
                    if (converted.signum() <= 0) return@withContext R.string.household_goal_too_small
                    if (sync.contribute(goal.uid, converted, value, currency)) null else R.string.household_settle_failed
                }
            )
        }
        return true
    }

    fun undoContribution(uid: String) = viewModelScope.launch(Dispatchers.IO) { sync.undoContribution(uid) }

    // ---- leave and remove ----

    fun leave() = viewModelScope.launch(Dispatchers.IO) { sync.leave() }

    fun remove() = work { withContext(Dispatchers.IO) { sync.remove() } }

    private fun pairingWork(block: suspend () -> Unit) {
        work(block)?.let { pairingJob = it }
    }

    /** One step at a time: a second tap before the screen shows "busy" is dropped, not run alongside. */
    private fun work(block: suspend () -> Unit): Job? {
        if (_busy.value) return null
        _busy.value = true
        _error.value = null
        return viewModelScope.launch {
            try {
                block()
            } catch (e: PairingException) {
                _error.value = e.reason.message
            } catch (e: HouseholdMailbox.MailboxException) {
                _error.value = R.string.household_error_network
            } catch (e: IOException) {
                _error.value = R.string.household_error_network
            } finally {
                _busy.value = false
            }
        }
    }

    private companion object {
        /** About the 5 minutes a joiner may wait for the inviter to register. */
        const val WAIT_POLLS = 60

        /** A fetch older than this may be missing a partner's payment: the bills say so. */
        const val STALE_AFTER_MS = 60 * 60 * 1000L

        @get:StringRes
        val PairingException.Reason.message get() = when (this) {
            PairingException.Reason.NOT_A_CODE -> R.string.household_error_not_a_code
            PairingException.Reason.WRONG_INVITE -> R.string.household_error_wrong_invite
            PairingException.Reason.EXPIRED -> R.string.household_error_expired
            PairingException.Reason.BAD_SIGNATURE -> R.string.household_error_bad_signature
        }
    }
}
