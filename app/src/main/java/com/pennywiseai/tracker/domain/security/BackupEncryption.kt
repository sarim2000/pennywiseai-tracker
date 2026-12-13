package com.pennywiseai.tracker.domain.security

import com.pennywiseai.tracker.data.backup.EncryptedBackupEnvelope
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom
import java.text.Normalizer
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

    private val PWENC_MAGIC = "PWENC".toByteArray(Charsets.US_ASCII)
    private const val PWENC_VERSION: Byte = 1
    private const val PWENC_KDF_PBKDF2_SHA256: Byte = 1
    private val PWENC_ITERATION_RANGE = 100_000..2_000_000
    private const val PWENC_SALT_BYTES = 16
    private const val PWENC_NONCE_PREFIX_BYTES = 8
    private const val PWENC_HEADER_BYTES = 5 + 1 + 1 + 4 + PWENC_SALT_BYTES + PWENC_NONCE_PREFIX_BYTES
    private const val PWENC_FRAME_BYTES = 64 * 1024
    private const val PWENC_TAG_BYTES = GCM_TAG_LENGTH_BITS / 8

    private val secureRandom = SecureRandom()

    fun isPwencEncrypted(firstBytes: ByteArray): Boolean =
        firstBytes.size >= PWENC_MAGIC.size && PWENC_MAGIC.indices.all { firstBytes[it] == PWENC_MAGIC[it] }

    /**
     * Checks whether a stream prefix represents an encrypted backup in either
     * the fork's JSON [EncryptedBackupEnvelope] format or upstream's `PWENC` format.
     */
    fun isEncryptedHeader(prefixBytes: ByteArray): Boolean {
        if (isPwencEncrypted(prefixBytes)) return true
        val headText = runCatching { prefixBytes.decodeToString() }.getOrNull() ?: return false
        return headText.contains("\"_encrypted\":") || headText.contains("\"_encrypted\" :")
    }

    fun isEncryptedFile(file: File): Boolean = runCatching {
        file.inputStream().use { stream ->
            val buf = ByteArray(256)
            val read = stream.read(buf)
            if (read <= 0) false else isEncryptedHeader(buf.copyOf(read))
        }
    }.getOrDefault(false)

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

    /**
     * Decrypts upstream's `PWENC` framed AES-256-GCM backup stream into its UTF-8 JSON string.
     */
    fun decryptPwenc(bytes: ByteArray, passphrase: CharArray): String =
        decryptPwenc(ByteArrayInputStream(bytes), passphrase)

    fun decryptPwenc(input: InputStream, passphrase: CharArray): String {
        val data = DataInputStream(input)
        val header = ByteArray(PWENC_HEADER_BYTES)
        readPwencFully(data, header)
        if (!isPwencEncrypted(header)) throw IOException("Not a PWENC encrypted backup")

        val fields = ByteBuffer.wrap(header, PWENC_MAGIC.size, PWENC_HEADER_BYTES - PWENC_MAGIC.size)
        val version = fields.get()
        if (version != PWENC_VERSION) throw IOException("Unsupported encrypted backup version $version")
        val kdf = fields.get()
        if (kdf != PWENC_KDF_PBKDF2_SHA256) throw IOException("Unsupported key derivation $kdf")
        val iterations = fields.int
        if (iterations !in PWENC_ITERATION_RANGE) throw IOException("Unsupported key derivation settings")

        val salt = ByteArray(PWENC_SALT_BYTES).also { fields.get(it) }
        val noncePrefix = ByteArray(PWENC_NONCE_PREFIX_BYTES).also { fields.get(it) }
        val key = derivePwencKey(passphrase, salt, iterations)

        val out = ByteArrayOutputStream()
        var index = 0
        while (true) {
            val flag = readPwencFully(data, ByteArray(1))[0].toInt()
            if (flag != 0 && flag != 1) throw IOException("Damaged encrypted backup")
            val length = try {
                data.readInt()
            } catch (e: EOFException) {
                throw IOException("Encrypted backup is incomplete", e)
            }
            if (length !in PWENC_TAG_BYTES..PWENC_FRAME_BYTES + PWENC_TAG_BYTES) {
                throw IOException("Damaged encrypted backup")
            }
            val sealed = readPwencFully(data, ByteArray(length))
            val plain = try {
                pwencCipher(key, header, noncePrefix, index, flag == 1).doFinal(sealed)
            } catch (e: AEADBadTagException) {
                if (index == 0) throw InvalidBackupPassphraseException("Incorrect backup passphrase", e)
                throw IOException("Damaged encrypted backup", e)
            }
            out.write(plain)
            if (flag == 1) break
            index++
        }
        if (data.read() != -1) throw IOException("Damaged encrypted backup")
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readPwencFully(data: DataInputStream, into: ByteArray): ByteArray {
        try {
            data.readFully(into)
        } catch (e: EOFException) {
            throw IOException("Encrypted backup is incomplete", e)
        }
        return into
    }

    private fun derivePwencKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val normalized = Normalizer.normalize(CharBuffer.wrap(passphrase), Normalizer.Form.NFC).toCharArray()
        val spec = PBEKeySpec(normalized, salt, iterations, KEY_LENGTH_BITS)
        try {
            val bytes = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES").also { bytes.fill(0) }
        } finally {
            spec.clearPassword()
            normalized.fill('\u0000')
        }
    }

    private fun pwencCipher(
        key: SecretKeySpec,
        header: ByteArray,
        noncePrefix: ByteArray,
        index: Int,
        isLast: Boolean
    ): Cipher {
        val nonce = ByteBuffer.allocate(PWENC_NONCE_PREFIX_BYTES + 4).put(noncePrefix).putInt(index).array()
        return Cipher.getInstance(CIPHER_TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce))
            updateAAD(header)
            updateAAD(ByteBuffer.allocate(5).putInt(index).put(if (isLast) 1 else 0).array())
        }
    }
}
