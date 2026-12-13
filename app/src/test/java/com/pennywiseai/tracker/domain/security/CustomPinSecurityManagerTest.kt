package com.pennywiseai.tracker.domain.security

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CustomPinSecurityManagerTest {

    private class FakeSharedPreferences : SharedPreferences {
        val map = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String> ?: defValues)
        override fun getInt(key: String, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor(this)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        class Editor(private val prefs: FakeSharedPreferences) : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearPending = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor {
                pending[key] = value
                return this
            }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
                pending[key] = values
                return this
            }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor {
                pending[key] = value
                return this
            }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor {
                pending[key] = value
                return this
            }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
                pending[key] = value
                return this
            }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
                pending[key] = value
                return this
            }
            override fun remove(key: String): SharedPreferences.Editor {
                pending[key] = this
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                clearPending = true
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearPending) {
                    prefs.map.clear()
                    clearPending = false
                }
                for ((k, v) in pending) {
                    if (v === this) prefs.map.remove(k) else prefs.map[k] = v
                }
                pending.clear()
            }
        }
    }

    private lateinit var fakePrefs: FakeSharedPreferences
    private lateinit var context: Context
    private lateinit var masterKeyProvider: MasterKeyProvider
    private lateinit var pinManager: CustomPinSecurityManager

    @Before
    fun setUp() {
        fakePrefs = FakeSharedPreferences()
        context = mockk(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns fakePrefs
        masterKeyProvider = DefaultMasterKeyProvider()
        pinManager = CustomPinSecurityManager(context, masterKeyProvider)
    }

    @Test
    fun `no PIN set initially`() = runBlocking {
        assertFalse(pinManager.isPinSet())
        val result = pinManager.verifyPin("1234")
        assertTrue(result is PinVerificationResult.NoPinSet)
    }

    @Test
    fun `rejects invalid PIN lengths and characters`() = runBlocking {
        assertFalse(pinManager.setPin("123")) // too short (< 4)
        assertFalse(pinManager.setPin("1234567")) // too long (> 6)
        assertFalse(pinManager.setPin("12ab")) // non-digits
        assertFalse(pinManager.setPin("")) // empty
        assertFalse(pinManager.isPinSet())
    }

    @Test
    fun `sets and verifies 4-digit PIN`() = runBlocking {
        assertTrue(pinManager.setPin("1234"))
        assertTrue(pinManager.isPinSet())
        assertEquals(4, pinManager.getPinLength())

        // Verification success
        val successResult = pinManager.verifyPin("1234")
        assertTrue(successResult is PinVerificationResult.Success)

        // Verification failure
        val failResult = pinManager.verifyPin("9999")
        assertTrue(failResult is PinVerificationResult.Incorrect)
        assertEquals(4, (failResult as PinVerificationResult.Incorrect).remainingAttempts)
    }

    @Test
    fun `sets and verifies 6-digit PIN`() = runBlocking {
        assertTrue(pinManager.setPin("654321"))
        assertTrue(pinManager.isPinSet())
        assertEquals(6, pinManager.getPinLength())

        val successResult = pinManager.verifyPin("654321")
        assertTrue(successResult is PinVerificationResult.Success)
    }

    @Test
    fun `locks out after 5 consecutive failed attempts`() = runBlocking {
        assertTrue(pinManager.setPin("1234"))

        for (i in 1..4) {
            val result = pinManager.verifyPin("0000")
            assertTrue(result is PinVerificationResult.Incorrect)
            assertEquals(5 - i, (result as PinVerificationResult.Incorrect).remainingAttempts)
        }

        // 5th attempt locks out
        val lockoutResult = pinManager.verifyPin("0000")
        assertTrue(lockoutResult is PinVerificationResult.LockedOut)
        val lockedOut = lockoutResult as PinVerificationResult.LockedOut
        assertTrue(lockedOut.remainingSeconds in 1..30)

        // While locked out, even the correct PIN is rejected
        val duringLockoutResult = pinManager.verifyPin("1234")
        assertTrue(duringLockoutResult is PinVerificationResult.LockedOut)
    }

    @Test
    fun `successful verification resets failed attempts counter`() = runBlocking {
        assertTrue(pinManager.setPin("1234"))

        // 3 failed attempts
        pinManager.verifyPin("0000")
        pinManager.verifyPin("0000")
        pinManager.verifyPin("0000")

        // 1 correct attempt
        val success = pinManager.verifyPin("1234")
        assertTrue(success is PinVerificationResult.Success)

        // Next failure should have 4 attempts remaining again (reset)
        val nextFail = pinManager.verifyPin("0000")
        assertTrue(nextFail is PinVerificationResult.Incorrect)
        assertEquals(4, (nextFail as PinVerificationResult.Incorrect).remainingAttempts)
    }

    @Test
    fun `clear PIN removes all security data`() = runBlocking {
        assertTrue(pinManager.setPin("1234"))
        assertTrue(pinManager.isPinSet())

        pinManager.clearPin()
        assertFalse(pinManager.isPinSet())
        assertTrue(pinManager.verifyPin("1234") is PinVerificationResult.NoPinSet)
    }
}
