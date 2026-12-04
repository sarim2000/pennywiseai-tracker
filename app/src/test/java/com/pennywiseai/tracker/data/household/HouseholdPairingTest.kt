package com.pennywiseai.tracker.data.household

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Both phones of an in-person pairing agree on the code and the genesis log; A refuses a stale, foreign or forged QR2. */
class HouseholdPairingTest {
    private val t = 1_780_000_000_000
    private val aKeys = SoftwareKeys()
    private val bKeys = SoftwareKeys()
    private val aUid = "00000000-0000-4000-8000-00000000000a"
    private val bUid = "00000000-0000-4000-8000-00000000000b"
    private val invite = invite(HouseholdCrypto.randomBytes(16))

    private fun invite(id: ByteArray) = PairingInvite(
        id, "0123456789abcdef0123456789abcdef", HouseholdCrypto.randomBytes(32), t,
        aUid, aKeys.signingPublic, aKeys.agreementPublic, HouseholdCrypto.randomBytes(32)
    )

    /** B scans QR1 as text and answers; A reads QR2 as text. */
    private fun bAnswers(qr1: PairingInvite = invite, keys: HouseholdDeviceKeys = bKeys): Pair<PairingReply, String> {
        val scanned = PairingInvite.decode(Pairing.parse(Pairing.text(qr1.bytes)))
        val (reply, code) = Pairing.reply(scanned, bUid, keys, HouseholdCrypto.randomBytes(32))
        return PairingReply.decode(Pairing.parse(Pairing.text(reply.bytes))) to code
    }

    private fun refused(reason: PairingException.Reason, block: () -> Unit) =
        assertEquals(reason, assertThrows(PairingException::class.java, block).reason)

    @Test
    fun `both phones show the same code and B's computed genesis is what A writes`() {
        val (reply, bCode) = bAnswers()
        val aCode = Pairing.check(invite, reply, t + 60_000)
        assertEquals(bCode, aCode)
        assertTrue(aCode.matches(Regex("\\d{6}")))

        val log = Pairing.genesisLog(invite, reply, aKeys, t + 60_000)
        val (create, add) = Pairing.genesis(invite, bUid, bKeys.signingPublic, bKeys.agreementPublic)
        assertEquals(create.body.toHex(), log[0].body.toHex())
        assertEquals(add.body.toHex(), log[1].body.toHex())
        // B, receiving A's genesis, gets the same members and epoch key.
        val state = log.fold(MembershipState(invite.householdId)) { s, e -> s.apply(e) }
        assertEquals(setOf(aUid, bUid), state.active.map { it.uid }.toSet())
        assertEquals(state.epochKey(1, aUid, aKeys)!!.toHex(), state.epochKey(1, bUid, bKeys)!!.toHex())
    }

    @Test
    fun `a swapped identity changes the code`() {
        val fixed = PairingInvite(
            ByteArray(16) { it.toByte() }, "0123456789abcdef0123456789abcdef", ByteArray(32) { 4 }, t,
            aUid, ByteArray(65) { it.toByte() }, ByteArray(65) { (it + 1).toByte() }, ByteArray(32) { 5 }
        )
        val agreement = ByteArray(65) { (it + 3).toByte() }
        assertEquals("968188", Pairing.code(fixed, bUid, ByteArray(65) { (it + 2).toByte() }, agreement))
        assertEquals("826719", Pairing.code(fixed, bUid, ByteArray(65) { (it + 7).toByte() }, agreement))
    }

    @Test
    fun `A refuses a reply after 5 minutes, to another invite, or with a forged signature`() {
        val (reply, _) = bAnswers()
        refused(PairingException.Reason.EXPIRED) { Pairing.check(invite, reply, t + Pairing.EXPIRY_MS + 1) }

        val (other, _) = bAnswers(invite(HouseholdCrypto.randomBytes(16)))
        refused(PairingException.Reason.WRONG_INVITE) { Pairing.check(invite, other, t) }

        // Someone else's keys under B's signatures.
        val mallory = SoftwareKeys()
        val forged = PairingReply(reply.inviteId, reply.memberUid, mallory.signingPublic, mallory.agreementPublic, reply.tokenHash, reply.addSignature, reply.registerSignature)
        refused(PairingException.Reason.BAD_SIGNATURE) { Pairing.check(invite, forged, t) }
    }

    @Test
    fun `a phone's own code isn't taken for the other step`() {
        assertThrows(HouseholdRejectedException::class.java) { PairingReply.decode(invite.bytes) }
        assertThrows(HouseholdRejectedException::class.java) { PairingInvite.decode(bAnswers().first.bytes) }
    }
}
