package com.pennywiseai.tracker.data.household

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.HouseholdAccount
import com.pennywiseai.tracker.data.database.entity.HouseholdAccountShareEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryMapEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdChoiceEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventKind
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdInboxEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipLogEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdOutboxEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdOutboxKind
import com.pennywiseai.tracker.data.database.entity.HouseholdPreviewRow
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.database.entity.HouseholdSharingMode
import com.pennywiseai.tracker.data.database.entity.HouseholdSyncStop
import com.pennywiseai.tracker.data.database.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The household sync client (docs/household-protocol.md, "Publishing", "Leave",
 * "Catch-up"): turns my shared spending into signed entries in the outbox, and
 * one [sync] fetches and applies the mailbox, answers catch-up requests and
 * uploads what's due. Household rows live only in the household tables, so a
 * partner's entry never reaches personal totals, budgets, analytics, AI context
 * or the MCP relay, which all read personal tables.
 */
@Singleton
class HouseholdSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: PennyWiseDatabase,
    private val mailbox: HouseholdMailbox,
    private val work: HouseholdWork
) {
    private val dao = db.householdDao()
    private val prefs = context.getSharedPreferences("household", Context.MODE_PRIVATE)
    internal val keys: KeystoreDeviceKeys by lazy { KeystoreDeviceKeys(context) }
    private val lock = Mutex()
    // Sharing choices and the final upload check are ordered with the mailbox put.
    private val sharingLock = Mutex()
    private val remindLock = Mutex()
    private val epochKeys = HashMap<String, ByteArray>()

    /** Bumped by [pause], [resume] and [setSettleUp], which live outside Room. */
    private val localChanges = MutableStateFlow(0)

    /** The last cursor the mailbox confirmed this process; a failed ack is sent again on the next sync. */
    private var acked: String? = null

    /** Play gate: until Play allows it, the Play build shares only what was typed in, never SMS-derived rows. */
    private val allowMessageDerived = BuildConfig.IS_FDROID_BUILD || BuildConfig.DEBUG

    // ---- triggers ----

    /** Republishes on any transaction or sharing change while a household syncs; runs for the app's life. */
    @OptIn(FlowPreview::class)
    suspend fun watch() {
        combine(dao.observeHousehold(), dao.observeShares()) { hh, shares -> hh?.takeIf { it.syncStopped == null }?.id to shares }
            .distinctUntilChanged()
            .collectLatest { (id, shares) ->
                if (id == null) return@collectLatest
                work.ensurePeriodic()
                // Even with every account off: a delete of an already published entry still sends its tombstone.
                db.invalidationTracker.createFlow("transactions").debounce(1_000).collect { publishChanges() }
            }
    }

    /** App opened, or the Household screen: fetch now. */
    suspend fun onOpen() {
        val hh = dao.household() ?: return
        if (hh.syncStopped == null) work.syncNow()
    }

    // ---- what the Household screen shows ----

    fun observeHousehold() = dao.observeHousehold()

    fun observeMembers(householdId: String) = dao.observeMembers(householdId)

    fun observeShares() = dao.observeShares()

    fun observeAccounts() = dao.observeAccounts()

    fun observeEntries(householdId: String) = dao.observeEntries(householdId).map { entries ->
        entries.mapNotNull { it.publishedEntry() }
    }

    fun observeBudgets(householdId: String) = dao.observeBudgets(householdId)

    fun observeCategories(householdId: String) = dao.observeCategories(householdId)

    fun observeBills(householdId: String) = dao.observeBills(householdId)

    fun observeEvents(householdId: String) = dao.observeEvents(householdId)

    fun observeGoals(householdId: String) = dao.observeGoals(householdId)

    fun observeCategoryMap() = dao.observeCategoryMap()

    fun observeHeld(householdId: String) = dao.observeHeld(householdId)

    fun observePaused(householdId: String) = localChanges.map { isPaused(householdId) }

    /** Whether this phone keeps track of who owes whom; my own choice, never published. */
    fun observeSettleUp(household: HouseholdEntity) = localChanges.map { isSettleUpOn(household) }

    fun observeTransactionStatus(transactionId: Long) = dao.observeTransactionStatus(transactionId)

    /** My own categories, which feed the household category of the same name unless mapped elsewhere. */
    fun observeLocalCategories() = db.categoryDao().getVisibleExpenseCategories()

    /** Whether one of my transactions may go to the household on this build at all (the Play gate). */
    fun canShare(smsBody: String?, smsSender: String?) = allowMessageDerived || (smsBody == null && smsSender == null)

    // ---- owner controls ----

    /**
     * Turning sharing on starts from now: nothing older is published. Turning it off unqueues what the
     * account still has waiting (edits included); a new delay applies to what hasn't gone out yet, except
     * that what "ask me" held stays held: each of those waits for its own tap. With [narrowOnly] the change is
     * checked against what is stored, not a screen that may lag: it never turns an account on or makes it sooner.
     */
    suspend fun setShare(bankName: String, accountLast4: String, shared: Boolean, delay: HouseholdShareDelay, narrowOnly: Boolean = false) = sharingLock.withLock {
        val hh = dao.household() ?: return@withLock
        if (!isPaused(hh.id)) {
            db.withTransaction { updateShare(bankName, accountLast4, shared, delay, narrowOnly) }
        }
    }

    private suspend fun updateShare(bankName: String, accountLast4: String, shared: Boolean, delay: HouseholdShareDelay, narrowOnly: Boolean = false) {
        val old = dao.share(bankName, accountLast4)
        if (narrowOnly && shared && (old?.shared != true || delay.width > old.delay.width)) return
        val since = if (shared && old?.shared != true) System.currentTimeMillis() else old?.sharedSince
        dao.upsertShare(HouseholdAccountShareEntity(bankName, accountLast4, shared, delay, since))
        if (!shared) {
            dao.unqueueAccount(bankName, accountLast4)
        } else if (old?.delay != delay && old?.delay != HouseholdShareDelay.ASK) {
            dao.rescheduleAccount(bankName, accountLast4, delay.millis)
        }
    }

    /** The owner tapped to share an entry an "ask me" account held. */
    suspend fun release(entryUid: String) {
        val hh = dao.household() ?: return
        if (dao.release(hh.id, entryUid, System.currentTimeMillis()) > 0) work.syncNow()
        promptHeld(hh.id, 0)
    }

    /**
     * Mine or Ours for one of my transactions, over its account's setting. Ours goes now (a held one
     * included); Mine drops what never left and tombstones what did. Nothing older than the choice is recalled.
     */
    suspend fun setChoice(transactionId: Long, ours: Boolean) {
        sharingLock.withLock {
            val hh = dao.household() ?: return
            if (ours && isPaused(hh.id)) return
            db.withTransaction {
                dao.upsertChoice(HouseholdChoiceEntity(transactionId, hh.id, ours))
                if (ours) dao.releaseOrigin(transactionId, System.currentTimeMillis()) else dao.unqueueOrigin(transactionId)
            }
        }
        publishChanges()
    }

    /**
     * Takes one of my entries back ("Keep mine", "This is a duplicate"): one from a transaction is marked
     * Mine; a charge I added by hand is dropped if it never left, tombstoned if it did.
     */
    suspend fun withdraw(entryUid: String) {
        val hh = dao.household() ?: return
        val origin = dao.entry(entryUid)?.takeIf { !it.manual }?.originTransactionId
        if (origin != null) return setChoice(origin, false)
        lock.withLock {
            db.withTransaction {
                // Read under the lock: a sync that just published it must leave a tombstone, not a local delete.
                val entry = dao.entry(entryUid)?.takeIf { it.authorMemberUid == hh.myMemberUid && !it.tombstone } ?: return@withTransaction
                if (entry.publishedRecord() == null && !entry.possiblyReleased) {
                    dao.deleteOutbox(hh.id, HouseholdOutboxKind.ENTRY, entry.uid)
                    dao.deleteEntry(entry.uid)
                } else {
                    dao.upsertEntry(entry.copy(tombstone = true, signature = null))
                    queue(hh.id, HouseholdOutboxKind.ENTRY, entry.uid, System.currentTimeMillis())
                }
            }
        }
        work.syncNow()
        promptHeld(hh.id, 0)
    }

    /** "Add a missing charge": a household-only entry with no transaction behind it, sent now. */
    suspend fun addMissing(amount: BigDecimal, currency: String, merchant: String, categoryUid: String?) {
        val hh = dao.household() ?: return
        val wire = BigDecimal(HouseholdPublisher.wireAmount(amount))
        if (isPaused(hh.id) || !CURRENCY.matches(currency) || wire.signum() <= 0 || wire.precision() - wire.scale() > 18) return
        val now = System.currentTimeMillis()
        lock.withLock {
            db.withTransaction {
                val entry = HouseholdEntryEntity(
                    uid = UUID.randomUUID().toString(),
                    householdId = hh.id,
                    authorMemberUid = hh.myMemberUid,
                    revision = 0,
                    amount = wire,
                    currency = currency,
                    merchant = HouseholdPublisher.wireMerchant(merchant.trim()),
                    householdCategoryUid = categoryUid,
                    occurredAt = now,
                    splitRule = HouseholdSettle.ruleFor(hh.defaultSplit, hh.myMemberUid),
                    manual = true
                )
                dao.upsertEntry(entry)
                queue(hh.id, HouseholdOutboxKind.ENTRY, entry.uid, now)
            }
        }
        work.syncNow()
    }

    /**
     * Sets (or with a null [amount], removes) the month's limit for a household category in one
     * currency. Household-owned: either adult may, and the latest edit wins everywhere.
     */
    suspend fun setBudget(categoryUid: String, categoryName: String, currency: String, amount: BigDecimal?) {
        val hh = dao.household() ?: return
        if (!CURRENCY.matches(currency) || (amount != null && amount.signum() < 0)) return
        val now = System.currentTimeMillis()
        lock.withLock {
            db.withTransaction {
                ensureCategory(hh, categoryUid, categoryName)
                val uid = HouseholdCategories.budgetUid(categoryUid, currency)
                val old = dao.budget(uid)
                if (amount == null && (old == null || old.tombstone)) return@withTransaction
                dao.upsertBudget(
                    HouseholdBudgetEntity(
                        uid = uid,
                        householdId = hh.id,
                        categoryUid = categoryUid,
                        currency = currency,
                        amount = amount?.let { BigDecimal(HouseholdPublisher.wireAmount(it)) } ?: old!!.amount,
                        lamport = (dao.maxLamport(hh.id) ?: 0) + 1,
                        editedByMemberUid = hh.myMemberUid,
                        tombstone = amount == null
                    )
                )
                queue(hh.id, HouseholdOutboxKind.BUDGET, uid, now)
            }
        }
        work.syncNow()
    }

    /** Adds a shared bill. Household-owned: either adult may change, reassign or end it afterwards. */
    suspend fun addBill(name: String, amount: BigDecimal?, currency: String, firstDue: LocalDate, everyMonths: Int, assignee: String) {
        putBill { hh -> HouseholdBillEntity(UUID.randomUUID().toString(), hh.id, name, amount, currency, firstDue, everyMonths, assignee, 0, hh.myMemberUid) }
    }

    /**
     * Changes a live bill as stored now (edit, reassign or end). The latest edit wins everywhere, so a
     * reassign made offline settles to one assignee, and one reminder, once both phones synced.
     */
    suspend fun editBill(uid: String, change: (HouseholdBillEntity) -> HouseholdBillEntity) {
        putBill { dao.bill(uid)?.takeIf { !it.tombstone }?.let(change) }
    }

    private suspend fun putBill(build: suspend (HouseholdEntity) -> HouseholdBillEntity?) {
        val hh = dao.household() ?: return
        lock.withLock {
            db.withTransaction {
                val b = build(hh) ?: return@withTransaction
                if (b.name.isBlank() || !CURRENCY.matches(b.currency) || (b.amount?.signum() ?: 0) < 0 || b.everyMonths !in 1..12) return@withTransaction
                dao.upsertBill(
                    b.copy(
                        householdId = hh.id,
                        // Shared as typed, less any account or reference number.
                        name = HouseholdPublisher.wireMerchant(b.name.trim()).take(MAX_NAME),
                        amount = b.amount?.let { BigDecimal(HouseholdPublisher.wireAmount(it)) },
                        lamport = (dao.maxLamport(hh.id) ?: 0) + 1,
                        editedByMemberUid = hh.myMemberUid,
                        signature = null
                    )
                )
                queue(hh.id, HouseholdOutboxKind.BILL, b.uid, System.currentTimeMillis())
            }
        }
        work.syncNow()
        remindBills()
    }

    /**
     * Marks the occurrence of a bill due on [due] paid (with the bill's amount when it's fixed: an amount
     * only, never a transaction) or skipped. Sent now; if both phones mark it, the earlier mark stands on both.
     */
    suspend fun markBill(billUid: String, due: LocalDate, skipped: Boolean) {
        val sent = addEvent { hh, now ->
            val bill = dao.bill(billUid)?.takeIf { !it.tombstone && HouseholdBills.isOccurrence(it, due) } ?: return@addEvent null
            val amount = bill.amount.takeIf { !skipped }
            HouseholdEventEntity(HouseholdBills.occurrenceUid(bill.uid, due), hh.id, HouseholdEventKind.BILL_PAID, hh.myMemberUid, skipped, amount, amount?.let { bill.currency }, now)
        }
        if (sent) remindBills()
    }

    /** "Mark as settled": [from] paid [to] [amount] in the bank or as cash. Only recorded, never moved. */
    suspend fun settle(from: String, to: String, amount: BigDecimal, currency: String): Boolean {
        if (!CURRENCY.matches(currency) || !HouseholdSettle.payable(amount, currency)) return false
        return addEvent { hh, now ->
            val partner = dao.members(hh.id).firstOrNull { it.uid != hh.myMemberUid && it.leftAt == null } ?: return@addEvent null
            val entries = dao.entries(hh.id).mapNotNull { it.publishedEntry() }
            val balance = HouseholdSettle.of(entries, dao.events(hh.id), hh.myMemberUid, partner.uid).balances[currency]
            if (!HouseholdSettle.matchesDebt(balance, hh.myMemberUid, partner.uid, from, to, amount)) return@addEvent null
            HouseholdEventEntity(HouseholdSettle.settlementUid(from, to), hh.id, HouseholdEventKind.SETTLEMENT, hh.myMemberUid, amount = BigDecimal(HouseholdPublisher.wireAmount(amount)), currency = currency, at = now)
        }
    }

    /** Takes a settlement back; if both phones do, they converge on one reversal. */
    suspend fun undoSettlement(settlementUid: String) {
        addEvent { hh, now -> HouseholdEventEntity(HouseholdSettle.reversalUid(settlementUid), hh.id, HouseholdEventKind.REVERSAL, hh.myMemberUid, at = now) }
    }

    /**
     * Writes one of my events and sends it now, unless one is already stored for its occurrence. Not while
     * paused: like a missing charge, a payment would share something of mine. Returns whether it was written.
     */
    private suspend fun addEvent(build: suspend (HouseholdEntity, Long) -> HouseholdEventEntity?): Boolean {
        val written = lock.withLock {
            sharingLock.withLock {
                db.withTransaction {
                    val hh = dao.household()?.takeIf { it.syncStopped == null && it.epoch > 0 && !isPaused(it.id) } ?: return@withTransaction false
                    if (dao.members(hh.id).none { it.uid == hh.myMemberUid && it.leftAt == null }) return@withTransaction false
                    val now = System.currentTimeMillis()
                    // A clock that never set: the partner would ignore it.
                    if (now < HouseholdApply.MIN_AT) return@withTransaction false
                    val event = build(hh, now) ?: return@withTransaction false
                    if (dao.event(event.uid) != null) return@withTransaction false
                    dao.upsertEvent(event)
                    queue(hh.id, HouseholdOutboxKind.EVENT, event.uid, now)
                    true
                }
            }
        }
        if (written) work.syncNow()
        return written
    }

    /** Adds a shared goal. Household-owned: either adult may change or remove it afterwards. */
    suspend fun addGoal(name: String, target: BigDecimal, currency: String, deadline: LocalDate?) {
        putGoal { hh -> HouseholdGoalEntity(UUID.randomUUID().toString(), hh.id, name, target, currency, deadline, 0, hh.myMemberUid) }
    }

    /** Changes a live goal as stored now (edit or remove); the latest edit wins everywhere. */
    suspend fun editGoal(uid: String, change: (HouseholdGoalEntity) -> HouseholdGoalEntity) {
        putGoal { dao.goal(uid)?.takeIf { !it.tombstone }?.let(change) }
    }

    private suspend fun putGoal(build: suspend (HouseholdEntity) -> HouseholdGoalEntity?) {
        val hh = dao.household() ?: return
        lock.withLock {
            db.withTransaction {
                val g = build(hh) ?: return@withTransaction
                // A name I type to share, kept as typed ("Umrah 2027"); a target the partner's phone accepts too.
                val name = g.name.trim().take(MAX_NAME)
                val target = HouseholdApply.wire(g.target)
                if (name.isBlank() || !CURRENCY.matches(g.currency) || target == null) return@withTransaction
                val old = dao.goal(g.uid)
                // The currency stays; and saving an unchanged form writes nothing, so it can't undo a partner's edit or removal.
                if (old != null && old.currency != g.currency) return@withTransaction
                if (old != null && old.name == name && old.target.compareTo(target) == 0 && old.deadline == g.deadline && old.tombstone == g.tombstone) return@withTransaction
                dao.upsertGoal(
                    g.copy(
                        householdId = hh.id,
                        name = name,
                        target = target,
                        lamport = (dao.maxLamport(hh.id) ?: 0) + 1,
                        editedByMemberUid = hh.myMemberUid,
                        signature = null
                    )
                )
                queue(hh.id, HouseholdOutboxKind.GOAL, g.uid, System.currentTimeMillis())
            }
        }
        work.syncNow()
    }

    /**
     * Records that I put [amount] toward a goal, in its currency. One made in another currency passes what was
     * put in as [original]/[originalCurrency]; [amount] is then its conversion, frozen here so every phone shows
     * the same saved figure. Only recorded, never moved. Returns whether it was stored.
     */
    suspend fun contribute(goalUid: String, amount: BigDecimal, original: BigDecimal? = null, originalCurrency: String? = null): Boolean {
        if ((original == null) != (originalCurrency == null)) return false
        // Both as the partner's phone accepts them, or it would drop what this one counts.
        val value = HouseholdApply.wire(amount) ?: return false
        val from = original?.let { HouseholdApply.wire(it) ?: return false }
        return addEvent { hh, now ->
            val goal = dao.goal(goalUid)?.takeIf { !it.tombstone } ?: return@addEvent null
            if (!HouseholdSettle.payable(value, goal.currency) || originalCurrency == goal.currency || (originalCurrency != null && !CURRENCY.matches(originalCurrency))) {
                return@addEvent null
            }
            HouseholdEventEntity(
                HouseholdGoals.contributionUid(goal.uid), hh.id, HouseholdEventKind.CONTRIBUTION, hh.myMemberUid,
                amount = value, currency = goal.currency, at = now,
                originalAmount = from, originalCurrency = originalCurrency
            )
        }
    }

    /** Takes a contribution back; if both phones do, they converge on one reversal. */
    suspend fun undoContribution(contributionUid: String) {
        addEvent { hh, now ->
            val contribution = dao.event(contributionUid) ?: return@addEvent null
            if (contribution.householdId != hh.id || contribution.kind != HouseholdEventKind.CONTRIBUTION || contribution.authorMemberUid != hh.myMemberUid) {
                return@addEvent null
            }
            val uid = HouseholdGoals.reversalUid(contributionUid, hh.myMemberUid)
            HouseholdEventEntity(uid, hh.id, HouseholdEventKind.REVERSAL, hh.myMemberUid, at = now)
        }
    }

    /**
     * The split of one of my entries: [rule] is the payer's share in percent, [HouseholdSettle.JOINT], or null
     * for half each. Owner-only like the rest of the entry; one that already left goes again now, as it went.
     */
    suspend fun setSplit(entryUid: String, rule: String?) {
        val hh = dao.household() ?: return
        lock.withLock {
            db.withTransaction {
                val old = dao.entry(entryUid)?.takeIf { it.authorMemberUid == hh.myMemberUid && !it.tombstone } ?: return@withTransaction
                if (old.splitRule == rule) return@withTransaction
                // Still waiting (a delay, an "ask me" tap or an edit): it goes with that row.
                val queued = dao.outbox(hh.id).any { it.kind == HouseholdOutboxKind.ENTRY && it.recordUid == entryUid }
                // Signed only as the mailbox took it. Otherwise its account was turned off with an edit unsent: resending would share it.
                if (!queued && old.signature == null) return@withTransaction
                dao.upsertEntry(HouseholdSettle.edited(old, old.copy(splitRule = rule, signature = null), System.currentTimeMillis()))
                if (!queued) queue(hh.id, HouseholdOutboxKind.ENTRY, entryUid, System.currentTimeMillis())
            }
        }
        work.syncNow()
    }

    /**
     * How we split what either of us pays from now on: [myShare] percent mine. Household-owned with the name,
     * so either adult may change it and the latest change wins; entries already made keep their split.
     */
    suspend fun setDefaultSplit(myShare: Int) {
        if (myShare !in 0..100) return
        lock.withLock {
            db.withTransaction {
                val hh = dao.household() ?: return@withTransaction
                // A joiner before the inviter's name arrived: a record now would blank the name on both phones.
                if (hh.name.isEmpty()) return@withTransaction
                val split = HouseholdSettle.defaultSplit(hh.myMemberUid, myShare)
                if (split == hh.defaultSplit) return@withTransaction
                dao.updateHousehold(
                    hh.copy(defaultSplit = split, nameLamport = (dao.maxLamport(hh.id) ?: 0) + 1, nameEditedBy = hh.myMemberUid, nameSignature = null)
                )
                queue(hh.id, HouseholdOutboxKind.HOUSEHOLD, hh.id, System.currentTimeMillis())
            }
        }
        work.syncNow()
    }

    /** On unless I chose otherwise; off by default when I share everything as one pot. */
    fun isSettleUpOn(household: HouseholdEntity) = prefs.getBoolean(settleKey(household.id), household.sharingMode != HouseholdSharingMode.ONE_POT)

    fun setSettleUp(householdId: String, on: Boolean) {
        prefs.edit { putBoolean(settleKey(householdId), on) }
        localChanges.update { it + 1 }
    }

    /** Shared bill reminders follow the household's day and morning, including when this phone is offline. */
    suspend fun remindBills(): Unit = remindLock.withLock {
        // A run that read the old assignee cannot repost after a newer run cancelled.
        val hh = dao.household()?.takeIf { it.syncStopped == null && it.epoch != 0L }
        val members = hh?.let { dao.members(it.id) }.orEmpty()
        if (hh == null || members.count { it.leftAt == null } < 2 || members.none { it.uid == hh.myMemberUid && it.leftAt == null }) {
            prefs.edit { remove(REMINDED_KEY) }
            work.checkBillsAt(null)
            work.billsDue(0, false)
            return@withLock
        }

        val zone = runCatching { ZoneId.of(hh.timeZone) }.getOrDefault(ZoneId.systemDefault())
        val now = ZonedDateTime.now(zone)
        val day = now.toLocalDate().plusDays(1)
        val due = HouseholdBills.mineDueOn(dao.bills(hh.id), dao.events(hh.id).associateBy { it.uid }, hh.myMemberUid, day)
            .mapTo(HashSet()) { HouseholdBills.occurrenceUid(it.uid, day) }
        val reminder = HouseholdBills.reminder(due, prefs.getStringSet(REMINDED_KEY, null).orEmpty(), HouseholdBills.mayPostReminder(now))
        prefs.edit { putStringSet(REMINDED_KEY, reminder.reminded) }
        work.billsDue(reminder.count, reminder.post)
        work.checkBillsAt(HouseholdBills.nextReminderCheck(now).toInstant().toEpochMilli())
    }

    /** A household category picked before any entry or budget of mine named it; it goes out with the first that does. */
    suspend fun setCategoryIfMissing(uid: String, name: String) {
        val hh = dao.household() ?: return
        ensureCategory(hh, uid, name)
    }

    /** My [localCategory] feeds [householdCategoryUid] from now on (null: the one of its own name); my shared entries follow. */
    suspend fun mapCategory(localCategory: String, householdCategoryUid: String?) {
        if (householdCategoryUid == null || householdCategoryUid == HouseholdCategories.uidFor(localCategory)) {
            dao.deleteCategoryMap(localCategory)
        } else {
            dao.upsertCategoryMap(HouseholdCategoryMapEntity(localCategory, householdCategoryUid))
        }
        publishChanges()
    }

    /**
     * Leave, offline and alone: stop publishing at once, keep only the LEAVE to send
     * (built against the head when it goes), and cancel queued work; an upload in
     * flight is abandoned. The rows stay readable.
     */
    suspend fun leave() {
        val hh = dao.household() ?: return
        val now = System.currentTimeMillis()
        db.withTransaction {
            if (dao.members(hh.id).none { it.uid == hh.myMemberUid }) {
                // Joined but the log hasn't arrived: remember the leave; storeLog keeps left_at when it does.
                dao.upsertMember(HouseholdMemberEntity(hh.id, hh.myMemberUid, "", signingKey = keys.signingPublic, agreementKey = keys.agreementPublic, joinedAt = now, leftAt = now))
            }
            dao.markLeft(hh.id, hh.myMemberUid, now)
            dao.wipeOutbox()
        }
        work.restart()
        remindBills()
    }

    /**
     * Before a backup replaces personal rows in place: stop, wipe the outbox, drop every
     * link to a transaction id the restore will reuse. Only a re-pair resumes.
     */
    suspend fun stopForRestore(): Boolean {
        val stopped = sharingLock.withLock {
            db.withTransaction {
                val hh = dao.household() ?: return@withTransaction null
                dao.stopSync(hh.id, HouseholdSyncStop.RESTORE)
                dao.wipeOutbox()
                dao.clearOriginLinks()
                dao.clearChoices()
                hh.syncStopped == null
            }
        } ?: return false
        work.cancelAll()
        remindBills()
        return stopped
    }

    /**
     * Stores a household this phone just created or joined (pairing), with whatever log it already has.
     * It replaces an ended one (V1 keeps one household). Every account starts off: consent given to an
     * earlier household doesn't carry over. My [displayName] goes out in my first batch. A joiner passes the
     * hashes of the genesis entries it confirmed ([expectedGenesis]); a log that opens otherwise stops syncing.
     */
    internal suspend fun adopt(household: HouseholdEntity, token: String, log: List<SignedLogEntry>, displayName: String, expectedGenesis: List<ByteArray> = emptyList()) {
        // Written to disk before the household is: a joiner whose hashes were lost would skip the genesis check.
        if (expectedGenesis.isNotEmpty()) {
            val hashes = expectedGenesis.joinToString(" ") { it.toHex() }
            if (!prefs.edit().putString(genesisKey(household.id), hashes).commit()) {
                throw IOException("could not save household pairing confirmation")
            }
        }
        db.withTransaction {
            dao.deleteHouseholds()
            dao.clearShares()
            dao.insertHousehold(household.copy(mailboxToken = keys.sealSecret(token)))
            // Before the log, so storing it keeps the name; a joiner's row waits here for the inviter's log.
            dao.upsertMember(
                HouseholdMemberEntity(
                    household.id, household.myMemberUid, displayName.trim(),
                    signingKey = keys.signingPublic, agreementKey = keys.agreementPublic, joinedAt = household.createdAt
                )
            )
            if (log.isNotEmpty()) storeLog(household.id, log, log.fold(MembershipState(household.id)) { s, e -> s.apply(e) })
        }
        work.syncNow()
    }

    /** Pauses new publication while keeping already queued records and their approval times. */
    suspend fun pause() {
        sharingLock.withLock {
            val hh = dao.household() ?: return
            if (isPaused(hh.id)) return
            val list = JSONArray().apply {
                dao.shares().filter { it.shared }.forEach { put(JSONArray().put(it.bankName).put(it.accountLast4)) }
            }
            prefs.edit(commit = true) { putString(pauseKey(hh.id), list.toString()) }
            localChanges.update { it + 1 }
        }
        work.restart()
    }

    /** Sets a fresh sharing boundary so transactions added during the pause never enter the queue. */
    suspend fun resume() {
        sharingLock.withLock {
            val hh = dao.household() ?: return
            if (!isPaused(hh.id)) return
            val now = System.currentTimeMillis()
            db.withTransaction {
                for (account in pausedAccounts(hh.id)) {
                    val share = dao.share(account.bankName, account.accountLast4) ?: continue
                    // Older paused builds turned these accounts off. Resume restores those too.
                    dao.upsertShare(share.copy(shared = true, sharedSince = now))
                }
            }
            prefs.edit(commit = true) { remove(pauseKey(hh.id)) }
            localChanges.update { it + 1 }
        }
        work.syncNow()
    }

    /** The accounts [resume] turns back on. */
    fun pausedAccounts(householdId: String): List<HouseholdAccount> {
        val list = prefs.getString(pauseKey(householdId), null)?.let(::JSONArray) ?: return emptyList()
        return List(list.length()) { i -> list.getJSONArray(i).let { HouseholdAccount(it.getString(0), it.getString(1)) } }
    }

    fun isPaused(householdId: String) = prefs.contains(pauseKey(householdId))

    /** My own mode; never published. One pot turns every account on, each keeping its delay. */
    suspend fun setMode(mode: HouseholdSharingMode, accounts: List<HouseholdAccount>) = sharingLock.withLock {
        val hh = dao.household() ?: return@withLock
        if (isPaused(hh.id)) return@withLock
        db.withTransaction {
            dao.setSharingMode(hh.id, mode)
            if (mode == HouseholdSharingMode.ONE_POT) {
                val shares = dao.shares()
                accounts.forEach { a ->
                    val old = shares.find { it.bankName == a.bankName && it.accountLast4 == a.accountLast4 }
                    if (old?.shared != true) updateShare(a.bankName, a.accountLast4, true, old?.delay ?: HouseholdShareDelay.ASK)
                }
            }
        }
    }

    /**
     * Removes an ended or never-finished household from this phone, with what it showed. While the mailbox
     * still knows this device (I'm the last member, or the inviter never registered), it is told too.
     */
    suspend fun remove() {
        val hh = dao.household() ?: return
        work.cancelAll()
        if (hh.syncStopped != HouseholdSyncStop.IDENTITY) {
            val token = hh.mailboxToken?.let { runCatching { keys.openSecret(it) }.getOrNull() }
            if (token != null) runCatching { mailbox.leave(hh.id, token) }
        }
        db.withTransaction {
            dao.deleteHouseholds()
            dao.clearShares()
        }
        prefs.edit { remove(pauseKey(hh.id)).remove(genesisKey(hh.id)).remove(settleKey(hh.id)) }
        remindBills()
    }

    /** The latest of my spending that sharing [account] (null: every account) would send, as it would go out. */
    suspend fun preview(account: HouseholdAccount?): List<HouseholdPreviewRow> =
        dao.preview(account == null, account?.bankName.orEmpty(), account?.accountLast4.orEmpty(), allowMessageDerived)
            .map { it.copy(merchantName = HouseholdPublisher.wireMerchant(it.merchantName)) }

    private fun pauseKey(householdId: String) = "paused:$householdId"

    private fun genesisKey(householdId: String) = "genesis:$householdId"

    private fun settleKey(householdId: String) = "settle:$householdId"

    // ---- publishing ----

    private suspend fun publishChanges() {
        val held = lock.withLock { reconcile() }
        val hh = dao.household() ?: return
        promptHeld(hh.id, held)
        val due = dao.earliestNotBefore(hh.id) ?: return
        if (due <= System.currentTimeMillis()) work.syncNow() else work.syncAt(due)
    }

    /**
     * The "ask me" prompt: says only that something waits (never an amount or merchant). It alerts when
     * [newlyHeld] entries were just held; otherwise one already showing only follows the count, and goes once nothing waits.
     */
    private suspend fun promptHeld(householdId: String, newlyHeld: Int) {
        work.askToShare(dao.heldCount(householdId), alert = newlyHeld > 0)
    }

    /** The household category a local one feeds, created here (unpublished until an entry or budget needs it). */
    private suspend fun ensureCategory(hh: HouseholdEntity, uid: String, name: String) {
        if (dao.category(uid) == null) dao.upsertCategory(HouseholdCategoryEntity(uid, hh.id, name.trim(), 1, hh.myMemberUid))
    }

    /** (Re)queues one record: a fresh row (batch_id cleared), so a stale ack of an earlier batch can't delete it. */
    private suspend fun queue(householdId: String, kind: HouseholdOutboxKind, uid: String, notBefore: Long?, now: Long = System.currentTimeMillis()) {
        dao.deleteOutbox(householdId, kind, uid)
        dao.insertOutbox(HouseholdOutboxEntity(householdId = householdId, kind = kind, recordUid = uid, notBefore = notBefore, createdAt = now))
    }

    /**
     * Brings my entries in line with my shared transactions ([HouseholdPublisher]). Caller holds [lock].
     * Returns how many new ones "ask me" now holds.
     */
    private suspend fun reconcile(): Int = db.withTransaction {
        val hh = dao.household() ?: return@withTransaction 0
        if (hh.syncStopped != null || hh.epoch == 0L) return@withTransaction 0
        val members = dao.members(hh.id)
        val me = members.find { it.uid == hh.myMemberUid }
        if (members.none { it.uid != hh.myMemberUid && it.leftAt == null && it.profileRevision > 0 }) return@withTransaction 0
        if (me == null || me.leftAt != null) return@withTransaction 0
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val paused = isPaused(hh.id)
        val queued = dao.outbox(hh.id).associateBy { it.recordUid }
        val mine = dao.myLiveEntries(hh.id, hh.myMemberUid)
            .map { HouseholdPublisher.Mine(it.entry, HouseholdPublisher.originGone(it.originDeleted, it.originType, it.originChoice)) }
            .filter { !paused || it.originGone }
        val pendingOrigins = mine.filter { it.entry.uid in queued }.mapNotNullTo(HashSet()) { it.entry.originTransactionId }
        val earliest = if (paused) null else dao.shares().filter { it.shared }.mapNotNull { it.sharedSince }.minOrNull()?.coerceAtLeast(hh.createdAt)
        val candidates = if (earliest == null) emptyList() else dao.candidates(hh.id, localTime(earliest, zone), allowMessageDerived)
            .filter { c ->
                val since = localTime(maxOf(c.sharedSince, hh.createdAt), zone)
                // No backfill: created after sharing began in this household, and not a rescan of an old message.
                c.id in pendingOrigins || (!c.createdAt.isBefore(since) && !c.dateTime.isBefore(if (c.messageDerived) since else since.minusDays(1)))
            }
        // Marked Ours one by one: any age, any account, but nothing while paused.
        val chosen = if (paused) emptyList() else dao.chosenCandidates(hh.id, allowMessageDerived)
        val map = dao.categoryMap().associate { it.localCategory to it.householdCategoryUid }
        val wanted = (candidates.associateBy { it.id } + chosen.associateBy { it.id }).values
            .filter { CURRENCY.matches(it.currency) }
            .map { c ->
                val category = map[c.category] ?: HouseholdCategories.uidFor(c.category).also { ensureCategory(hh, it, c.category) }
                HouseholdPublisher.Candidate(
                    c.id, HouseholdPublisher.wireAmount(c.amount), c.currency, HouseholdPublisher.wireMerchant(c.merchantName),
                    c.dateTime.atZone(zone).toInstant().toEpochMilli(), c.delay, category
                )
            }
        val ops = HouseholdPublisher.plan(hh.id, hh.myMemberUid, wanted, mine, now, HouseholdSettle.ruleFor(hh.defaultSplit, hh.myMemberUid))
        val before = mine.associateBy { it.entry.uid }
        for (op in ops) {
            when (op) {
                is HouseholdPublisher.Op.Drop -> {
                    dao.deleteOutbox(hh.id, HouseholdOutboxKind.ENTRY, op.uid)
                    dao.deleteEntry(op.uid)
                }
                is HouseholdPublisher.Op.Withdraw -> dao.deleteOutbox(hh.id, HouseholdOutboxKind.ENTRY, op.uid)
                is HouseholdPublisher.Op.Queue -> {
                    // The old signature doesn't cover the new body; it gets one when the mailbox takes it.
                    dao.upsertEntry(HouseholdSettle.edited(before[op.entry.uid]?.entry, op.entry.copy(signature = null), now))
                    val old = queued[op.entry.uid]
                    val notBefore = if (op.keepQueuedTime && old != null) old.notBefore else op.notBefore
                    queue(hh.id, HouseholdOutboxKind.ENTRY, op.entry.uid, notBefore, now)
                }
            }
        }
        ops.count { it is HouseholdPublisher.Op.Queue && it.notBefore == null }
    }

    // ---- sync ----

    /** One full sync. Returns true when it should be retried later (network, rate limit, server trouble). */
    suspend fun sync(): Boolean = lock.withLock {
        val hh = dao.household() ?: return false
        if (hh.syncStopped != null) return false
        val token = hh.mailboxToken?.let { runCatching { keys.openSecret(it) }.getOrNull() }
        if (token == null) {
            // Copied to another phone, or the Keystore was wiped: this isn't the device that paired.
            dao.stopSync(hh.id, HouseholdSyncStop.IDENTITY)
            remindBills()
            return false
        }
        var state = loadState(hh.id)
        if (state.headSeq >= 0 && state.members[hh.myMemberUid]?.signingKey?.contentEquals(keys.signingPublic) != true) {
            dao.stopSync(hh.id, HouseholdSyncStop.IDENTITY)
            remindBills()
            return false
        }
        val leaving = dao.members(hh.id).find { it.uid == hh.myMemberUid }?.leftAt != null
        try {
            val requests = mutableListOf<Pair<String, String>>()
            state = fetch(hh.id, token, state, requests, leaving) ?: return false
            if (leaving) return finishLeave(hh.id, token, state)
            val next = afterLog(hh.id, token, state)
            // Apply membership changes before a partner's pay, skip or reassign refreshes reminders.
            remindBills()
            state = next ?: return false
            if (!state.canSeal(hh.myMemberUid)) return false
            publishSetup(hh.id, token, state)
            // After the fetch, so a delete or edit made while it ran is what goes up.
            promptHeld(hh.id, reconcile())
            sendCatchup(hh.id, token, state, requests)
            upload(hh.id, token, state)
            dao.earliestNotBefore(hh.id)?.let { if (it > System.currentTimeMillis()) work.syncAt(it) }
            false
        } catch (e: HouseholdForkException) {
            Log.w(TAG, "Household stopped: the mailbox showed a different log")
            dao.stopSync(hh.id, HouseholdSyncStop.FORK)
            remindBills()
            false
        } catch (e: HouseholdMailbox.MailboxException) {
            // A 401 before the log arrived is a partner who hasn't registered the household yet.
            if (e.status == 401 && state.headSeq >= 0) {
                if (leaving) completeLeave(hh.id) else dao.stopSync(hh.id, HouseholdSyncStop.ENDED)
                remindBills()
                false
            } else {
                e.retryable || (e.status == 401)
            }
        } catch (e: IOException) {
            true
        }
    }

    /** Fetches everything after the cursor into the inbox, then applies it in mailbox order. Null when syncing stopped. */
    private suspend fun fetch(
        householdId: String,
        token: String,
        start: MembershipState,
        requests: MutableList<Pair<String, String>>,
        leaving: Boolean
    ): MembershipState? {
        val hh = dao.household() ?: return null
        val now = System.currentTimeMillis()
        // Batches live 45 days: a phone that last fetched everything (or paired, if it never did) 44+ days ago may have missed some.
        if (!leaving && hh.catchupRequestId == null && now - (hh.lastReceivedAt ?: hh.createdAt) >= EXPIRY_MARGIN_MS) {
            dao.setCatchup(householdId, UUID.randomUUID().toString(), null)
        }
        var after = hh.mailboxCursor?.toLongOrNull() ?: 0L
        do {
            val page = mailbox.fetch(householdId, token, after)
            db.withTransaction {
                for (b in page.batches) {
                    val bytes = runCatching { MailboxFrame.unpad(unb64(b.data)) }.getOrNull()
                    val batchId = bytes?.let { runCatching { Envelope.decode(it).batchId }.getOrNull() }
                    if (bytes != null && batchId != null) dao.upsertInbox(HouseholdInboxEntity(batchId, householdId, b.seq, bytes, now))
                    after = maxOf(after, b.seq)
                }
                dao.setCursor(householdId, after.toString())
            }
        } while (page.more)
        val state = applyInbox(householdId, start, requests) ?: return null
        if (after > 0 && acked != "$householdId:$after") {
            mailbox.ack(householdId, token, after)
            acked = "$householdId:$after"
        }
        dao.setReceived(householdId, now)
        return state
    }

    private suspend fun applyInbox(householdId: String, start: MembershipState, requests: MutableList<Pair<String, String>>): MembershipState? {
        var state = start
        val me = dao.household()?.myMemberUid ?: return null
        var rows = dao.inbox(householdId)
        var i = 0
        while (i < rows.size) {
            val row = rows[i++]
            try {
                when (val r = receiveEnvelope(row.envelope, state) { epochKey(householdId, state, me, it) }) {
                    is Received.Log -> {
                        // A joiner's first log must open with the entries it confirmed in person.
                        val expected = prefs.getString(genesisKey(householdId), null)?.split(' ')
                        if (expected != null && r.entries.any { it.entry.seq < expected.size && it.hash.toHex() != expected[it.entry.seq.toInt()] }) {
                            throw HouseholdForkException()
                        }
                        val next = r.state
                        db.withTransaction {
                            storeLog(householdId, r.entries, next)
                            dao.deleteInbox(row.batchId)
                        }
                        state = next
                        // Envelopes waiting for this log may apply now.
                        rows = dao.inbox(householdId)
                        i = 0
                    }
                    is Received.Records -> db.withTransaction {
                        r.records.forEach { applyRecord(householdId, me, r.author, it, requests) }
                        dao.deleteInbox(row.batchId)
                    }
                }
            } catch (e: HouseholdWaitException) {
                // Kept until the log catches up.
            } catch (e: HouseholdRejectedException) {
                Log.w(TAG, "Rejected a household batch: ${e.message}")
                dao.deleteInbox(row.batchId)
            }
        }
        // The log was fetched to the end, so whatever still waits never will apply.
        dao.inbox(householdId).forEach { dao.deleteInbox(it.batchId) }
        return state
    }

    private suspend fun applyRecord(householdId: String, me: String, author: String, rec: BatchRecord, requests: MutableList<Pair<String, String>>) {
        when (rec) {
            is EntryRecord -> {
                // A relayed copy of my own record cannot replace a newer local draft.
                if (rec.author == me && dao.hasPendingEntry(householdId, rec.uid)) return
                val old = dao.entry(rec.uid)
                HouseholdApply.entry(old, rec, householdId)?.let { dao.upsertEntry(HouseholdSettle.edited(old, it, System.currentTimeMillis())) }
            }
            is CategoryRecord -> HouseholdApply.category(dao.category(rec.uid), rec, householdId)?.let { dao.upsertCategory(it) }
            is BudgetRecord -> HouseholdApply.budget(dao.budget(rec.uid), rec, householdId)?.let { dao.upsertBudget(it) }
            is BillRecord -> HouseholdApply.bill(dao.bill(rec.uid), rec, householdId)?.let { dao.upsertBill(it) }
            is EventRecord -> HouseholdApply.event(dao.event(rec.uid), rec, householdId)?.let { dao.upsertEvent(it) }
            is GoalRecord -> HouseholdApply.goal(dao.goal(rec.uid), rec, householdId)?.let { dao.upsertGoal(it) }
            is HouseholdNameRecord -> {
                val creator = dao.log(householdId).firstOrNull { it.seq == 0L }?.subjectMemberUid
                dao.household()?.let { HouseholdApply.household(it, rec, creator) }?.let { dao.updateHousehold(it) }
            }
            is ProfileRecord -> dao.members(householdId).find { it.uid == rec.memberUid }?.let { HouseholdApply.profile(it, rec) }?.let { dao.upsertMember(it) }
            is CatchupRequest -> requests += author to rec.requestId
            is SnapshotPart -> {
                // Only the answer to my open request; an unasked snapshot is ignored.
                val hh = dao.household() ?: return
                if (rec.forMember != me || hh.catchupRequestId != rec.requestId) return
                val (progress, done) = HouseholdSnapshot.advance(hh.catchupProgress, rec) ?: return
                rec.records.forEach { applyRecord(householdId, me, author, it, requests) }
                dao.setCatchup(householdId, if (done) null else hh.catchupRequestId, progress)
            }
        }
    }

    /**
     * What the log says to do next: stop when I was replaced or I'm the last one left,
     * and rotate the epoch after a leave when I'm the remaining member with the lowest uid.
     */
    private suspend fun afterLog(householdId: String, token: String, state: MembershipState): MembershipState? {
        val me = dao.household()?.myMemberUid ?: return null
        if (state.epoch == 0L) return state // joined, waiting for the inviter's log
        if (!state.isActive(me) || state.active.size < 2) {
            db.withTransaction {
                dao.stopSync(householdId, HouseholdSyncStop.ENDED)
                dao.wipeOutbox()
            }
            return null
        }
        if (!state.rotationDue || state.active.minOfWith(UidOrder) { it.uid } != me) return state
        val entry = state.nextEpoch(System.currentTimeMillis()).first
        return appendLog(householdId, token, state, SignedLogEntry.of(entry, entry.sign(me, 0, keys)))
    }

    private suspend fun finishLeave(householdId: String, token: String, state: MembershipState): Boolean {
        val me = dao.household()?.myMemberUid ?: return false
        // Registered but the inviter's log hasn't arrived: keep the token until a signed LEAVE can go up.
        if (state.headSeq < 0) return false
        if (state.isActive(me)) {
            // Dated when I left, so a retry after a lost response is the same entry (same hash), not a rival one.
            val leftAt = dao.members(householdId).find { it.uid == me }?.leftAt ?: return false
            val leave = state.next(HouseholdMembershipKind.LEAVE, me, leftAt)
            appendLog(householdId, token, state, SignedLogEntry.of(leave, leave.sign(me, 0, keys)))
        }
        try {
            mailbox.leave(householdId, token)
        } catch (e: HouseholdMailbox.MailboxException) {
            if (e.status != 401) throw e // 401: the token is already gone
        }
        completeLeave(householdId)
        return false
    }

    private suspend fun completeLeave(householdId: String) = db.withTransaction {
        dao.wipeOutbox()
        dao.clearToken(householdId)
        dao.stopSync(householdId, HouseholdSyncStop.ENDED)
    }

    /** Uploads one of my log entries, then stores it: the mailbox is the order every phone applies. */
    private suspend fun appendLog(householdId: String, token: String, state: MembershipState, signed: SignedLogEntry): MembershipState =
        sharingLock.withLock {
            val household = dao.household()?.takeIf { it.id == householdId } ?: return@withLock state
            if (household.syncStopped != null) throw IOException("household sync stopped")
            val me = household.myMemberUid
            val next = state.apply(signed)
            mailbox.put(householdId, token, state.epoch, Envelope.log(householdId, state.epoch, me, keys, listOf(signed)).encode())
            db.withTransaction { storeLog(householdId, listOf(signed), next) }
            next
        }

    /** My display name, and the household's name and time zone when I created it, go out once, in my first batch. */
    private suspend fun publishSetup(householdId: String, token: String, state: MembershipState) {
        val hh = dao.household() ?: return
        val me = dao.members(householdId).find { it.uid == hh.myMemberUid } ?: return
        val profile = if (me.profileRevision == 0L) ProfileRecord(me.uid, me.displayName, 1).signed(householdId, keys) else null
        // A joiner's name stays "" until the inviter's record arrives, so only the inviter sends one.
        val name = if (hh.nameEditedBy == null && hh.name.isNotEmpty()) HouseholdNameRecord(hh.name, hh.timeZone, 1, me.uid).signed(householdId, keys) else null
        val records = listOfNotNull(profile, name)
        if (records.isEmpty()) return
        seal(householdId, token, state, records)
        db.withTransaction {
            // Re-read: a leave while the upload ran must keep its left_at.
            profile?.let { p -> dao.members(householdId).find { it.uid == me.uid }?.let { dao.upsertMember(it.copy(profileRevision = 1, profileSignature = unb64(p.sig))) } }
            name?.let { r ->
                dao.household()?.let { HouseholdApply.household(it, r, me.uid) }?.let { dao.updateHousehold(it) }
            }
        }
    }

    private suspend fun sendCatchup(householdId: String, token: String, state: MembershipState, requests: List<Pair<String, String>>) {
        val hh = dao.household() ?: return
        val me = hh.myMemberUid
        hh.catchupRequestId?.let { seal(householdId, token, state, listOf(CatchupRequest(it))) }
        if (requests.isEmpty() || isPaused(householdId)) return
        val log = dao.log(householdId)
        val held = dao.outbox(householdId).mapTo(HashSet()) { it.recordUid }
        val members = dao.members(householdId)
        val entries = dao.entries(householdId)
        val categories = dao.categories(householdId)
        val budgets = dao.budgets(householdId)
        val bills = dao.bills(householdId)
        val events = dao.events(householdId)
        val goals = dao.goals(householdId)
        for ((requester, requestId) in requests.distinct()) {
            if (requester == me || !state.isActive(requester)) continue
            val records = HouseholdSnapshot.records(requester, HouseholdSnapshot.fullScope(log, requester), hh, members, entries, categories, held, budgets, bills, events, goals)
            HouseholdSnapshot.parts(requestId, requester, records).forEach { seal(householdId, token, state, listOf(it)) }
        }
    }

    /** Each dispatch has its own revision. Only an acknowledged PUT updates the released copy. */
    private suspend fun upload(householdId: String, token: String, state: MembershipState) {
        val now = System.currentTimeMillis()
        val me = dao.household()?.myMemberUid ?: return
        val paused = isPaused(householdId)
        val due = dao.outbox(householdId).filter { it.notBefore != null && it.notBefore <= now }
        val rowIds = due.associate { it.recordUid to it.id }
        val entries = due.filter { it.kind == HouseholdOutboxKind.ENTRY }.map { it.recordUid }
            .chunked(500).flatMap { dao.entries(it) }.filter { !paused || it.tombstone }.associateBy { it.uid }
        val spending = entries.values.map { stored ->
            val entry = if (stored.tombstone) stored.copy(
                amount = BigDecimal.ZERO, currency = "XXX", merchant = "", householdCategoryUid = null, occurredAt = 0,
                paidByMemberUid = null, splitRule = null, jointFingerprint = null
            ) else stored
            entry.toRecord().copy(revision = entry.revision + 1).signed(householdId, keys)
        }
        val budgetUids = due.filter { it.kind == HouseholdOutboxKind.BUDGET }.map { it.recordUid }
        val budgets = budgetUids.chunked(500).flatMap { dao.budgets(it) }.filter { it.editedByMemberUid == me }.map { it.toRecord().signed(householdId, keys) }
        (budgetUids - budgets.mapTo(HashSet()) { it.uid }).forEach { dao.deleteOutbox(householdId, HouseholdOutboxKind.BUDGET, it) }

        val billUids = due.filter { it.kind == HouseholdOutboxKind.BILL }.map { it.recordUid }
        val bills = billUids.chunked(500).flatMap { dao.bills(it) }.filter { it.editedByMemberUid == me }.map { it.toRecord().signed(householdId, keys) }
        (billUids - bills.mapTo(HashSet()) { it.uid }).forEach { dao.deleteOutbox(householdId, HouseholdOutboxKind.BILL, it) }
        val goalUids = due.filter { it.kind == HouseholdOutboxKind.GOAL }.map { it.recordUid }
        val goals = goalUids.chunked(500).flatMap { dao.goals(it) }.filter { it.editedByMemberUid == me }.map { it.toRecord().signed(householdId, keys) }
        (goalUids - goals.mapTo(HashSet()) { it.uid }).forEach { dao.deleteOutbox(householdId, HouseholdOutboxKind.GOAL, it) }
        // A payment is mine: held while paused, as entries are.
        val eventUids = if (paused) emptyList() else due.filter { it.kind == HouseholdOutboxKind.EVENT }.map { it.recordUid }
        val events = eventUids.chunked(500).flatMap { dao.events(it) }.filter { it.authorMemberUid == me }.map { it.toRecord().signed(householdId, keys) }
        (eventUids - events.mapTo(HashSet()) { it.uid }).forEach { dao.deleteOutbox(householdId, HouseholdOutboxKind.EVENT, it) }

        val household = if (due.none { it.kind == HouseholdOutboxKind.HOUSEHOLD }) {
            emptyList()
        } else {
            val edited = dao.household()?.takeIf { it.nameEditedBy == me && it.nameSignature == null }
            if (edited == null) dao.deleteOutbox(householdId, HouseholdOutboxKind.HOUSEHOLD, householdId)
            listOfNotNull(edited?.let { HouseholdNameRecord(it.name, it.timeZone, it.nameLamport, me, split = it.defaultSplit.orEmpty()).signed(householdId, keys) })
        }

        val batches = HouseholdSnapshot.chunks<HouseholdRecord>(spending + budgets + bills + goals + events + household).map { chunk ->
            val id = UUID.randomUUID().toString()
            dao.stampOutbox(chunk.map { rowIds.getValue(it.uidOf(householdId)) }, id)
            id to chunk
        }
        // First-use categories go before their expenses or budgets, and no category leaves for a batch now held back.
        val categories = (spending.map { it.category } + budgets.map { it.category }).filter { it.isNotEmpty() }.distinct()
            .mapNotNull { dao.category(it) }
            .filter { it.signature == null && it.editedByMemberUid == me }
            .map { CategoryRecord(it.uid, it.name, it.lamport, it.editedByMemberUid, it.tombstone).signed(householdId, keys) }
        for (chunk in HouseholdSnapshot.chunks(categories)) {
            seal(householdId, token, state, chunk, beforePut = {
                batches.forEach { (id, records) -> validateUpload(householdId, paused, id, records) }
            })
            db.withTransaction { chunk.forEach { dao.setCategorySignature(it.uid, it.lamport, unb64(it.sig)) } }
        }

        for ((id, records) in batches) {
            sharingLock.withLock {
                val envelope = prepareEnvelope(householdId, state, records, id)
                val sentEntries = records.filterIsInstance<EntryRecord>()
                db.withTransaction {
                    validateUpload(householdId, paused, id, records)
                    // A cancelled or failed HTTP request may still have reached the relay. Keep that possibility across retries.
                    sentEntries.forEach { record ->
                        dao.upsertEntry(entries.getValue(record.uid).copy(revision = record.revision, signature = null, possiblyReleased = true))
                    }
                }
                try {
                    mailbox.put(householdId, token, state.epoch, envelope)
                } catch (e: HouseholdMailbox.MailboxException) {
                    if (e.status in 400..499 && e.status != 408) {
                        db.withTransaction {
                            sentEntries.forEach { record ->
                                dao.setPublicationState(record.uid, record.revision, null, entries.getValue(record.uid).possiblyReleased)
                            }
                        }
                    }
                    throw e
                }
                db.withTransaction {
                    records.forEach {
                        when (it) {
                            is EntryRecord -> {
                                dao.setReleasedRecord(it.uid, RecordsJson.encode(listOf(it)).toString(Charsets.UTF_8))
                                dao.setPublicationState(it.uid, it.revision, unb64(it.sig), false)
                            }
                            is BudgetRecord -> dao.setBudgetSignature(it.uid, it.lamport, unb64(it.sig))
                            is BillRecord -> dao.setBillSignature(it.uid, it.lamport, unb64(it.sig))
                            is EventRecord -> dao.setEventSignature(it.uid, it.author, unb64(it.sig))
                            is GoalRecord -> dao.setGoalSignature(it.uid, it.lamport, unb64(it.sig))
                            is HouseholdNameRecord -> dao.setNameSignature(householdId, it.lamport, unb64(it.sig))
                            else -> Unit
                        }
                    }
                    dao.deleteSent(id)
                    dao.setSent(householdId, System.currentTimeMillis())
                }
            }
        }
    }

    private fun HouseholdRecord.uidOf(householdId: String): String = when (this) {
        is EntryRecord -> uid
        is BudgetRecord -> uid
        is BillRecord -> uid
        is EventRecord -> uid
        is GoalRecord -> uid
        is HouseholdNameRecord -> householdId
        else -> error("unexpected household outbox record")
    }

    private suspend fun validateUpload(householdId: String, paused: Boolean, batchId: String, records: List<HouseholdRecord>) {
        val now = System.currentTimeMillis()
        if (isPaused(householdId) != paused || dao.dueInBatch(batchId, now) != records.size ||
            dao.eligibleEntriesInBatch(batchId, now, allowMessageDerived) != records.count { it is EntryRecord }
        ) throw IOException("household queue changed")
    }

    private suspend fun seal(
        householdId: String,
        token: String,
        state: MembershipState,
        records: List<BatchRecord>,
        batchId: String = UUID.randomUUID().toString(),
        beforePut: suspend () -> Unit = {}
    ) = sharingLock.withLock {
        val envelope = prepareEnvelope(householdId, state, records, batchId)
        beforePut()
        mailbox.put(householdId, token, state.epoch, envelope)
    }

    private suspend fun prepareEnvelope(householdId: String, state: MembershipState, records: List<BatchRecord>, batchId: String): ByteArray {
        val hh = dao.household()?.takeIf { it.id == householdId } ?: throw IOException("household changed")
        val me = hh.myMemberUid
        if (hh.syncStopped != null || dao.members(householdId).find { it.uid == me }?.leftAt != null) throw IOException("household sync stopped")
        if (isPaused(householdId) && records.any { it is SnapshotPart }) throw IOException("household sharing paused")
        val key = epochKey(householdId, state, me, state.epoch) ?: throw IOException("waiting for the household epoch key")
        return Envelope.sealRecords(state, key, me, keys, records, batchId).encode()
    }

    // ---- log and keys ----

    private suspend fun loadState(householdId: String): MembershipState =
        dao.log(householdId).fold(MembershipState(householdId)) { s, row -> s.apply(SignedLogEntry.decode(row.body, row.signatures)) }

    private fun epochKey(householdId: String, state: MembershipState, me: String, epoch: Long): ByteArray? =
        epochKeys["$householdId/$epoch"] ?: state.epochKey(epoch, me, keys)?.also { epochKeys["$householdId/$epoch"] = it }

    /** Stores newly applied log entries and mirrors the members and epoch they produce. */
    private suspend fun storeLog(householdId: String, entries: List<SignedLogEntry>, state: MembershipState) {
        dao.insertLog(
            entries.map {
                HouseholdMembershipLogEntity(
                    hash = it.hash.toHex(),
                    householdId = householdId,
                    seq = it.entry.seq,
                    prevHash = it.entry.prevHash.takeIf { p -> p.isNotEmpty() }?.toHex(),
                    kind = it.entry.kind,
                    subjectMemberUid = it.entry.subject,
                    epoch = it.entry.epoch,
                    body = it.body,
                    signatures = it.encodedSignatures()
                )
            }
        )
        val now = System.currentTimeMillis()
        val stored = dao.members(householdId).associateBy { it.uid }
        for (m in state.members.values) {
            val old = stored[m.uid]
            dao.upsertMember(
                HouseholdMemberEntity(
                    householdId = householdId,
                    uid = m.uid,
                    displayName = old?.displayName.orEmpty(),
                    profileRevision = old?.profileRevision ?: 0,
                    profileSignature = old?.profileSignature,
                    signingKey = m.signingKey,
                    agreementKey = m.agreementKey,
                    joinedAt = old?.joinedAt ?: now,
                    leftAt = old?.leftAt ?: now.takeIf { m.retired }
                )
            )
        }
        dao.setEpoch(householdId, state.epoch)
    }

    private fun localTime(millis: Long, zone: ZoneId): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), zone)

    private companion object {
        const val TAG = "HouseholdSync"
        const val EXPIRY_MARGIN_MS = 44L * 24 * 60 * 60 * 1000
        val CURRENCY = Regex("[A-Z]{3}")
        const val MAX_NAME = 80

        /** As [com.pennywiseai.tracker.worker.BillReminderWorker]'s morning run: no new reminder before it. */
        const val REMINDED_KEY = "bills_reminded"
    }
}

/** How much sooner a delay sends: "ask me" least, "now" most. */
internal val HouseholdShareDelay.width get() = when (this) {
    HouseholdShareDelay.ASK -> 0
    HouseholdShareDelay.DELAY_15 -> 1
    HouseholdShareDelay.NOW -> 2
}
