package com.pennywiseai.tracker.email.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Provides AES-256-GCM keys keyed by alias. Abstracted so JVM unit tests can
 * supply an in-memory key without needing AndroidKeyStore.
 */
interface EmailSecretKeyProvider {
    fun getOrCreateKey(alias: String): SecretKey
    fun deleteKey(alias: String)
}

@Singleton
class AndroidKeyStoreEmailKeyProvider @Inject constructor() : EmailSecretKeyProvider {
    override fun getOrCreateKey(alias: String): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    override fun deleteKey(alias: String) {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias)
            }
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

/**
 * Seals write-only secrets (IMAP App Password, Email Bridge Bearer Token, ntfy secret)
 * using Android Keystore AES-256-GCM so plaintext never touches disk.
 */
@Singleton
class KeystoreSecretBox @Inject constructor(
    private val keyProvider: EmailSecretKeyProvider
) {
    fun seal(alias: String, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.ENCRYPT_MODE, keyProvider.getOrCreateKey(alias))
        }
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return "${encoder.encodeToString(cipher.iv)}.${encoder.encodeToString(ciphertext)}"
    }

    fun open(alias: String, sealed: String): String? {
        return runCatching {
            val parts = sealed.split(".", limit = 2)
            if (parts.size != 2) return null
            val decoder = Base64.getDecoder()
            val iv = decoder.decode(parts[0])
            val data = decoder.decode(parts[1])
            val cipher = Cipher.getInstance(TRANSFORM).apply {
                init(Cipher.DECRYPT_MODE, keyProvider.getOrCreateKey(alias), GCMParameterSpec(GCM_TAG_BITS, iv))
            }
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrNull()
    }

    fun deleteKey(alias: String) {
        keyProvider.deleteKey(alias)
    }

    companion object {
        const val ALIAS_IMAP_PASSWORD = "pennywise_email_imap_password"
        const val ALIAS_BRIDGE_TOKEN = "pennywise_email_bridge_token"
        /** Legacy alias retained solely to decrypt tokens sealed before the Email Bridge rename. */
        internal const val LEGACY_ALIAS_RELAY_TOKEN = "pennywise_email_relay_token"
        const val ALIAS_NTFY_SECRET = "pennywise_email_ntfy_secret"

        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
