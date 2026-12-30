package com.pennywiseai.tracker.ui.components.mascot

import com.pennywiseai.tracker.core.AppForegroundState
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.events.MascotMoment
import com.pennywiseai.tracker.data.events.TransactionEvent
import com.pennywiseai.tracker.data.events.TransactionEvents
import com.pennywiseai.tracker.data.events.TransactionOrigin
import com.pennywiseai.tracker.utils.Money
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

/** Driven on a test dispatcher's clock rather than runTest, like the ViewModel tests. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatTabReactionsTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher)
    private val reactions = ChatTabReactions(scope)
    private val shown get() = reactions.shown.value

    private fun save(type: TransactionType, money: Money? = null) {
        reactions.onSave(TransactionEvent(type, 1, TransactionOrigin.MANUAL, money))
    }

    private fun runCurrent() = dispatcher.scheduler.runCurrent()

    private fun advanceTimeBy(millis: Long) = dispatcher.scheduler.advanceTimeBy(millis)

    /** The tab on screen, following [scan] (like WorkManager's, it never completes). */
    private fun start(scan: Flow<SmsScanStatus> = MutableStateFlow(SmsScanStatus.Idle)) =
        scope.launch { reactions.watchScan(scan) }.also { runCurrent() }

    @Test
    fun `each type maps to its shape and mood`() {
        assertEquals(MascotReaction(MascotShape.Coin, MascotMood.Happy), reactionFor(TransactionType.INCOME))
        assertEquals(MascotReaction(MascotShape.Receipt, MascotMood.Calm), reactionFor(TransactionType.EXPENSE))
        assertEquals(MascotReaction(MascotShape.Receipt, MascotMood.Calm), reactionFor(TransactionType.CREDIT))
        assertEquals(MascotReaction(MascotShape.Wallet, MascotMood.Calm), reactionFor(TransactionType.TRANSFER))
        assertEquals(MascotReaction(MascotShape.Jar, MascotMood.Calm), reactionFor(TransactionType.INVESTMENT))
        // Every type reacts, and only income is happy.
        assertEquals(
            listOf(TransactionType.INCOME),
            TransactionType.entries.filter { reactionFor(it).mood == MascotMood.Happy },
        )
    }

    @Test
    fun `a save shows its shape for the hold, then the owl`() {
        val job = start()
        save(TransactionType.TRANSFER)
        runCurrent()
        assertEquals(reactionFor(TransactionType.TRANSFER), shown)
        advanceTimeBy(REACTION_HOLD_MS - 1)
        assertEquals(reactionFor(TransactionType.TRANSFER), shown)
        advanceTimeBy(2)
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `in a burst the latest save takes over, with a hold of its own, and nothing queues`() {
        val job = start()
        val seen = mutableListOf<MascotReaction?>()
        save(TransactionType.EXPENSE)
        runCurrent()
        seen += shown
        advanceTimeBy(1_000)
        save(TransactionType.INCOME)
        save(TransactionType.INVESTMENT)
        runCurrent()
        seen += shown
        // Its hold runs from when it took over: still up past where the first save's ends.
        advanceTimeBy(REACTION_HOLD_MS - 1)
        seen += shown
        advanceTimeBy(2)
        seen += shown
        // And nothing was queued behind it.
        advanceTimeBy(REACTION_HOLD_MS * 3)
        seen += shown
        assertEquals(
            listOf(
                reactionFor(TransactionType.EXPENSE),
                reactionFor(TransactionType.INVESTMENT),
                reactionFor(TransactionType.INVESTMENT),
                null,
                null,
            ),
            seen,
        )
        job.cancel()
    }

    @Test
    fun `a save's amount rides its reaction, and a save right after shows its own`() {
        val job = start()
        val spent = Money(BigDecimal("111"), "EUR")
        save(TransactionType.EXPENSE, spent)
        runCurrent()
        assertEquals(reactionFor(TransactionType.EXPENSE).copy(chip = ReactionAmount(spent, TransactionType.EXPENSE)), shown)

        advanceTimeBy(300)
        val earned = Money(BigDecimal.TEN, "EUR")
        save(TransactionType.INCOME, earned)
        runCurrent()
        val income = reactionFor(TransactionType.INCOME).copy(chip = ReactionAmount(earned, TransactionType.INCOME))
        assertEquals(income, shown)
        advanceTimeBy(REACTION_HOLD_MS - 1)
        assertEquals(income, shown)
        advanceTimeBy(2)
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a save with no amount, or a scan, shows no amount`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Idle)
        val job = start(scan)
        save(TransactionType.INCOME)
        runCurrent()
        assertNull(shown?.chip)
        advanceTimeBy(REACTION_HOLD_MS + 1)

        scan.value = SmsScanStatus.Running
        runCurrent()
        save(TransactionType.INCOME, Money(BigDecimal.TEN, "EUR"))
        runCurrent()
        assertEquals(SCANNING, shown)
        assertNull(shown?.chip)
        scan.value = SmsScanStatus.Finished(newRows = 1)
        runCurrent()
        assertEquals(SCANNED, shown)
        assertNull(shown?.chip)
        job.cancel()
    }

    @Test
    fun `stopping clears the reaction, and a save made in the background is not replayed`() {
        var foreground = true
        val events = TransactionEvents(AppForegroundState { foreground })
        scope.launch { events.saved.collect(reactions::onSave) }
        var job = start()
        events.onSaved(TransactionType.INCOME, TransactionOrigin.MANUAL)
        runCurrent()
        assertEquals(reactionFor(TransactionType.INCOME), shown)

        // Backgrounded: the screen stops, and the save made then is dropped.
        foreground = false
        job.cancel()
        runCurrent()
        assertNull(shown)
        events.onSaved(TransactionType.EXPENSE, TransactionOrigin.BANK_MESSAGE)
        runCurrent()

        foreground = true
        job = start()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a save made while a pushed screen covers the tabs shows when they come back`() {
        // The tab leaves composition when Add opens over it...
        start().cancel()
        runCurrent()
        save(TransactionType.EXPENSE)
        runCurrent()
        advanceTimeBy(500)
        // ...and comes back as Add closes, inside the save's hold.
        val job = start()
        assertEquals(reactionFor(TransactionType.EXPENSE), shown)
        advanceTimeBy(REACTION_HOLD_MS - 500 + 1)
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `the hold ends on time while no one watches`() {
        save(TransactionType.INCOME)
        advanceTimeBy(REACTION_HOLD_MS + 1)
        val job = start()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a scan shows the bubble, then one calm beat when it saved new rows`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Idle)
        val job = start(scan)
        scan.value = SmsScanStatus.Running
        runCurrent()
        assertEquals(SCANNING, shown)
        // A save during the scan doesn't interrupt it or wait behind it.
        save(TransactionType.INCOME)
        runCurrent()
        assertEquals(SCANNING, shown)

        scan.value = SmsScanStatus.Finished(newRows = 4)
        runCurrent()
        assertEquals(SCANNED, shown)
        advanceTimeBy(REACTION_HOLD_MS + 1)
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a scan with nothing new, or one that finished unseen, gets no beat`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Finished(newRows = 9))
        val job = start(scan)
        assertNull(shown)

        scan.value = SmsScanStatus.Running
        runCurrent()
        scan.value = SmsScanStatus.Finished(newRows = 0)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a bigger moment takes over from a save, and a smaller one folds into it`() {
        val job = start()
        save(TransactionType.EXPENSE)
        runCurrent()
        // Later than the save, so keeping the save's deadline would end it early.
        advanceTimeBy(REACTION_HOLD_MS / 2)
        reactions.onMoment(MascotMoment.GoalReached)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.GoalReached), shown)
        // Its own hold, from when it took over: still up past the save's deadline.
        advanceTimeBy(REACTION_HOLD_MS - 1)
        save(TransactionType.INCOME)
        reactions.onMoment(MascotMoment.MessageTaught)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.GoalReached), shown)
        advanceTimeBy(2)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a toggle answers at once over anything, for its own short hold, and the latest toggle wins`() {
        val job = start()
        reactions.onMoment(MascotMoment.DebtPaidOff)
        runCurrent()
        reactions.onMoment(MascotMoment.AmountsHidden)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsHidden), shown)
        advanceTimeBy(TOGGLE_HOLD_MS / 2)
        reactions.onMoment(MascotMoment.AmountsShown)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsShown), shown)
        // Its own hold restarts: still up past where the first toggle's would end.
        advanceTimeBy(TOGGLE_HOLD_MS - 1)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsShown), shown)
        advanceTimeBy(2)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `moments are calm unless they are milestones, and their chips never carry free text`() {
        val money = Money(BigDecimal("12.50"), "EUR")
        val all = listOf(
            MascotMoment.GoalContributed(money), MascotMoment.GoalReached, MascotMoment.DebtPaidOff,
            MascotMoment.MessageTaught, MascotMoment.RulesApplied(3), MascotMoment.AllSorted,
            MascotMoment.StatementImported(3), MascotMoment.BackupSaved, MascotMoment.BackupRestored, MascotMoment.BillTracked,
            MascotMoment.BillPaid(money), MascotMoment.AmountsHidden, MascotMoment.AmountsShown,
        )
        for (moment in all) {
            val reaction = reactionFor(moment)
            assertEquals("$moment", reaction.rank == RANK_MILESTONE, reaction.mood == MascotMood.Happy)
            when (val chip = reaction.chip) {
                null, is ReactionLabel -> Unit
                is ReactionCount -> assertEquals(3, chip.count)
                is ReactionAmount -> assertEquals(money, chip.money)
            }
        }
        // A bill paid is spent, so it signs like an expense; a goal saved into is only moved.
        assertEquals(TransactionType.EXPENSE, (reactionFor(MascotMoment.BillPaid(money)).chip as ReactionAmount).type)
        assertEquals(TransactionType.INVESTMENT, (reactionFor(MascotMoment.GoalContributed(money)).chip as ReactionAmount).type)
    }

    @Test
    fun `a scan swallows moments as it does saves`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Running)
        val job = start(scan)
        reactions.onMoment(MascotMoment.GoalReached)
        runCurrent()
        assertEquals(SCANNING, shown)
        // Dropped, not just hidden behind the bubble: nothing is left once the scan ends.
        scan.value = SmsScanStatus.Finished(newRows = 0)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a toggle answers over a running scan, then the bubble comes back`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Running)
        val job = start(scan)
        reactions.onMoment(MascotMoment.AmountsHidden)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsHidden), shown)
        advanceTimeBy(TOGGLE_HOLD_MS + 1)
        runCurrent()
        assertEquals(SCANNING, shown)
        job.cancel()
    }

    @Test
    fun `a toggle made just before a scan starts keeps its hold, then the bubble shows`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Idle)
        val job = start(scan)
        reactions.onMoment(MascotMoment.AmountsHidden)
        runCurrent()
        scan.value = SmsScanStatus.Running
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsHidden), shown)
        advanceTimeBy(TOGGLE_HOLD_MS + 1)
        runCurrent()
        assertEquals(SCANNING, shown)
        job.cancel()
    }

    @Test
    fun `a scan that starts takes over from a save`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Idle)
        val job = start(scan)
        save(TransactionType.EXPENSE)
        runCurrent()
        scan.value = SmsScanStatus.Running
        runCurrent()
        assertEquals(SCANNING, shown)
        // Cleared, not just hidden: nothing of the save is left once the scan ends.
        scan.value = SmsScanStatus.Finished(newRows = 0)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a scan's beat runs out on time while the bar is away`() {
        val scan = MutableStateFlow<SmsScanStatus>(SmsScanStatus.Running)
        val job = start(scan)
        reactions.onBarShown(false)
        scan.value = SmsScanStatus.Finished(newRows = 2)
        runCurrent()
        assertEquals(SCANNED, shown)
        advanceTimeBy(REACTION_HOLD_MS + 1)
        runCurrent()
        assertNull(shown)
        // Coming back a minute later doesn't replay it.
        reactions.onBarShown(true)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a moment made while the bar is away waits for it, then holds in full`() {
        val job = start()
        reactions.onBarShown(false)
        reactions.onMoment(MascotMoment.BackupSaved)
        runCurrent()
        advanceTimeBy(REACTION_HOLD_MS * 5)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.BackupSaved), shown)
        reactions.onBarShown(true)
        advanceTimeBy(REACTION_HOLD_MS - 1)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.BackupSaved), shown)
        // Hiding the bar again doesn't stop a hold that started.
        reactions.onBarShown(false)
        advanceTimeBy(2)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a reaction waits for the bar only so long`() {
        val job = start()
        reactions.onBarShown(false)
        reactions.onMoment(MascotMoment.GoalReached)
        advanceTimeBy(REACTION_WAIT_MS + 1)
        runCurrent()
        assertNull(shown)
        reactions.onBarShown(true)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a waiting reaction's hold starts when the bar settles, and only once`() {
        val job = start()
        reactions.onBarShown(false)
        reactions.onMoment(MascotMoment.GoalReached)
        runCurrent()
        // The bar reports itself settled once its entrance beat is over: the whole hold is left.
        reactions.onBarShown(true)
        // Hearing it again mid-hold doesn't start it over.
        advanceTimeBy(REACTION_HOLD_MS / 2)
        reactions.onBarShown(true)
        advanceTimeBy(REACTION_HOLD_MS / 2 - 1)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.GoalReached), shown)
        advanceTimeBy(2)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a toggle made while the bar is away goes unanswered and leaves a waiting reaction alone`() {
        val job = start()
        reactions.onBarShown(false)
        reactions.onMoment(MascotMoment.AmountsHidden)
        runCurrent()
        assertNull(shown)
        reactions.onMoment(MascotMoment.DebtPaidOff)
        reactions.onMoment(MascotMoment.AmountsShown)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.DebtPaidOff), shown)
        reactions.onBarShown(true)
        advanceTimeBy(REACTION_HOLD_MS - 1)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.DebtPaidOff), shown)
        job.cancel()
    }

    @Test
    fun `a toggle made in the bar's entrance beat answers once the beat settles`() {
        val job = start()
        reactions.onBarShown(false)
        // Back from a pushed screen: the bar is on screen, its beat not yet over.
        reactions.onBarShown(false, arriving = true)
        reactions.onMoment(MascotMoment.AmountsHidden)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsHidden), shown)
        // The beat (350ms) settles: the toggle's whole hold is left.
        advanceTimeBy(350)
        reactions.onBarShown(true)
        advanceTimeBy(TOGGLE_HOLD_MS - 1)
        runCurrent()
        assertEquals(reactionFor(MascotMoment.AmountsHidden), shown)
        advanceTimeBy(2)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }

    @Test
    fun `a toggle made in the beat of a bar that leaves again doesn't wait for its return`() {
        val job = start()
        reactions.onBarShown(false, arriving = true)
        reactions.onMoment(MascotMoment.AmountsHidden)
        reactions.onBarShown(false)
        advanceTimeBy(TOGGLE_HOLD_MS + 1)
        runCurrent()
        assertNull(shown)
        reactions.onBarShown(true)
        runCurrent()
        assertNull(shown)
        job.cancel()
    }
}
