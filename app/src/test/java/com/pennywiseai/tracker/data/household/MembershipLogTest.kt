package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.KEY_CHANGE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.LEAVE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pinned key changes only by a signed `KEY_CHANGE`; the log never forks or drops a member silently. */
class MembershipLogTest {
    private val hh = "6a1c0f8e-0000-4000-8000-000000000002"
    private val t = 1_780_000_000_000
    private val a = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000a")
    private val b = SimulatedPhone(hh, "00000000-0000-4000-8000-00000000000b")
    private val genesis = Envelope.decode(SimulatedPhone.genesis(a, b, t)).logEntries()
    private val state = genesis.fold(MembershipState(hh)) { s, e -> s.apply(e) }

    private fun rejects(entry: SignedLogEntry) = assertThrows(HouseholdRejectedException::class.java) { state.apply(entry) }

    @Test
    fun `genesis pins both members and wraps epoch 1 to each`() {
        assertEquals(setOf(a.uid, b.uid), state.active.map { it.uid }.toSet())
        assertEquals(state.epochKey(1, a.uid, a.keys)!!.toHex(), state.epochKey(1, b.uid, b.keys)!!.toHex())
        // Applying a stored entry again is a no-op, so the log can be replayed from Room.
        assertEquals(state.headSeq, genesis.fold(state) { s, e -> s.apply(e) }.headSeq)
    }

    @Test
    fun `a key change needs both the old and the new key`() {
        val next = SoftwareKeys()
        val change = state.next(KEY_CHANGE, b.uid, t, next.signingPublic, next.agreementPublic)
        rejects(SignedLogEntry.of(change, change.sign(b.uid, 1, next)))
        rejects(SignedLogEntry.of(change, change.sign(b.uid, 0, b.keys)))
        rejects(SignedLogEntry.of(change, change.sign(a.uid, 0, a.keys), change.sign(b.uid, 1, next)))

        val after = state.apply(SignedLogEntry.of(change, change.sign(b.uid, 0, b.keys), change.sign(b.uid, 1, next)))
        val member = after.members.getValue(b.uid)
        assertTrue(member.signingKey.contentEquals(next.signingPublic))
        assertTrue(member.pastSigningKeys.single().contentEquals(b.keys.signingPublic))
        assertFalse(member.signedBy(byteArrayOf(1), b.keys.sign(byteArrayOf(1))))
    }

    @Test
    fun `a key rotated away signs no new batch, and a key change needs a new epoch`() {
        val next = SoftwareKeys()
        val change = state.next(KEY_CHANGE, b.uid, t, next.signingPublic, next.agreementPublic)
        val signed = SignedLogEntry.of(change, change.sign(b.uid, 0, b.keys), change.sign(b.uid, 1, next))
        val after = state.apply(signed)
        val key = state.epochKey(1, a.uid, a.keys)!!
        val oldKeyBatch = Envelope.sealRecords(state, key, b.uid, b.keys, listOf(b.entry("e0000000-0000-4000-8000-000000000001", 1, "1.00", "USD", "Kiosk"))).encode()
        // Before the change in mailbox order it verifies; after it, the old key is refused.
        assertTrue(receiveEnvelope(oldKeyBatch, state) { key } is Received.Records)
        assertThrows(HouseholdRejectedException::class.java) { receiveEnvelope(oldKeyBatch, after) { key } }
        assertThrows(HouseholdRejectedException::class.java) { receiveEnvelope(Envelope.log(hh, 1, b.uid, next, listOf(signed)).encode(), state) { key } }
    }

    @Test
    fun `an ADD cannot re-pin a known uid`() {
        val thief = SoftwareKeys()
        val add = state.next(ADD, b.uid, t, thief.signingPublic, thief.agreementPublic)
        rejects(SignedLogEntry.of(add, add.sign(a.uid, 0, a.keys), add.sign(b.uid, 1, thief)))
    }

    @Test
    fun `an epoch must wrap to exactly the current members`() {
        val (full, _) = state.nextEpoch(t)
        val dropsB = LogEntry(hh, full.seq, full.prevHash, full.kind, "", epoch = full.epoch, createdAt = t, wraps = full.wraps - b.uid, keyHash = full.keyHash)
        rejects(SignedLogEntry.of(dropsB, dropsB.sign(a.uid, 0, a.keys)))
        // Signed by someone outside the household.
        rejects(SignedLogEntry.of(full, full.sign(a.uid, 0, SoftwareKeys())))
        assertEquals(2L, state.apply(SignedLogEntry.of(full, full.sign(b.uid, 0, b.keys))).epoch)
    }

    @Test
    fun `every wrap of an epoch must carry the one committed key`() {
        val (full, _) = state.nextEpoch(t)
        fun withWrapForB(wrap: ByteArray) =
            LogEntry(hh, full.seq, full.prevHash, full.kind, "", epoch = full.epoch, createdAt = t, wraps = full.wraps + (b.uid to wrap), keyHash = full.keyHash)
        rejects(withWrapForB(ByteArray(10)).let { SignedLogEntry.of(it, it.sign(a.uid, 0, a.keys)) })

        // A well-formed wrap of a different key lands in the log, but B refuses the key and stops syncing.
        val split = withWrapForB(HouseholdCrypto.wrapEpochKey(HouseholdCrypto.randomBytes(32), hh, full.epoch, b.uid, b.keys.agreementPublic))
        val after = state.apply(SignedLogEntry.of(split, split.sign(a.uid, 0, a.keys)))
        assertTrue(after.epochKey(2, a.uid, a.keys) != null)
        assertThrows(HouseholdForkException::class.java) { after.epochKey(2, b.uid, b.keys) }
        // So does a wrap that doesn't open at all.
        val garbage = withWrapForB(HouseholdCrypto.wrapEpochKey(HouseholdCrypto.randomBytes(32), hh, full.epoch, b.uid, SoftwareKeys().agreementPublic))
        assertThrows(HouseholdForkException::class.java) { state.apply(SignedLogEntry.of(garbage, garbage.sign(a.uid, 0, a.keys))).epochKey(2, b.uid, b.keys) }
    }

    @Test
    fun `a member leaves only by their own signature`() {
        val leave = state.next(LEAVE, b.uid, t)
        rejects(SignedLogEntry.of(leave, leave.sign(a.uid, 0, a.keys)))
        assertTrue(!state.apply(SignedLogEntry.of(leave, leave.sign(b.uid, 0, b.keys))).isActive(b.uid))
    }

    @Test
    fun `a different entry at an applied seq is a fork`() {
        val (epoch, _) = state.nextEpoch(t)
        val g = genesis[2].entry
        val other = LogEntry(hh, 2, genesis[1].hash, epoch.kind, "", epoch = 1, createdAt = t + 1, wraps = g.wraps, keyHash = g.keyHash)
        assertThrows(HouseholdForkException::class.java) { state.apply(SignedLogEntry.of(other, other.sign(a.uid, 0, a.keys))) }
        // One no member signed is junk, not a fork, so it can't stop the household syncing.
        rejects(SignedLogEntry.of(other, other.sign(a.uid, 0, SoftwareKeys())))
        // Nor can a key the log has retired since, such as a lost phone's.
        val leave = state.next(LEAVE, b.uid, t)
        val left = state.apply(SignedLogEntry.of(leave, leave.sign(b.uid, 0, b.keys)))
        assertThrows(HouseholdRejectedException::class.java) { left.apply(SignedLogEntry.of(other, other.sign(b.uid, 0, b.keys))) }
        // Nor an entry that breaks the rules at its seq, even signed by a member.
        val noHash = LogEntry(hh, 2, genesis[1].hash, epoch.kind, "", epoch = 1, createdAt = t + 1, wraps = g.wraps)
        rejects(SignedLogEntry.of(noHash, noHash.sign(a.uid, 0, a.keys)))
        assertThrows(HouseholdWaitException::class.java) {
            val ahead = LogEntry(hh, 9, state.headHash, epoch.kind, "", epoch = 2, createdAt = t, wraps = epoch.wraps)
            state.apply(SignedLogEntry.of(ahead, ahead.sign(a.uid, 0, a.keys)))
        }
    }
}
