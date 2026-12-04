package com.pennywiseai.tracker.data.household

import java.security.interfaces.ECPublicKey

/** Device keys held in memory, standing in for the Keystore on the JVM. */
class SoftwareKeys : HouseholdDeviceKeys {
    private val signing = HouseholdCrypto.generateP256()
    private val agreement = HouseholdCrypto.generateP256()
    override val signingPublic = HouseholdCrypto.encodePoint(signing.public as ECPublicKey)
    override val agreementPublic = HouseholdCrypto.encodePoint(agreement.public as ECPublicKey)
    override fun sign(data: ByteArray) = HouseholdCrypto.sign(signing.private, data)
    override fun agree(peerPublic: ByteArray) = HouseholdCrypto.ecdh(agreement.private, peerPublic)
}
