package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.KEY_CHANGE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.LEAVE
import org.junit.Assert.assertEquals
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
        // What B signed with the old key still verifies.
        assertTrue(member.signedBy(byteArrayOf(1), b.keys.sign(byteArrayOf(1))))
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
        val dropsB = LogEntry(hh, full.seq, full.prevHash, full.kind, "", epoch = full.epoch, createdAt = t, wraps = full.wraps - b.uid)
        rejects(SignedLogEntry.of(dropsB, dropsB.sign(a.uid, 0, a.keys)))
        // Signed by someone outside the household.
        rejects(SignedLogEntry.of(full, full.sign(a.uid, 0, SoftwareKeys())))
        assertEquals(2L, state.apply(SignedLogEntry.of(full, full.sign(b.uid, 0, b.keys))).epoch)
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
        val other = LogEntry(hh, 2, genesis[1].hash, epoch.kind, "", epoch = 1, createdAt = t + 1, wraps = genesis[2].entry.wraps)
        assertThrows(HouseholdForkException::class.java) { state.apply(SignedLogEntry.of(other, other.sign(a.uid, 0, a.keys))) }
        assertThrows(HouseholdWaitException::class.java) {
            val ahead = LogEntry(hh, 9, state.headHash, epoch.kind, "", epoch = 2, createdAt = t, wraps = epoch.wraps)
            state.apply(SignedLogEntry.of(ahead, ahead.sign(a.uid, 0, a.keys)))
        }
    }
}
