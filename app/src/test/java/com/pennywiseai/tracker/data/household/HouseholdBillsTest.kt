package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Shared bills: one assignee and one reminder after a sync, one mark per occurrence (synthetic data). */
class HouseholdBillsTest {
    private val hh = "6a1c0f8e00004000800000000000000a"
    private val a = "00000000-0000-4000-8000-00000000000a"
    private val b = "00000000-0000-4000-8000-00000000000b"
    private val keysA = SoftwareKeys()
    private val keysB = SoftwareKeys()
    private val rent = "b0000000-0000-4000-8000-000000000001"

    private fun bill(assignee: String, lamport: Long, editor: String, keys: HouseholdDeviceKeys, firstDue: String = "2026-01-31") =
        BillRecord(rent, "Rent", "1200", "AED", firstDue, 1, assignee, lamport, editor).signed(hh, keys)

    private fun paid(due: String, author: String, at: Long, keys: HouseholdDeviceKeys, skipped: Boolean = false) =
        EventRecord("bill:$rent:$due", "BILL_PAID", author, skipped, if (skipped) "" else "1200", if (skipped) "" else "AED", HouseholdApply.MIN_AT + at).signed(hh, keys)

    /** What a phone stores after receiving [first] and then [second]. */
    private fun <R, E> merged(first: R, second: R, apply: (E?, R) -> E?): E? = apply(null, first).let { apply(it, second) ?: it }

    @Test
    fun `a reassign made offline on both phones ends with one assignee and one reminder`() {
        // Both phones were at lamport 2, and each, offline, hands the bill to the other.
        val fromA = bill(assignee = b, lamport = 3, editor = a, keys = keysA)
        val fromB = bill(assignee = a, lamport = 3, editor = b, keys = keysB)
        val onA = merged(fromA, fromB) { e: HouseholdBillEntity?, r -> HouseholdApply.bill(e, r, hh) }!!
        val onB = merged(fromB, fromA) { e: HouseholdBillEntity?, r -> HouseholdApply.bill(e, r, hh) }!!
        assertEquals(onA.assigneeMemberUid, onB.assigneeMemberUid)

        val due = LocalDate.parse("2026-03-31")
        val reminders = listOf(a to onA, b to onB).count { (me, bill) -> HouseholdBills.mineDueOn(listOf(bill), emptyMap(), me, due).isNotEmpty() }
        assertEquals(1, reminders)
    }

    @Test
    fun `a bill handed over after the morning run reminds the new assignee once, and only them`() {
        val occurrence = HouseholdBills.occurrenceUid(rent, LocalDate.parse("2026-03-31"))
        // The old assignee had posted it this morning; the hand-over takes it away.
        val old = HouseholdBills.reminder(emptySet(), setOf(occurrence), mayPost = true)
        assertEquals(0, old.count)
        assertTrue(old.reminded.isEmpty())
        // The new one posts it on the sync that brings the hand-over, though nothing was showing.
        val new = HouseholdBills.reminder(setOf(occurrence), emptySet(), mayPost = true)
        assertTrue(new.post)
        assertEquals(1, new.count)
        // Dismissed, it doesn't come back on the next sync or the next morning run.
        assertFalse(HouseholdBills.reminder(setOf(occurrence), new.reminded, mayPost = true).post)
        // Before the reminder hour a sync leaves it to the morning run.
        assertFalse(HouseholdBills.reminder(setOf(occurrence), emptySet(), mayPost = false).post)
    }

    @Test
    fun `the reminder waits for the household morning when the phone is ahead`() {
        val phone = ZonedDateTime.of(2026, 3, 30, 9, 0, 0, 0, ZoneId.of("Asia/Tokyo"))
        val household = phone.withZoneSameInstant(ZoneId.of("Asia/Amman"))
        val morning = household.withHour(9)

        assertFalse(HouseholdBills.mayPostReminder(household))
        assertEquals(morning, HouseholdBills.nextReminderCheck(household))
        assertTrue(HouseholdBills.mayPostReminder(morning))
        assertEquals(morning.plusDays(1), HouseholdBills.nextReminderCheck(morning))
    }

    @Test
    fun `one occurrence marked on both phones converges on the earlier mark, a payment over a skip`() {
        val byA = paid("2026-03-31", a, at = 2_000, keys = keysA)
        val byB = paid("2026-03-31", b, at = 1_000, keys = keysB)
        val onA = merged(byA, byB) { e: HouseholdEventEntity?, r -> HouseholdApply.event(e, r, hh) }!!
        val onB = merged(byB, byA) { e: HouseholdEventEntity?, r -> HouseholdApply.event(e, r, hh) }!!
        assertEquals(b, onA.authorMemberUid)
        assertEquals(onA.authorMemberUid, onB.authorMemberUid)
        // An earlier skip doesn't erase a payment.
        val skip = paid("2026-03-31", b, at = 500, keys = keysB, skipped = true)
        val paidOnA = merged(byA, skip) { e: HouseholdEventEntity?, r -> HouseholdApply.event(e, r, hh) }!!
        val paidOnB = merged(skip, byA) { e: HouseholdEventEntity?, r -> HouseholdApply.event(e, r, hh) }!!
        assertFalse(paidOnA.skipped)
        assertEquals(a, paidOnB.authorMemberUid)
        // A mark from a clock that never set doesn't win forever.
        assertNull(HouseholdApply.event(null, byA.copy(at = 0).signed(hh, keysA), hh))
        // A replay is a no-op; an unknown kind, a bad key or an amount without currency is ignored.
        assertNull(HouseholdApply.event(onA, byB, hh))
        assertNull(HouseholdApply.event(null, byA.copy(kind = "TIP").signed(hh, keysA), hh))
        assertNull(HouseholdApply.event(null, byA.copy(uid = "bill:$rent:2026-3-31").signed(hh, keysA), hh))
        assertNull(HouseholdApply.event(null, byA.copy(currency = "").signed(hh, keysA), hh))
    }

    @Test
    fun `paid on one phone shows the next due date on both, and travels signed`() {
        val r = bill(a, 1, a, keysA)
        val e = paid("2026-03-31", b, 1_000, keysB)
        val stored = HouseholdApply.bill(null, r, hh)!!
        val event = HouseholdApply.event(null, e, hh)!!
        val today = LocalDate.parse("2026-03-31")
        val before = HouseholdBills.status(stored, emptyMap(), today)
        assertEquals(LocalDate.parse("2026-03-31"), before.due)
        assertFalse(before.overdue)
        val after = HouseholdBills.status(stored, mapOf(event.uid to event), today)
        assertEquals(LocalDate.parse("2026-04-30"), after.due)
        assertEquals(b, after.last?.authorMemberUid)
        // Records round-trip through a batch and back from the stored rows.
        assertEquals(listOf(r, e), RecordsJson.decode(RecordsJson.encode(listOf(r, e))))
        assertEquals(r, stored.toRecord())
        assertEquals(e, event.toRecord())
    }

    @Test
    fun `due dates keep to the month end, and an unmarked month doesn't hold the next back`() {
        val stored = HouseholdApply.bill(null, bill(a, 1, a, keysA), hh)!!
        assertEquals(LocalDate.parse("2026-02-28"), HouseholdBills.dueDate(stored, 1))
        assertEquals(LocalDate.parse("2026-03-31"), HouseholdBills.dueDate(stored, 2))
        val overdue = HouseholdBills.status(stored, emptyMap(), LocalDate.parse("2026-03-05"))
        assertEquals(LocalDate.parse("2026-02-28"), overdue.due)
        assertTrue(overdue.overdue)
        // February was never marked: March still reminds.
        assertEquals(listOf(stored), HouseholdBills.mineDueOn(listOf(stored), emptyMap(), a, LocalDate.parse("2026-03-31")))
        val ended = stored.copy(tombstone = true)
        assertTrue(HouseholdBills.mineDueOn(listOf(ended), emptyMap(), a, LocalDate.parse("2026-03-31")).isEmpty())
        // A malformed bill is ignored.
        assertNull(HouseholdApply.bill(null, bill(a, 1, a, keysA, firstDue = "2026-02-30"), hh))
        assertNull(HouseholdApply.bill(null, bill(a, 1, a, keysA, firstDue = "+999999999-12-31"), hh))
    }
}
