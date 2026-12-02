package com.pennywiseai.tracker.data.household

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** This device's household identity: a signing key and an agreement key, P-256 both. */
interface HouseholdDeviceKeys {
    /** Uncompressed SEC1, 65 bytes. */
    val signingPublic: ByteArray
    val agreementPublic: ByteArray

    /** ECDSA P-256 / SHA-256, ASN.1 DER. */
    fun sign(data: ByteArray): ByteArray

    /** ECDH with a validated peer key: the 32-byte X coordinate. */
    fun agree(peerPublic: ByteArray): ByteArray
}

/**
 * Device keys held by the Android Keystore. The signing key never leaves it. The
 * agreement key does too on API 31+ (`PURPOSE_AGREE_KEY`); below that it is a
 * software P-256 key whose PKCS#8 bytes are kept in no-backup storage, sealed
 * under a Keystore AES-GCM key, and it stays the key after an upgrade to API 31,
 * because the log pins it. Keystore keys never travel in a backup or a
 * device transfer, so a restored phone gets a new identity, as re-pair expects.
 */
class KeystoreDeviceKeys(context: Context, private val alias: String = "pennywise_household") : HouseholdDeviceKeys {
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val softwareAgreeFile = File(context.noBackupFilesDir, "$alias.agree")

    private val signAlias = "${alias}_sign"
    private val agreeAlias = "${alias}_agree"
    private val sealAlias = "${alias}_seal"

    private val signingKeyBytes: ByteArray by lazy {
        if (!keyStore.containsAlias(signAlias)) {
            generateKeystoreEc(signAlias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
        }
        HouseholdCrypto.encodePoint(keyStore.getCertificate(signAlias).publicKey as ECPublicKey)
    }

    private var deleted = false

    override val signingPublic: ByteArray get() = withKeys { signingKeyBytes.copyOf() }
    override val agreementPublic: ByteArray get() = withKeys { agreement.first.copyOf() }

    override fun sign(data: ByteArray): ByteArray = withKeys {
        signingKeyBytes // generates the key on first use
        HouseholdCrypto.sign(keyStore.getKey(signAlias, null) as PrivateKey, data)
    }

    private val keystoreAgreement by lazy { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !softwareAgreeFile.exists() }

    private val agreement: Pair<ByteArray, PrivateKey> by lazy {
        if (keystoreAgreement) {
            if (!keyStore.containsAlias(agreeAlias)) generateKeystoreEc(agreeAlias, KeyProperties.PURPOSE_AGREE_KEY)
            HouseholdCrypto.encodePoint(keyStore.getCertificate(agreeAlias).publicKey as ECPublicKey) to
                keyStore.getKey(agreeAlias, null) as PrivateKey
        } else {
            softwareAgreement()
        }
    }

    override fun agree(peerPublic: ByteArray): ByteArray = withKeys {
        HouseholdCrypto.ecdh(agreement.second, peerPublic, if (keystoreAgreement) ANDROID_KEYSTORE else null)
    }

    private inline fun <T> withKeys(block: () -> T): T = synchronized(keyLock) {
        check(!deleted) { "household identity deleted" }
        block()
    }

    /** Seals a small secret (the mailbox token) under this identity's Keystore AES key: `b64(nonce).b64(ciphertext)`. */
    fun sealSecret(plain: String): String = withKeys {
        val cipher = Cipher.getInstance(AES_GCM).apply { init(Cipher.ENCRYPT_MODE, sealKey()) }
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        b64(cipher.iv) + "." + b64(sealed)
    }

    /** Opens [sealSecret]'s output; throws when the key is gone (a device transfer or a deleted identity). */
    fun openSecret(sealed: String): String = withKeys {
        val (nonce, data) = sealed.split(".", limit = 2).map(::unb64)
        val key = keyStore.getKey(sealAlias, null) as? SecretKey ?: error("household seal key missing")
        val cipher = Cipher.getInstance(AES_GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce)) }
        String(cipher.doFinal(data), Charsets.UTF_8)
    }

    /** Deletes this identity. This instance stops working; a new one creates a new identity. */
    fun delete() {
        synchronized(keyLock) {
            if (deleted) return
            deleted = true
            listOf(signAlias, agreeAlias, sealAlias).forEach { if (keyStore.containsAlias(it)) keyStore.deleteEntry(it) }
            softwareAgreeFile.delete()
        }
    }

    private fun generateKeystoreEc(name: String, purposes: Int) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply {
            initialize(
                KeyGenParameterSpec.Builder(name, purposes)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .apply { if (purposes and KeyProperties.PURPOSE_SIGN != 0) setDigests(KeyProperties.DIGEST_SHA256) }
                    .build()
            )
        }.generateKeyPair()
    }

    /** File: bytes(public) || bytes(nonce) || bytes(sealed PKCS#8), the public key bound as the AAD. */
    private fun softwareAgreement(): Pair<ByteArray, PrivateKey> {
        if (softwareAgreeFile.exists() && keyStore.containsAlias(sealAlias)) {
            val r = CanonicalReader(softwareAgreeFile.readBytes())
            val public = r.bytes()
            val nonce = r.bytes()
            val sealed = r.bytes()
            val pkcs8 = Cipher.getInstance(AES_GCM).apply { init(Cipher.DECRYPT_MODE, sealKey(), GCMParameterSpec(128, nonce)); updateAAD(public) }.doFinal(sealed)
            return public to KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        }
        val pair = HouseholdCrypto.generateP256()
        val public = HouseholdCrypto.encodePoint(pair.public as ECPublicKey)
        val cipher = Cipher.getInstance(AES_GCM).apply { init(Cipher.ENCRYPT_MODE, sealKey()); updateAAD(public) }
        val sealed = cipher.doFinal(pair.private.encoded)
        val tmp = File(softwareAgreeFile.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write(canonical { bytes(public).bytes(cipher.iv).bytes(sealed) })
            it.fd.sync() // on disk before the rename, so a crash can't leave a torn key file
        }
        if (!tmp.renameTo(softwareAgreeFile)) error("could not store the household agreement key")
        return public to pair.private
    }

    private fun sealKey(): SecretKey {
        (keyStore.getKey(sealAlias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(sealAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    private companion object {
        val keyLock = Any()
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val AES_GCM = "AES/GCM/NoPadding"
    }
}
