package com.pennywiseai.tracker.billing.license

import com.pennywiseai.tracker.data.preferences.BillingPreferences
import com.pennywiseai.tracker.data.preferences.StoredLicense
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseManagerRemoveTest {

    private val stored = StoredLicense("TEST-KEY", instanceId = "inst", validatedAt = System.currentTimeMillis(), productName = null)
    private val license = MutableStateFlow<StoredLicense?>(stored)
    private val preferences = mockk<BillingPreferences>(relaxed = true) {
        every { storedLicense } returns license
        coEvery { setStoredLicense(any()) } answers { license.value = firstArg() }
    }
    private val client = mockk<LicenseClient>()

    @Test
    fun `a failed deactivate keeps the key on this phone`() = runTest {
        coEvery { client.deactivate(any(), any()) } returns false
        val manager = LicenseManager(client, preferences, backgroundScope)

        assertFalse(manager.remove())
        assertEquals(stored, license.value)
    }

    @Test
    fun `a deactivated key is forgotten`() = runTest {
        coEvery { client.deactivate(any(), any()) } returns true
        val manager = LicenseManager(client, preferences, backgroundScope)

        assertTrue(manager.remove())
        assertNull(license.value)
        coVerify { client.deactivate("TEST-KEY", "inst") }
    }
}
