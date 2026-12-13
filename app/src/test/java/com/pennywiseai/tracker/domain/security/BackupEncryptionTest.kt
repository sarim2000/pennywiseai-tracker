package com.pennywiseai.tracker.domain.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
