package com.pennywiseai.tracker.domain.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupEncryptionTest {

    @Test
    fun roundTripEncryptionDecryption() {
        val payload = """{"_format":"PennyWise AI Backup v2.0","database":{"transactions":[{"id":1,"amount":"50.00"}]}}"""
        val passphrase = "SecurePassword#2026!".toCharArray()

        val envelope = BackupEncryption.encrypt(payload, passphrase)
        assertTrue(envelope.encrypted)
        assertNotNull(envelope.saltBase64)
        assertNotNull(envelope.ivBase64)
        assertNotNull(envelope.ciphertextBase64)

        val decrypted = BackupEncryption.decrypt(envelope, passphrase)
        assertEquals(payload, decrypted)
    }

    @Test
    fun randomSaltsProduceDifferentCiphertexts() {
        val payload = "Same Payload Every Time"
        val passphrase = "test-passphrase".toCharArray()

        val envelope1 = BackupEncryption.encrypt(payload, passphrase)
        val envelope2 = BackupEncryption.encrypt(payload, passphrase)

        assertNotEquals(envelope1.saltBase64, envelope2.saltBase64)
        assertNotEquals(envelope1.ivBase64, envelope2.ivBase64)
        assertNotEquals(envelope1.ciphertextBase64, envelope2.ciphertextBase64)

        assertEquals(payload, BackupEncryption.decrypt(envelope1, passphrase))
        assertEquals(payload, BackupEncryption.decrypt(envelope2, passphrase))
    }

    @Test(expected = InvalidBackupPassphraseException::class)
    fun incorrectPassphraseFailsDecryption() {
        val payload = "Financial Data"
        val envelope = BackupEncryption.encrypt(payload, "RightPassphrase".toCharArray())
        BackupEncryption.decrypt(envelope, "WrongPassphrase".toCharArray())
    }

    @Test(expected = InvalidBackupPassphraseException::class)
    fun tamperedCiphertextFailsAuthentication() {
        val payload = "Authenticity Protected"
        val passphrase = "password123".toCharArray()
        val envelope = BackupEncryption.encrypt(payload, passphrase)

        // Corrupt the ciphertext
        val corrupted = envelope.copy(
            ciphertextBase64 = envelope.ciphertextBase64.dropLast(4) + "AAAA"
        )
        BackupEncryption.decrypt(corrupted, passphrase)
    }

    @Test
    fun decryptsUpstreamPwencMultiFrameAndDetectsHeaders() {
        val payload = "A".repeat(70_000) + "-caf\u00e9"
        val composedPass = "caf\u00e9-passphrase".toCharArray()
        val decomposedPass = "cafe\u0301-passphrase".toCharArray()

        val pwencBytes = encodePwencForTest(payload.toByteArray(Charsets.UTF_8), composedPass)
        assertTrue(BackupEncryption.isPwencEncrypted(pwencBytes))
        assertTrue(BackupEncryption.isEncryptedHeader(pwencBytes.copyOf(64)))
        assertTrue(BackupEncryption.isEncryptedHeader("""{"_encrypted":true}""".toByteArray()))
        assertFalse(BackupEncryption.isEncryptedHeader("""{"_format":"PennyWise AI Backup v2.0"}""".toByteArray()))

        assertEquals(payload, BackupEncryption.decryptPwenc(pwencBytes, decomposedPass))
    }

    @Test(expected = InvalidBackupPassphraseException::class)
    fun pwencWrongPassphraseThrowsInvalidPassphrase() {
        val pwencBytes = encodePwencForTest("secret".toByteArray(), "correct-pass".toCharArray())
        BackupEncryption.decryptPwenc(pwencBytes, "wrong-pass".toCharArray())
    }

    @Test(expected = IOException::class)
    fun pwencTrailingGarbageFails() {
        val pwencBytes = encodePwencForTest("secret".toByteArray(), "correct-pass".toCharArray()) + byteArrayOf(1)
        BackupEncryption.decryptPwenc(pwencBytes, "correct-pass".toCharArray())
    }

    private fun encodePwencForTest(plain: ByteArray, passphrase: CharArray): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val noncePrefix = ByteArray(8).also(random::nextBytes)
        val iterations = 100_000
        val header = ByteBuffer.allocate(35)
            .put("PWENC".toByteArray(Charsets.US_ASCII))
            .put(1.toByte())
            .put(1.toByte())
            .putInt(iterations)
            .put(salt)
            .put(noncePrefix)
            .array()

        val normalized = Normalizer.normalize(CharBuffer.wrap(passphrase), Normalizer.Form.NFC).toCharArray()
        val secretBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(normalized, salt, iterations, 256)).encoded
        val key = SecretKeySpec(secretBytes, "AES")

        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(header)

        val frameSize = 64 * 1024
        var offset = 0
        var index = 0
        while (true) {
            val remaining = plain.size - offset
            val chunkLen = minOf(remaining, frameSize)
            val isLast = offset + chunkLen >= plain.size
            val nonce = ByteBuffer.allocate(12).put(noncePrefix).putInt(index).array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
                updateAAD(header)
                updateAAD(ByteBuffer.allocate(5).putInt(index).put(if (isLast) 1 else 0).array())
            }
            val sealed = cipher.doFinal(plain, offset, chunkLen)
            data.writeByte(if (isLast) 1 else 0)
            data.writeInt(sealed.size)
            data.write(sealed)
            offset += chunkLen
            if (isLast) break
            index++
        }
        data.flush()
        return out.toByteArray()
    }
}
