package com.pennywiseai.tracker.data.household

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Household primitives on the platform JCA only (no new dependency; all of it
 * exists on API 26): P-256 ECDSA and ECDH, HKDF-SHA256 over HmacSHA256,
 * AES-256-GCM with random 96-bit nonces. See docs/household-protocol.md, "Primitives".
 */
object HouseholdCrypto {
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val POINT_BYTES = 65

    /** A wrapped epoch key: ephemeral point, nonce, 32-byte key and 16-byte tag. */
    const val WRAP_BYTES = POINT_BYTES + NONCE_BYTES + KEY_BYTES + 16

    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** RFC 5869 HKDF-SHA256 (the platform has no HKDF on API 26). */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..(255 * 32)) { "invalid HKDF-SHA256 output length" }
        val prk = hmacSha256(salt.takeIf { it.isNotEmpty() } ?: ByteArray(32), ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            t = hmacSha256(prk, t + info + i.toByte())
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    fun seal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray =
        gcm(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain)

    /** Throws on a wrong key, nonce, AAD or a tampered ciphertext. */
    fun open(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray =
        try {
            gcm(Cipher.DECRYPT_MODE, key, nonce, aad).doFinal(sealed)
        } catch (e: java.security.GeneralSecurityException) {
            reject("decryption failed")
        }

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher {
        if (nonce.size != NONCE_BYTES) reject("bad nonce")
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
        }
    }

    fun generateP256(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()

    private val p256 by lazy { (generateP256().public as ECPublicKey).params }

    /** Uncompressed SEC1: 0x04 || X || Y. */
    fun encodePoint(key: ECPublicKey): ByteArray = byteArrayOf(4) + key.w.affineX.toFixed() + key.w.affineY.toFixed()

    /**
     * Decodes a received public key, rejecting anything that isn't exactly 65 bytes,
     * uncompressed, and a point on P-256 (NIST SP 800-56A Rev. 3, 5.6.2.3).
     */
    fun decodePoint(bytes: ByteArray): ECPublicKey {
        if (bytes.size != POINT_BYTES || bytes[0] != 4.toByte()) reject("bad public key encoding")
        val x = BigInteger(1, bytes.copyOfRange(1, 33))
        val y = BigInteger(1, bytes.copyOfRange(33, 65))
        val curve = p256.curve
        val p = (curve.field as ECFieldFp).p
        if (x >= p || y >= p) reject("public key out of range")
        if (y.multiply(y).subtract(x.pow(3).add(curve.a.multiply(x)).add(curve.b)).mod(p).signum() != 0) {
            reject("public key not on P-256")
        }
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), p256)) as ECPublicKey
    }

    fun verify(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(decodePoint(publicKey))
                update(data)
                verify(signature)
            }
        } catch (e: Exception) {
            false
        }

    fun sign(privateKey: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(data)
            sign()
        }

    /** ECDH shared secret: the 32-byte big-endian X coordinate. */
    fun ecdh(privateKey: PrivateKey, peerPublic: ByteArray, provider: String? = null): ByteArray {
        val agreement = if (provider == null) KeyAgreement.getInstance("ECDH") else KeyAgreement.getInstance("ECDH", provider)
        agreement.init(privateKey)
        agreement.doPhase(decodePoint(peerPublic), true)
        return BigInteger(1, agreement.generateSecret()).toFixed()
    }

    private fun wrapInfo(householdId: String, epoch: Long, recipientUid: String) =
        canonical { tag("wrap").str(householdId).u64(epoch).str(recipientUid) }

    /** Wraps an epoch key to one member device: `eph_public (65) || nonce (12) || ciphertext+tag`. */
    fun wrapEpochKey(epochKey: ByteArray, householdId: String, epoch: Long, recipientUid: String, recipientAgree: ByteArray): ByteArray {
        val eph = generateP256()
        val info = wrapInfo(householdId, epoch, recipientUid)
        val kek = hkdf(ecdh(eph.private, recipientAgree), ByteArray(32), info, KEY_BYTES)
        val nonce = randomBytes(NONCE_BYTES)
        return encodePoint(eph.public as ECPublicKey) + nonce + seal(kek, nonce, epochKey, info)
    }

    fun unwrapEpochKey(wrapped: ByteArray, householdId: String, epoch: Long, myUid: String, keys: HouseholdDeviceKeys): ByteArray {
        if (wrapped.size != WRAP_BYTES) reject("bad wrapped key")
        val info = wrapInfo(householdId, epoch, myUid)
        val kek = hkdf(keys.agree(wrapped.copyOfRange(0, POINT_BYTES)), ByteArray(32), info, KEY_BYTES)
        val nonce = wrapped.copyOfRange(POINT_BYTES, POINT_BYTES + NONCE_BYTES)
        return open(kek, nonce, wrapped.copyOfRange(POINT_BYTES + NONCE_BYTES, wrapped.size), info)
            .also { if (it.size != KEY_BYTES) reject("bad epoch key") }
    }

    private fun BigInteger.toFixed(): ByteArray {
        val b = toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size) // drop the sign byte
            else -> ByteArray(32 - b.size) + b
        }
    }
}
