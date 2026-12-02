package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.KEY_CHANGE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.LEAVE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.REPLACE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
        val honestView = a.view()

        // Forged author: B signs an envelope that claims to be from A.
        val real = Envelope.decode(b.publish(b.entry("e0000000-0000-4000-8000-000000000003", 1, "1.00", "USD", "Forged")))
        val forged = Envelope(real.kind, hh, real.epoch, a.uid, real.batchId, real.nonce, real.payload, real.signature).encode()
        // B writes A's entry under its own envelope, and takes over A's uid with a record of its own.
        val bWritesA = b.publish(EntryRecord(groceries, a.uid, 9, false, "0.01", "USD", "Hijack", occurredAt = t).signed(hh, b.keys))
        val bTakesUid = b.publish(EntryRecord(groceries, b.uid, 9, false, "0.01", "USD", "Hijack", occurredAt = t).signed(hh, b.keys))
        listOf(forged, bWritesA, bTakesUid).forEach(::send)
        assertEquals(2, a.rejected.size)
        assertEquals("45.00", a.entries.getValue(groceries).amount.toPlainString())

        // C joins, publishes, leaves; nothing is sealed until the epoch rotates; then a batch under the old epoch is
        // refused, whether from C, who left, or from A, who stayed (in mailbox order it came after the rotation).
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
        assertThrows(IllegalStateException::class.java) { a.publish(a.entry("e0000000-0000-4000-8000-000000000007", 1, "2.00", "USD", "Held")) }
        val epoch3 = a.state.nextEpoch(t).first // A has the lowest uid, so A rotates
        send(a.publishLog(SignedLogEntry.of(epoch3, epoch3.sign(a.uid, 0, a.keys))))
        assertEquals(3L, b.state.epoch)
        send(c.publishAt(2, c.entry(tea, 2, "300.00", "GBP", "Tea Room")))
        assertEquals("author has left", b.rejected.last())
        send(a.publishAt(2, a.entry("e0000000-0000-4000-8000-000000000007", 1, "2.00", "USD", "Stale")))
        assertEquals("stale epoch", b.rejected.last())
        // An envelope whose epoch was rewritten fails its signature; one from a future epoch waits.
        val good = Envelope.decode(a.publish(a.entry("e0000000-0000-4000-8000-000000000005", 1, "5.00", "USD", "Bakery")))
        send(Envelope(good.kind, hh, 2, good.author, good.batchId, good.nonce, good.payload, good.signature).encode())
        assertEquals("bad envelope signature", b.rejected.last())
        send(good.encode())
        send(a.publishAt(9, a.entry("e0000000-0000-4000-8000-000000000006", 1, "1.00", "USD", "Later")))
        assertEquals(1, b.inbox.size)

        // Out of order: a copy of B gets the honest two-member part backwards (deletes before creates,
        // edits before originals, records before the log), then all of it again in mailbox order.
        val late = SimulatedPhone(hh, b.uid, b.keys)
        late.receive(*honest.reversed().toTypedArray())
        assertEquals(honestView, late.view())
        late.receive(*mailbox.toTypedArray())

        assertEquals(a.view(), b.view())
        assertEquals(a.view(), late.view())
        assertEquals("Food", a.categories.getValue(cat).name)
        assertTrue(a.entries.getValue(fuel).tombstone)
        assertEquals(1L, a.entries.getValue(tea).revision)
        assertEquals(4, a.entries.size)
    }

    @Test
    fun `receive a complete key change and replacement before exchanging encrypted entries`() {
        send(SimulatedPhone.genesis(a, b, t))
        val nextB = SimulatedPhone(hh, b.uid)
        nextB.receive(*mailbox.toTypedArray())
        val change = a.state.next(
            KEY_CHANGE,
            b.uid, t, nextB.keys.signingPublic, nextB.keys.agreementPublic
        )
        val signedChange = SignedLogEntry.of(change, change.sign(b.uid, 0, b.keys), change.sign(b.uid, 1, nextB.keys))
        val previousEpoch = Envelope.decode(mailbox.single()).logEntries().last()
        b.receive(a.publishLog(signedChange, previousEpoch))
        assertEquals("membership change requires a newly applied epoch", b.rejected.single())
        assertEquals(2L, b.state.headSeq)

        val rotate = a.state.apply(signedChange).nextEpoch(t).first
        val rotation = a.publishLog(signedChange, SignedLogEntry.of(rotate, rotate.sign(a.uid, 0, a.keys)))
        a.receive(rotation)
        nextB.receive(rotation)
        assertEquals(a.epochKey(2)!!.toHex(), nextB.epochKey(2)!!.toHex())
        a.receive(nextB.publish(nextB.entry("after-change", 1, "2", "USD", "Market")))
        assertEquals("Market", a.entries.getValue("after-change").merchant)

        val c = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000c")
        c.receive(*mailbox.toTypedArray(), rotation)
        val add = a.state.next(ADD, c.uid, t, c.keys.signingPublic, c.keys.agreementPublic)
        val signedAdd = SignedLogEntry.of(add, add.sign(a.uid, 0, a.keys), add.sign(c.uid, 1, c.keys))
        val added = a.state.apply(signedAdd)
        val replace = added.next(REPLACE, b.uid, t)
        val signedReplace = SignedLogEntry.of(replace, replace.sign(a.uid, 0, a.keys))
        val epoch = added.apply(signedReplace).nextEpoch(t).first
        val replacement = a.publishLog(signedAdd, signedReplace, SignedLogEntry.of(epoch, epoch.sign(a.uid, 0, a.keys)))
        a.receive(replacement)
        c.receive(replacement)
        assertEquals(a.epochKey(3)!!.toHex(), c.epochKey(3)!!.toHex())
        assertFalse(a.state.isActive(b.uid))
        c.receive(a.publish(a.entry("after-replace", 1, "3", "USD", "Bakery")))
        assertEquals("Bakery", c.entries.getValue("after-replace").merchant)
    }

    @Test
    fun `two different bodies at one revision or lamport resolve the same in either order`() {
        val uid = "e0000000-0000-4000-8000-000000000008"
        val x = a.entry(uid, 3, "1.00", "USD", "One")
        val y = a.entry(uid, 3, "2.00", "USD", "Two")
        fun entries(vararg rs: EntryRecord) = rs.fold<EntryRecord, HouseholdEntryEntity?>(null) { row, r ->
            HouseholdApply.entry(row, r, hh) ?: row
        }!!.signature!!.toHex()
        assertEquals(entries(x, y), entries(y, x))
        assertEquals(entries(x, y), entries(x, y, x))

        val cat = "c0000000-0000-4000-8000-000000000002"
        val p = CategoryRecord(cat, "Rent", 4, a.uid).signed(hh, a.keys)
        val q = CategoryRecord(cat, "Bills", 4, a.uid).signed(hh, a.keys)
        fun categories(vararg rs: CategoryRecord) = rs.fold<CategoryRecord, HouseholdCategoryEntity?>(null) { row, r ->
            HouseholdApply.category(row, r, hh) ?: row
        }!!.name
        assertEquals(categories(p, q), categories(q, p))
    }

    @Test
    fun `an unpadded records batch is refused`() {
        send(SimulatedPhone.genesis(a, b, t))
        val key = a.epochKey(1)!!
        val json = RecordsJson.encode(listOf(a.entry("e0000000-0000-4000-8000-000000000009", 1, "1.00", "USD", "Exact")))
        val plain = canonical { bytes(json) }
        val nonce = HouseholdCrypto.randomBytes(HouseholdCrypto.NONCE_BYTES)
        val batchId = "b0000000-0000-4000-8000-000000000001"
        val aad = canonical { tag("batch").u8(PROTOCOL_VERSION).u8(Envelope.RECORDS).str(hh).u64(1).str(a.uid).str(batchId) }
        val sealed = HouseholdCrypto.seal(key, nonce, plain, aad)
        val h = HouseholdCrypto.sha256(canonical { bytes(nonce).bytes(sealed) })
        val sig = a.keys.sign(aad + canonical { bytes(h) })
        b.receive(Envelope(Envelope.RECORDS, hh, 1, a.uid, batchId, nonce, sealed, sig).encode())
        assertEquals("records batch not padded", b.rejected.single())
    }
}
