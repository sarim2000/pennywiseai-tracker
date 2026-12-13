package com.pennywiseai.tracker.email.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class KeystoreSecretBoxTest {

    private class InMemoryKeyProvider : EmailSecretKeyProvider {
        private val keys = mutableMapOf<String, SecretKey>()

        override fun getOrCreateKey(alias: String): SecretKey {
            return keys.getOrPut(alias) {
                KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            }
        }

        override fun deleteKey(alias: String) {
            keys.remove(alias)
        }
    }

    @Test
    fun `seal and open round-trips plaintext without storing plaintext`() {
        val box = KeystoreSecretBox(InMemoryKeyProvider())
        val secret = "abcd efgh ijkl mnop"

        val sealed = box.seal(KeystoreSecretBox.ALIAS_IMAP_PASSWORD, secret)

        assertNotEquals(secret, sealed)
        assertEquals(secret, box.open(KeystoreSecretBox.ALIAS_IMAP_PASSWORD, sealed))
    }

    @Test
    fun `tampered or deleted key returns null`() {
        val provider = InMemoryKeyProvider()
        val box = KeystoreSecretBox(provider)
        val sealed = box.seal(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN, "bridge-token-123")

        assertNull(box.open(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN, "not-valid-ciphertext"))

        box.deleteKey(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN)
        assertNull(box.open(KeystoreSecretBox.ALIAS_BRIDGE_TOKEN, sealed))
    }
}
