package com.pennywiseai.tracker.data.household

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.CREATE
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.interfaces.ECPublicKey

/**
 * The household crypto on a real Keystore and the platform JCA, down to API 26
 * (run on the Api26_Migration AVD and a current one): Keystore ECDSA signing, the
 * agreement key (Keystore on API 31+, software sealed under a Keystore AES key
 * below), and a full log + batch round trip with a Keystore-backed member.
 */
@RunWith(AndroidJUnit4::class)
class HouseholdKeystoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keys = KeystoreDeviceKeys(context, "household_keystore_test")
    private val hh = "6a1c0f8e-0000-4000-8000-000000000004"
    private val t = 1_780_000_000_000

    @After fun deleteKeys() = keys.delete()

    private class SoftwareKeys : HouseholdDeviceKeys {
        private val signing = HouseholdCrypto.generateP256()
        private val agreement = HouseholdCrypto.generateP256()
        override val signingPublic = HouseholdCrypto.encodePoint(signing.public as ECPublicKey)
        override val agreementPublic = HouseholdCrypto.encodePoint(agreement.public as ECPublicKey)
        override fun sign(data: ByteArray) = HouseholdCrypto.sign(signing.private, data)
        override fun agree(peerPublic: ByteArray) = HouseholdCrypto.ecdh(agreement.private, peerPublic)
    }

    @Test
    fun deletingBeforeFirstUsePreventsLazyKeyCreation() {
        keys.delete()
        assertThrows(IllegalStateException::class.java) { keys.signingPublic }
        assertThrows(IllegalStateException::class.java) { keys.agreementPublic }
    }

    @Test
    fun keystoreIdentitySignsUnwrapsForThreeDevicesAndSurvivesARestart() {
        val data = byteArrayOf(1, 2, 3)
        assertTrue(HouseholdCrypto.verify(keys.signingPublic, data, keys.sign(data)))

        val devices = listOf<HouseholdDeviceKeys>(keys, SoftwareKeys(), SoftwareKeys())
        val epochKey = HouseholdCrypto.randomBytes(32)
        devices.forEachIndexed { i, d ->
            val wrapped = HouseholdCrypto.wrapEpochKey(epochKey, hh, 1, "member-$i", d.agreementPublic)
            assertArrayEquals(epochKey, HouseholdCrypto.unwrapEpochKey(wrapped, hh, 1, "member-$i", d))
        }

        // A new instance, as after a process restart, is the same identity.
        val again = KeystoreDeviceKeys(context, "household_keystore_test")
        assertArrayEquals(keys.signingPublic, again.signingPublic)
        assertArrayEquals(keys.agreementPublic, again.agreementPublic)
        val wrapped = HouseholdCrypto.wrapEpochKey(epochKey, hh, 2, "member-0", keys.agreementPublic)
        assertArrayEquals(epochKey, HouseholdCrypto.unwrapEpochKey(wrapped, hh, 2, "member-0", again))

        // Deleting retires this instance; a new one is a new identity.
        again.delete()
        assertThrows(IllegalStateException::class.java) { again.sign(data) }
        val fresh = KeystoreDeviceKeys(context, "household_keystore_test")
        assertFalse(fresh.signingPublic.contentEquals(keys.signingPublic))
        assertFalse(fresh.agreementPublic.contentEquals(keys.agreementPublic))
        assertTrue(HouseholdCrypto.verify(fresh.signingPublic, data, fresh.sign(data)))
    }

    @Test
    fun keystoreMemberAndSoftwareMemberExchangeSignedEncryptedBatches() {
        val (a, b) = "00000000-0000-4000-8000-00000000000a" to "00000000-0000-4000-8000-00000000000b"
        val bKeys = SoftwareKeys()
        var s = MembershipState(hh)
        val create = s.next(CREATE, a, t, keys.signingPublic, keys.agreementPublic)
        val e0 = SignedLogEntry.of(create, create.sign(a, 1, keys)).also { s = s.apply(it) }
        val add = s.next(ADD, b, t, bKeys.signingPublic, bKeys.agreementPublic)
        val e1 = SignedLogEntry.of(add, add.sign(a, 0, keys), add.sign(b, 1, bKeys)).also { s = s.apply(it) }
        val epoch = s.nextEpoch(t).first
        val log = Envelope.log(hh, 0, a, keys, listOf(e0, e1, SignedLogEntry.of(epoch, epoch.sign(a, 0, keys)))).encode()

        // B learns the household from A's Keystore-signed log, then each reads the other's batch.
        val state = (receiveEnvelope(log, MembershipState(hh)) { null } as Received.Log).state
        val aKey = state.epochKey(1, a, keys)!!
        val bKey = state.epochKey(1, b, bKeys)!!
        assertArrayEquals(aKey, bKey)

        val fromA = Envelope.sealRecords(state, aKey, a, keys, listOf(EntryRecord("e1", a, 1, false, "12.50", "EUR", "Market", occurredAt = t).signed(hh, keys)))
        val fromB = Envelope.sealRecords(state, bKey, b, bKeys, listOf(EntryRecord("e2", b, 1, false, "8.00", "EUR", "Bakery", occurredAt = t).signed(hh, bKeys)))
        val atB = receiveEnvelope(fromA.encode(), state) { bKey } as Received.Records
        val atA = receiveEnvelope(fromB.encode(), state) { aKey } as Received.Records
        assertEquals("Market", (atB.records.single() as EntryRecord).merchant)
        assertEquals("Bakery", (atA.records.single() as EntryRecord).merchant)
    }
}
