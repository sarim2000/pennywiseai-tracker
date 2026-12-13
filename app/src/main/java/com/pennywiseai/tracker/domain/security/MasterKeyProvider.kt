package com.pennywiseai.tracker.domain.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton

interface MasterKeyProvider {
    fun getOrCreateKey(): SecretKey
}

@Singleton
class DefaultMasterKeyProvider @Inject constructor() : MasterKeyProvider {
    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "pennywise_custom_pin_master_key"
    }

    @Volatile
    private var fallbackKey: SecretKey? = null

    override fun getOrCreateKey(): SecretKey {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
                if (entry != null) return entry.secretKey
            }

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()

            keyGenerator.init(spec)
            keyGenerator.generateKey()
        } catch (_: Exception) {
            // Fallback for JVM unit tests or test environments where AndroidKeyStore is unavailable
            fallbackKey ?: synchronized(this) {
                fallbackKey ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
                    fallbackKey = it
                }
            }
        }
    }
}
