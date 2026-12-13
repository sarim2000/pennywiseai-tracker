package com.pennywiseai.tracker.domain.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GpgEncryptionTest {

    @Test
    fun testSymmetricEncryptionAndDecryptionRoundTrip() {
        val originalText = """
            ; PennyWise AI Beancount Export
            2026-11-20 * "Swiggy" "Dinner"
                Expenses:Needs:FoodDrink  450.00 INR
                Assets:Bank:HDFC:1234    -450.00 INR
        """.trimIndent()
        val originalBytes = originalText.toByteArray(Charsets.UTF_8)
        val passphrase = "my-secure-master-password-123!".toCharArray()

        val encryptedBytes = GpgEncryption.encryptSymmetric(
            data = originalBytes,
            passphrase = passphrase,
            fileName = "backup.bean"
        )

        assertTrue(encryptedBytes.isNotEmpty())
        assertTrue(GpgEncryption.isPgpEncrypted(encryptedBytes))

        val decryptedBytes = GpgEncryption.decryptSymmetric(
            encryptedData = encryptedBytes,
            passphrase = passphrase
        )

        assertArrayEquals(originalBytes, decryptedBytes)
        assertEquals(originalText, String(decryptedBytes, Charsets.UTF_8))
    }

    @Test
    fun testDecryptionFailsWithWrongPassphrase() {
        val originalBytes = "Secret financial data".toByteArray(Charsets.UTF_8)
        val correctPassphrase = "correct-passphrase".toCharArray()
        val wrongPassphrase = "wrong-passphrase".toCharArray()

        val encryptedBytes = GpgEncryption.encryptSymmetric(
            data = originalBytes,
            passphrase = correctPassphrase
        )

        try {
            GpgEncryption.decryptSymmetric(encryptedBytes, wrongPassphrase)
            fail("Expected decryption to fail with wrong passphrase")
        } catch (e: Exception) {
            // Expected
            assertTrue(e.message?.contains("passphrase") == true || e.message?.contains("integrity") == true || e.message?.contains("decrypt") == true)
        }
    }

    @Test
    fun testIsPgpEncrypted() {
        assertFalse(GpgEncryption.isPgpEncrypted("not encrypted".toByteArray()))
        assertFalse(GpgEncryption.isPgpEncrypted(ByteArray(0)))

        val encrypted = GpgEncryption.encryptSymmetric(
            data = "Test".toByteArray(),
            passphrase = "pass".toCharArray()
        )
        assertTrue(GpgEncryption.isPgpEncrypted(encrypted))
    }
}
