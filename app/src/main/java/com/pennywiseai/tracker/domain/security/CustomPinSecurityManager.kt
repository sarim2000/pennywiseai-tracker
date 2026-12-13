package com.pennywiseai.tracker.domain.security

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

sealed interface PinVerificationResult {
    data object Success : PinVerificationResult
    data class Incorrect(val remainingAttempts: Int) : PinVerificationResult
    data class LockedOut(val remainingSeconds: Int) : PinVerificationResult
    data object NoPinSet : PinVerificationResult
    data class Error(val message: String) : PinVerificationResult
}

@Singleton
class CustomPinSecurityManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val masterKeyProvider: MasterKeyProvider
) {
    companion object {
        private const val PREFS_NAME = "pennywise_pin_security"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_IV = "pin_iv"
        private const val KEY_CIPHERTEXT = "pin_ciphertext"
        private const val KEY_PIN_LENGTH = "pin_length"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"

        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS = 100_000
        private const val KEY_LENGTH_BITS = 256
        private const val SALT_LENGTH_BYTES = 16
        private const val GCM_TAG_LENGTH_BITS = 128
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L

        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 6
    }

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isPinSet(): Boolean {
        return prefs.contains(KEY_SALT) &&
               prefs.contains(KEY_IV) &&
               prefs.contains(KEY_CIPHERTEXT)
    }

    fun getPinLength(): Int {
        return prefs.getInt(KEY_PIN_LENGTH, MIN_PIN_LENGTH).coerceIn(MIN_PIN_LENGTH, MAX_PIN_LENGTH)
    }

    fun getRemainingLockoutSeconds(): Int {
        val lockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        val now = System.currentTimeMillis()
        return if (lockoutUntil > now) {
            (((lockoutUntil - now) + 999) / 1000).toInt()
        } else {
            0
        }
    }

    suspend fun setPin(pin: String): Boolean = withContext(Dispatchers.Default) {
        if (pin.length !in MIN_PIN_LENGTH..MAX_PIN_LENGTH || !pin.all { it.isDigit() }) {
            return@withContext false
        }

        return@withContext try {
            val salt = ByteArray(SALT_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }

            val pbeSpec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            val derivedBytes = factory.generateSecret(pbeSpec).encoded

            val masterKey = masterKeyProvider.getOrCreateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(derivedBytes)

            prefs.edit()
                .putString(KEY_SALT, Base64.getEncoder().encodeToString(salt))
                .putString(KEY_IV, Base64.getEncoder().encodeToString(iv))
                .putString(KEY_CIPHERTEXT, Base64.getEncoder().encodeToString(ciphertext))
                .putInt(KEY_PIN_LENGTH, pin.length)
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL, 0L)
                .commit()

            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun verifyPin(candidatePin: String): PinVerificationResult = withContext(Dispatchers.Default) {
        val remainingSeconds = getRemainingLockoutSeconds()
        if (remainingSeconds > 0) {
            return@withContext PinVerificationResult.LockedOut(remainingSeconds)
        }

        val saltBase64 = prefs.getString(KEY_SALT, null)
        val ivBase64 = prefs.getString(KEY_IV, null)
        val ciphertextBase64 = prefs.getString(KEY_CIPHERTEXT, null)

        if (saltBase64 == null || ivBase64 == null || ciphertextBase64 == null) {
            return@withContext PinVerificationResult.NoPinSet
        }

        return@withContext try {
            val salt = Base64.getDecoder().decode(saltBase64)
            val iv = Base64.getDecoder().decode(ivBase64)
            val ciphertext = Base64.getDecoder().decode(ciphertextBase64)

            val pbeSpec = PBEKeySpec(candidatePin.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            val candidateBytes = factory.generateSecret(pbeSpec).encoded

            val masterKey = masterKeyProvider.getOrCreateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, gcmSpec)
            val expectedBytes = cipher.doFinal(ciphertext)

            val matches = MessageDigest.isEqual(candidateBytes, expectedBytes)

            if (matches) {
                prefs.edit()
                    .putInt(KEY_FAILED_ATTEMPTS, 0)
                    .putLong(KEY_LOCKOUT_UNTIL, 0L)
                    .apply()
                PinVerificationResult.Success
            } else {
                val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
                val editor = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, attempts)
                if (attempts >= MAX_FAILED_ATTEMPTS) {
                    val lockoutUntil = System.currentTimeMillis() + LOCKOUT_DURATION_MS
                    editor.putLong(KEY_LOCKOUT_UNTIL, lockoutUntil)
                    editor.apply()
                    PinVerificationResult.LockedOut((LOCKOUT_DURATION_MS / 1000).toInt())
                } else {
                    editor.apply()
                    val remaining = MAX_FAILED_ATTEMPTS - attempts
                    PinVerificationResult.Incorrect(remaining)
                }
            }
        } catch (e: Exception) {
            PinVerificationResult.Error(e.message ?: "Verification failed")
        }
    }

    fun clearPin() {
        prefs.edit().clear().apply()
    }
}
