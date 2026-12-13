package com.pennywiseai.tracker.domain.security

import com.pennywiseai.tracker.data.backup.EncryptedBackupEnvelope
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class InvalidBackupPassphraseException(message: String = "Incorrect backup passphrase", cause: Throwable? = null) :
    Exception(message, cause)

object BackupEncryption {
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_LENGTH_BYTES = 16
    private const val IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

    private val secureRandom = SecureRandom()

    fun encrypt(plainText: String, passphrase: CharArray): EncryptedBackupEnvelope {
        val salt = ByteArray(SALT_LENGTH_BYTES).apply { secureRandom.nextBytes(this) }
        val iv = ByteArray(IV_LENGTH_BYTES).apply { secureRandom.nextBytes(this) }

        val pbeSpec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
        val secretKeyBytes = factory.generateSecret(pbeSpec).encoded
        val secretKey = SecretKeySpec(secretKeyBytes, "AES")

        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

        val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

        return EncryptedBackupEnvelope(
            encrypted = true,
            format = EncryptedBackupEnvelope.CURRENT_ENCRYPTED_FORMAT,
            algorithm = "AES-256-GCM",
            kdf = PBKDF2_ALGORITHM,
            iterations = PBKDF2_ITERATIONS,
            saltBase64 = Base64.getEncoder().encodeToString(salt),
            ivBase64 = Base64.getEncoder().encodeToString(iv),
            ciphertextBase64 = Base64.getEncoder().encodeToString(ciphertext)
        )
    }

    fun decrypt(envelope: EncryptedBackupEnvelope, passphrase: CharArray): String {
        return try {
            val salt = Base64.getDecoder().decode(envelope.saltBase64)
            val iv = Base64.getDecoder().decode(envelope.ivBase64)
            val ciphertext = Base64.getDecoder().decode(envelope.ciphertextBase64)

            val pbeSpec = PBEKeySpec(passphrase, salt, envelope.iterations.coerceAtLeast(1000), KEY_LENGTH_BITS)
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            val secretKeyBytes = factory.generateSecret(pbeSpec).encoded
            val secretKey = SecretKeySpec(secretKeyBytes, "AES")

            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))

            val decryptedBytes = cipher.doFinal(ciphertext)
            String(decryptedBytes, Charsets.UTF_8)
        } catch (e: AEADBadTagException) {
            throw InvalidBackupPassphraseException("Incorrect backup passphrase", e)
        } catch (e: Exception) {
            if (e is InvalidBackupPassphraseException) throw e
            throw InvalidBackupPassphraseException("Failed to decrypt backup: ${e.message}", e)
        }
    }
}
