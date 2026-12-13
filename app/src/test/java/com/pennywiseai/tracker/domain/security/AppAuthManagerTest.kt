package com.pennywiseai.tracker.domain.security

import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.utils.AmountPrivacy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

class AppAuthManagerTest {

    private val biometricAuthManager = mockk<BiometricAuthManager>(relaxed = true)
    private val customPinSecurityManager = mockk<CustomPinSecurityManager>(relaxed = true)
    private val userPreferencesRepository = mockk<UserPreferencesRepository>(relaxed = true)
    private val activity = mockk<FragmentActivity>(relaxed = true)

    private lateinit var appAuthManager: AppAuthManager

    @Before
    fun setup() {
        every { activity.runOnUiThread(any()) } answers {
            val runnable = firstArg<Runnable>()
            runnable.run()
        }
        every { customPinSecurityManager.isPinSet() } returns true
        appAuthManager = AppAuthManager(biometricAuthManager, customPinSecurityManager, userPreferencesRepository)
        appAuthManager.scope = CoroutineScope(Dispatchers.Unconfined)
        AmountPrivacy.incomeUnlocked = false
        AmountPrivacy.hidden = false
    }

    @After
    fun tearDown() {
        AmountPrivacy.incomeUnlocked = false
        AmountPrivacy.hidden = false
    }

    @Test
    fun `authenticate uses biometrics when Lock Sensitive Data is disabled even if Custom PIN is set`() = runTest {
        every { userPreferencesRepository.authMethod } returns flowOf(AuthMethod.CUSTOM_PIN.name)
        every { userPreferencesRepository.isIncomeHiddenByDefault } returns flowOf(false)

        appAuthManager.authenticate(
            activity = activity,
            title = "Exit Demo Mode",
            subtitle = "Authenticate to return to your real data",
            onSuccess = {}
        )

        // Must NOT request custom PIN prompt
        assert(appAuthManager.pinPromptRequest.value == null)
        // Must delegate to biometricAuthManager
        verify(timeout = 1000, exactly = 1) {
            biometricAuthManager.authenticate(
                activity = activity,
                title = "Exit Demo Mode",
                subtitle = "Authenticate to return to your real data",
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
    }

    @Test
    fun `authenticate uses custom PIN when Lock Sensitive Data is enabled and sensitive data is locked`() = runTest {
        every { userPreferencesRepository.authMethod } returns flowOf(AuthMethod.CUSTOM_PIN.name)
        every { userPreferencesRepository.isIncomeHiddenByDefault } returns flowOf(true)
        AmountPrivacy.incomeUnlocked = false

        appAuthManager.authenticate(
            activity = activity,
            title = "Unlock Sensitive Data",
            subtitle = "Enter PIN",
            onSuccess = {}
        )

        // Must request custom PIN prompt
        val prompt = appAuthManager.pinPromptRequest.value
        assert(prompt != null)
        assert(prompt?.title == "Unlock Sensitive Data")
        verify(exactly = 0) {
            biometricAuthManager.authenticate(any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `authenticate uses biometrics when sensitive data is already unlocked in session`() = runTest {
        every { userPreferencesRepository.authMethod } returns flowOf(AuthMethod.CUSTOM_PIN.name)
        every { userPreferencesRepository.isIncomeHiddenByDefault } returns flowOf(true)
        // Sensitive data is already unlocked in this session
        AmountPrivacy.incomeUnlocked = true
        AmountPrivacy.hidden = false

        appAuthManager.authenticate(
            activity = activity,
            title = "Exit Demo Mode",
            subtitle = "Authenticate to return to your real data",
            onSuccess = {}
        )

        // Must NOT request custom PIN prompt
        assert(appAuthManager.pinPromptRequest.value == null)
        // Must delegate to biometrics
        verify(timeout = 1000, exactly = 1) {
            biometricAuthManager.authenticate(
                activity = activity,
                title = "Exit Demo Mode",
                subtitle = "Authenticate to return to your real data",
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
    }
}
