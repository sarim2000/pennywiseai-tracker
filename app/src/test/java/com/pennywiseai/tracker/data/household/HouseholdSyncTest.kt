package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.LEAVE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The M1 exit test: two members through publish, edit, delete, duplicate and
 * out-of-order delivery, a forged author and a stale epoch end with identical
 * state (docs/household-protocol.md). All ids and amounts are synthetic.
 */
class HouseholdSyncTest {
    private val hh = "6a1c0f8e-0000-4000-8000-000000000001"
    private val t = 1_780_000_000_000
    private val a = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000a")
    private val b = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000b")
    private val mailbox = mutableListOf<ByteArray>()

    private fun send(envelope: ByteArray) {
        mailbox += envelope
        a.receive(envelope)
        b.receive(envelope)
    }

    @Test
    fun `two members converge on identical state`() {
        send(SimulatedPhone.genesis(a, b, t))
        assertEquals(1L, b.state.epoch)
        assertEquals(a.epochKey(1)!!.toHex(), b.epochKey(1)!!.toHex())

        // Publish, edit, delete.
        val groceries = "e0000000-0000-4000-8000-000000000001"
        val fuel = "e0000000-0000-4000-8000-000000000002"
        val publishGroceries = a.publish(a.entry(groceries, 1, "42.50", "USD", "Corner Market"))
        send(publishGroceries)
        send(b.publish(b.entry(fuel, 1, "30.00", "AED", "Fuel Stop")))
        val editGroceries = a.publish(a.entry(groceries, 2, "45.00", "USD", "Corner Market"))
        send(editGroceries)
        send(b.publish(b.entry(fuel, 2, "30.00", "AED", "Fuel Stop", tombstone = true)))

        // Both edit one household category offline at the same lamport: the higher uid wins on both.
        val cat = "c0000000-0000-4000-8000-000000000001"
        send(a.publish(CategoryRecord(cat, "Groceries", 1, a.uid).signed(hh, a.keys)))
        send(b.publish(CategoryRecord(cat, "Food", 1, b.uid).signed(hh, b.keys)))

        // Duplicate and replayed delivery change nothing.
        a.receive(editGroceries, publishGroceries)
        b.receive(editGroceries, editGroceries, publishGroceries)

        val honest = mailbox.toList()

        // Forged author: B signs an envelope that claims to be from A.
        val real = Envelope.decode(b.publish(b.entry("e0000000-0000-4000-8000-000000000003", 1, "1.00", "USD", "Forged")))
        val forged = Envelope(real.kind, hh, real.epoch, a.uid, real.batchId, real.nonce, real.payload, real.signature).encode()
        // B writes A's entry under its own envelope, and takes over A's uid with a record of its own.
        val bWritesA = b.publish(EntryRecord(groceries, a.uid, 9, false, "0.01", "USD", "Hijack", occurredAt = t).signed(hh, b.keys))
        val bTakesUid = b.publish(EntryRecord(groceries, b.uid, 9, false, "0.01", "USD", "Hijack", occurredAt = t).signed(hh, b.keys))
        listOf(forged, bWritesA, bTakesUid).forEach(::send)
        assertEquals(2, a.rejected.size)
        assertEquals("45.00", a.entries.getValue(groceries).amount.toPlainString())

        // C joins, publishes, leaves; the epoch rotates; C's later batch under the old epoch is refused because C left
        // (an active member's batch under a past epoch is the mailbox's to refuse: it was uploaded after the rotation).
        val c = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000c")
        c.receive(*mailbox.toTypedArray())
        val add = a.state.next(ADD, c.uid, t, c.keys.signingPublic, c.keys.agreementPublic)
        val addC = SignedLogEntry.of(add, add.sign(a.uid, 0, a.keys), add.sign(c.uid, 1, c.keys))
        val epoch2 = a.state.apply(addC).nextEpoch(t).first
        send(a.publishLog(addC, SignedLogEntry.of(epoch2, epoch2.sign(a.uid, 0, a.keys))).also { c.receive(it) })
        val tea = "e0000000-0000-4000-8000-000000000004"
        send(c.publish(c.entry(tea, 1, "3.00", "GBP", "Tea Room")).also { c.receive(it) })
        val leave = c.state.next(LEAVE, c.uid, t)
        send(c.publishLog(SignedLogEntry.of(leave, leave.sign(c.uid, 0, c.keys))).also { c.receive(it) })
        val epoch3 = a.state.nextEpoch(t).first // A has the lowest uid, so A rotates
        send(a.publishLog(SignedLogEntry.of(epoch3, epoch3.sign(a.uid, 0, a.keys))))
        assertEquals(3L, b.state.epoch)
        send(c.publish(c.entry(tea, 2, "300.00", "GBP", "Tea Room"), epoch = 2))
        assertEquals("author has left", b.rejected.last())
        // An envelope whose epoch was rewritten fails its signature; one from a future epoch waits.
        val good = Envelope.decode(a.publish(a.entry("e0000000-0000-4000-8000-000000000005", 1, "5.00", "USD", "Bakery")))
        send(Envelope(good.kind, hh, 2, good.author, good.batchId, good.nonce, good.payload, good.signature).encode())
        assertEquals("bad envelope signature", b.rejected.last())
        send(good.encode())
        send(a.publishFuture(epoch = 9))
        assertEquals(1, b.inbox.size)

        // Out of order: a copy of B gets the honest two-member part backwards (deletes before creates,
        // edits before originals, records before the log), then all of it again in mailbox order.
        val late = SimulatedPhone(hh, b.uid, b.keys)
        late.receive(*honest.reversed().toTypedArray())
        late.receive(*mailbox.toTypedArray())

        assertEquals(a.view(), b.view())
        assertEquals(a.view(), late.view())
        assertEquals("Food", a.categories.getValue(cat).name)
        assertTrue(a.entries.getValue(fuel).tombstone)
        assertEquals(1L, a.entries.getValue(tea).revision)
        assertEquals(4, a.entries.size)
    }

    private fun SimulatedPhone.publishFuture(epoch: Long) =
        Envelope.sealRecords(hh, epoch, ByteArray(32), uid, keys, listOf(entry("e0000000-0000-4000-8000-000000000006", 1, "1.00", "USD", "Later"))).encode()
}
