package com.pennywiseai.tracker.data.household

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HouseholdCryptoTest {

    @Test
    fun `hkdf matches RFC 5869 test case 1`() {
        val okm = HouseholdCrypto.hkdf(
            ikm = ByteArray(22) { 0x0b },
            salt = ByteArray(13) { it.toByte() },
            info = ByteArray(10) { (0xf0 + it).toByte() },
            length = 42
        )
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.toHex())
    }

    @Test
    fun `a received key off the curve is refused before any ECDH`() {
        val good = SoftwareKeys().agreementPublic
        val offCurve = good.copyOf().also { it[64] = (it[64] + 1).toByte() }
        assertThrows(HouseholdRejectedException::class.java) { HouseholdCrypto.decodePoint(offCurve) }
        assertThrows(HouseholdRejectedException::class.java) { HouseholdCrypto.decodePoint(good.copyOf(33)) }
    }

    @Test
    fun `an epoch key unwraps only for its recipient`() {
        val (a, b) = SoftwareKeys() to SoftwareKeys()
        val key = HouseholdCrypto.randomBytes(32)
        val wrapped = HouseholdCrypto.wrapEpochKey(key, "h", 1, "a", a.agreementPublic)
        assertEquals(key.toHex(), HouseholdCrypto.unwrapEpochKey(wrapped, "h", 1, "a", a).toHex())
        assertThrows(HouseholdRejectedException::class.java) { HouseholdCrypto.unwrapEpochKey(wrapped, "h", 1, "a", b) }
        assertThrows(HouseholdRejectedException::class.java) { HouseholdCrypto.unwrapEpochKey(wrapped, "h", 2, "a", a) }
    }
}
