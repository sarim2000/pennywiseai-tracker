package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.utils.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

/** Settle-up: per-currency balances from entries and settlements, the same on both phones (synthetic data). */
class HouseholdSettleTest {
    private val hh = "6a1c0f8e00004000800000000000000a"
    private val a = "00000000-0000-4000-8000-00000000000a"
    private val b = "00000000-0000-4000-8000-00000000000b"
    private val keysA = SoftwareKeys()
    private val keysB = SoftwareKeys()
    private val t0 = Instant.parse("2026-11-10T12:00:00Z").toEpochMilli()

    private fun expense(uid: String, author: String, keys: HouseholdDeviceKeys, amount: String, currency: String, split: String = "", revision: Long = 1) =
        EntryRecord(uid, author, revision, amount = amount, currency = currency, merchant = "Corner Market", occurredAt = t0, splitRule = split).signed(hh, keys)

    private fun event(uid: String, kind: String, author: String, keys: HouseholdDeviceKeys, amount: String = "", currency: String = "", at: Long) =
        EventRecord(uid, kind, author, amount = amount, currency = currency, at = at).signed(hh, keys)

    /** One phone's household tables, filled through the same apply rules a sync uses. */
    private class Phone(val me: String) {
        val entries = HashMap<String, HouseholdEntryEntity>()
        val events = HashMap<String, HouseholdEventEntity>()
        var clock = 0L

        fun receive(vararg records: HouseholdRecord) = records.forEach { r ->
            when (r) {
                is EntryRecord -> entries[r.uid].let { old ->
                    HouseholdApply.entry(old, r, HH)?.let { entries[r.uid] = HouseholdSettle.edited(old, it, clock) }
                }
                is EventRecord -> HouseholdApply.event(events[r.uid], r, HH)?.let { events[r.uid] = it }
                else -> error("unexpected $r")
            }
        }

        fun settleUp(partner: String) = HouseholdSettle.of(entries.values.toList(), events.values.toList(), me, partner)
    }

    @Test
    fun `three expenses, two payers, two currencies, a partial settlement and a later edit`() {
        val phoneA = Phone(a)
        val phoneB = Phone(b)
        val both = listOf(phoneA, phoneB)

        // A pays AED 300.01, half each: B owes 150.00 and A keeps the odd fil.
        val groceries = expense("e0000000-0000-4000-8000-000000000001", a, keysA, "300.01", "AED")
        // B pays AED 100 bearing 60%: A owes 40.
        val dinner = expense("e0000000-0000-4000-8000-000000000002", b, keysB, "100", "AED", split = "60")
        // B pays INR 999, half each: A owes 499.50.
        val power = expense("e0000000-0000-4000-8000-000000000003", b, keysB, "999", "INR")
        both.forEach { it.receive(groceries, dinner, power) }
        assertEquals(balances("AED" to "110.00", "INR" to "-499.50"), phoneA.settleUp(b).balances)

        // B pays A AED 60 of it, as cash; A records it.
        val settledAt = t0 + 86_400_000
        val cash = event(HouseholdSettle.settlementUid(b, a), "SETTLEMENT", a, keysA, "60", "AED", settledAt)
        both.forEach { it.clock = settledAt + 1; it.receive(cash) }
        assertEquals(balances("AED" to "50.00", "INR" to "-499.50"), phoneA.settleUp(b).balances)

        // Then A corrects the groceries to AED 400: B now owes 200 for it.
        both.forEach { it.clock = settledAt + 3_600_000; it.receive(groceries.copy(revision = 2, amount = "400").signed(hh, keysA)) }

        val onA = phoneA.settleUp(b)
        val onB = phoneB.settleUp(a)
        assertEquals(balances("AED" to "100.00", "INR" to "-499.50"), onA.balances)
        // B's phone shows the same debts from the other side.
        assertEquals(onA.balances.mapValues { (_, m) -> Money(m.amount.negate(), m.currency) }, onB.balances)
        for (side in listOf(onA, onB)) {
            assertEquals(listOf(groceries.uid), side.changedAfterSettling.map { it.uid })
            assertEquals(listOf(cash.uid), side.settlements.map { it.uid })
        }

        // What was spent is untouched by who owes whom: the full amounts, and no settlement counted as spending.
        val month = HouseholdOverview.month(phoneA.entries.values.toList(), emptyList(), ZoneOffset.UTC, settledAt + 7_200_000)
        assertEquals(balances("AED" to "500", "INR" to "999"), month.spent)
    }

    @Test
    fun `a queued settlement must still fit the current debt`() {
        val phone = Phone(a)
        val charge = expense("e0000000-0000-4000-8000-000000000005", a, keysA, "100", "AED")
        val amount = BigDecimal("40")
        phone.receive(charge)
        fun fits() = HouseholdSettle.matchesDebt(phone.settleUp(b).balances["AED"], a, b, b, a, amount)
        assertTrue(fits())

        phone.receive(charge.copy(revision = 2, amount = "60").signed(hh, keysA))
        assertFalse(fits())

        phone.receive(expense("e0000000-0000-4000-8000-000000000006", b, keysB, "200", "AED"))
        assertFalse(fits())
    }

    @Test
    fun `joint money owes nothing, and a settlement undone on both phones stops counting once`() {
        val phone = Phone(a)
        val rent = expense("e0000000-0000-4000-8000-000000000004", b, keysB, "2000", "AED", split = HouseholdSettle.JOINT)
        val coffee = expense("e0000000-0000-4000-8000-000000000005", a, keysA, "30", "AED")
        val settlement = HouseholdSettle.settlementUid(b, a)
        phone.receive(rent, coffee, event(settlement, "SETTLEMENT", b, keysB, "15", "AED", t0))
        assertTrue(phone.settleUp(b).balances.isEmpty())
        // A settlement never changes once stored: a record for its uid with an earlier time and another amount is ignored.
        phone.receive(event(settlement, "SETTLEMENT", a, keysA, "1500", "AED", t0 - 1_000))
        assertTrue(phone.settleUp(b).balances.isEmpty())

        val undoA = event(HouseholdSettle.reversalUid(settlement), "REVERSAL", a, keysA, at = t0 + 2_000)
        val undoB = event(HouseholdSettle.reversalUid(settlement), "REVERSAL", b, keysB, at = t0 + 1_000)
        phone.receive(undoA, undoB)
        assertEquals(1, phone.events.count { it.key.startsWith("reversal:") })
        assertEquals(balances("AED" to "15.00"), phone.settleUp(b).balances)
        assertTrue(phone.settleUp(b).settlements.isEmpty())

        // Settlements that don't fit their kind are ignored.
        assertNull(HouseholdApply.event(null, event(HouseholdSettle.settlementUid(a, a), "SETTLEMENT", a, keysA, "5", "AED", t0), hh))
        assertNull(HouseholdApply.event(null, event(HouseholdSettle.settlementUid(a, b), "SETTLEMENT", a, keysA, "0", "AED", t0), hh))
        assertNull(HouseholdApply.event(null, event("settle:$a:$b", "SETTLEMENT", a, keysA, "5", "AED", t0), hh))
        assertNull(HouseholdApply.event(null, event(HouseholdSettle.reversalUid(settlement), "REVERSAL", a, keysA, "5", "AED", t0), hh))
        // Nor is a fraction of the currency's minor unit, which the recording phone wouldn't keep as is.
        assertNull(HouseholdApply.event(null, event(HouseholdSettle.settlementUid(a, b), "SETTLEMENT", a, keysA, "0.001", "AED", t0), hh))
    }

    @Test
    fun `the household default is the payer's share on each new entry, and travels signed with the name`() {
        // A bears 60% of what either pays.
        val split = HouseholdSettle.defaultSplit(a, 60)!!
        assertEquals("60", HouseholdSettle.ruleFor(split, a))
        assertEquals("40", HouseholdSettle.ruleFor(split, b))
        assertNull(HouseholdSettle.ruleFor(HouseholdSettle.defaultSplit(b, 50), a))

        val record = HouseholdNameRecord("Home", "Asia/Dubai", 2, b, split = split).signed(hh, keysB)
        val waiting = HouseholdEntity(hh, "Home", myMemberUid = a, epoch = 1, timeZone = "Asia/Dubai", createdAt = t0)
        val first = HouseholdNameRecord("Home", "Asia/Dubai", 1, a).signed(hh, keysA)
        val stored = HouseholdApply.household(waiting, first, a)!!
        val applied = HouseholdApply.household(stored, record, a)!!
        assertEquals(40, HouseholdSettle.shareOf(applied.defaultSplit, b))
        assertEquals(listOf(record), RecordsJson.decode(RecordsJson.encode(listOf(record))))
        // Under a type builds from before the split skip, so its signature can't sink the rest of their batch.
        assertTrue(String(RecordsJson.encode(listOf(record))).contains("\"type\":\"household_split\""))
        assertTrue(String(RecordsJson.encode(listOf(record.copy(split = "")))).contains("\"type\":\"household\""))
        assertNull(HouseholdApply.household(stored, record.copy(split = "$a:160").signed(hh, keysB), a))

        // A name signed before the split existed still verifies, so catch-up can carry it.
        val legacy = keysB.sign(canonical { tag("household").str(hh).str("Home").str("Asia/Dubai").u64(2).str(b) })
        assertTrue(HouseholdCrypto.verify(keysB.signingPublic, HouseholdNameRecord("Home", "Asia/Dubai", 2, b).signedBytes(hh), legacy))
    }

    private fun balances(vararg pairs: Pair<String, String>) = pairs.associate { (c, v) -> c to Money(BigDecimal(v), c) }

    private companion object {
        const val HH = "6a1c0f8e00004000800000000000000a"
    }
}
