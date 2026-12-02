package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

/** Shared goals: the same saved amount on both phones, whatever currency each partner gave in (synthetic data). */
class HouseholdGoalsTest {
    private val hh = "6a1c0f8e00004000800000000000000a"
    private val a = "00000000-0000-4000-8000-00000000000a"
    private val b = "00000000-0000-4000-8000-00000000000b"
    private val keysA = SoftwareKeys()
    private val keysB = SoftwareKeys()
    private val t0 = Instant.parse("2026-11-10T12:00:00Z").toEpochMilli()
    private val goalUid = "90000000-0000-4000-8000-000000000001"

    private fun goal(lamport: Long, editor: String, keys: HouseholdDeviceKeys, target: String = "5000", name: String = "Emergency fund") =
        GoalRecord(goalUid, name, target, "AED", "2027-06-30", lamport, editor).signed(hh, keys)

    private fun contribution(author: String, keys: HouseholdDeviceKeys, amount: String, at: Long, original: String = "", originalCurrency: String = "") =
        EventRecord(HouseholdGoals.contributionUid(goalUid), "CONTRIBUTION", author, amount = amount, currency = "AED", at = at, originalAmount = original, originalCurrency = originalCurrency)
            .signed(hh, keys)

    /** One phone's goal and event tables, filled through the same apply rules a sync uses. */
    private class Phone {
        val goals = HashMap<String, HouseholdGoalEntity>()
        val events = HashMap<String, HouseholdEventEntity>()

        // Over the wire, so a converted contribution's signature is checked as a receiver would.
        fun receive(vararg records: HouseholdRecord) = RecordsJson.decode(RecordsJson.encode(records.toList())).forEach { r ->
            when (r) {
                is GoalRecord -> HouseholdApply.goal(goals[r.uid], r, HH)?.let { goals[r.uid] = it }
                is EventRecord -> HouseholdApply.event(events[r.uid], r, HH)?.let { events[r.uid] = it }
                else -> error("unexpected $r")
            }
        }

        fun shared() = HouseholdGoals.of(goals.values.toList(), events.values.toList()).single()
    }

    @Test
    fun `both phones show the same saved amount after contributions from both partners in two currencies`() {
        val phoneA = Phone()
        val phoneB = Phone()
        val made = goal(1, a, keysA)
        // A gives AED 1,000; B gives USD 100, which B's phone converted to AED 367.25 and froze.
        val fromA = contribution(a, keysA, "1000", t0)
        val fromB = contribution(b, keysB, "367.25", t0 + 1_000, original = "100", originalCurrency = "USD")
        // A converted record travels under a type builds before goals skip, so its signature can't sink their batch.
        assertTrue(String(RecordsJson.encode(listOf(fromB))).contains("\"type\":\"event_fx\""))
        assertTrue(String(RecordsJson.encode(listOf(fromA))).contains("\"type\":\"event\""))
        val decoded = RecordsJson.decode(RecordsJson.encode(listOf(fromB))).single() as EventRecord
        assertTrue(HouseholdCrypto.verify(keysB.signingPublic, decoded.signedBytes(hh), unb64(decoded.sig)))

        phoneA.receive(made, fromA, fromB)
        // Another order on B's phone, the goal last.
        phoneB.receive(fromB, fromA, made)

        for (phone in listOf(phoneA, phoneB)) {
            val shared = phone.shared()
            assertEquals(BigDecimal("1367.25"), shared.saved)
            assertEquals(mapOf(a to BigDecimal("1000"), b to BigDecimal("367.25")), shared.byMember)
            val converted = shared.contributions.first()
            assertEquals(BigDecimal("100"), converted.originalAmount)
            assertEquals("USD", converted.originalCurrency)
        }

        // A partner's later edit of the target wins on both; what's saved stays.
        val raised = goal(2, b, keysB, target = "8000")
        phoneA.receive(raised)
        phoneB.receive(raised)
        assertEquals(BigDecimal("8000"), phoneA.shared().goal.target)
        assertEquals(phoneA.shared().saved, phoneB.shared().saved)

        // A second member's reversal can't hide the contribution or reserve the owner's key.
        val other = EventRecord(HouseholdGoals.reversalUid(fromB.uid, a), "REVERSAL", a, at = t0 + 2_000).signed(hh, keysA)
        val forgedOwnerSlot = other.copy(uid = HouseholdGoals.reversalUid(fromB.uid, b)).signed(hh, keysA)
        val legacy = other.copy(uid = "reversal:${fromB.uid}").signed(hh, keysA)
        phoneA.receive(other, forgedOwnerSlot, legacy)
        assertEquals(BigDecimal("1367.25"), phoneA.shared().saved)
        assertNull(phoneA.events[forgedOwnerSlot.uid])

        // The owner's reversal works even when it arrives before the contribution.
        val undo = EventRecord(HouseholdGoals.reversalUid(fromB.uid, b), "REVERSAL", b, at = t0 + 3_000).signed(hh, keysB)
        phoneA.receive(undo)
        val later = Phone()
        later.receive(undo, other, made, fromA, fromB, legacy)
        assertEquals(BigDecimal("1000"), phoneA.shared().saved)
        assertEquals(phoneA.shared().saved, later.shared().saved)
        assertEquals(phoneA.events.keys, later.events.keys)
    }

    @Test
    fun `a contribution never changes once stored, and one that doesn't fit is ignored`() {
        val phone = Phone()
        val fromA = contribution(a, keysA, "200", t0)
        phone.receive(goal(1, a, keysA), fromA)
        // A rewrite of its uid, earlier and larger, is ignored.
        phone.receive(fromA.copy(amount = "20000", at = t0 - 1_000).signed(hh, keysA))
        assertEquals(BigDecimal("200"), phone.shared().saved)

        fun applied(r: EventRecord) = HouseholdApply.event(null, r.signed(hh, keysA), hh)
        // An original amount needs its currency, another one than the goal's, and only a contribution carries one.
        assertNull(applied(fromA.copy(originalAmount = "100")))
        assertNull(applied(fromA.copy(originalAmount = "100", originalCurrency = "AED")))
        assertNull(applied(fromA.copy(originalAmount = "-100", originalCurrency = "USD")))
        assertNull(applied(EventRecord(HouseholdSettle.settlementUid(a, b), "SETTLEMENT", a, amount = "5", currency = "AED", at = t0, originalAmount = "1", originalCurrency = "USD")))
        // Nor a key that isn't a goal's, or a fraction of the minor unit.
        assertNull(applied(fromA.copy(uid = "goal:$goalUid")))
        assertNull(applied(fromA.copy(amount = "0.001")))

        // A contribution in another currency than the goal's (a malformed peer) is left out, never summed in.
        phone.receive(EventRecord(HouseholdGoals.contributionUid(goalUid), "CONTRIBUTION", b, amount = "50", currency = "USD", at = t0).signed(hh, keysB))
        assertEquals(BigDecimal("200"), phone.shared().saved)
    }

    @Test
    fun `a goal keeps its currency, and only amounts the partner accepts are recorded`() {
        val phone = Phone()
        phone.receive(goal(1, a, keysA), contribution(a, keysA, "200", t0))
        // A later edit that changes the currency is ignored, so what's saved keeps counting.
        phone.receive(GoalRecord(goalUid, "Emergency fund", "5000", "EUR", "2027-06-30", 2, b).signed(hh, keysB))
        assertEquals("AED", phone.shared().goal.currency)
        assertEquals(BigDecimal("200"), phone.shared().saved)

        // A target that rounds away, or a conversion past 18 whole digits, is refused before it's stored.
        assertNull(HouseholdApply.wire(BigDecimal("0.000000001")))
        assertNull(HouseholdApply.wire(BigDecimal("1234567890123456789")))
        assertEquals(BigDecimal("367.25"), HouseholdApply.wire(BigDecimal("367.250")))
    }

    private companion object {
        const val HH = "6a1c0f8e00004000800000000000000a"
    }
}
