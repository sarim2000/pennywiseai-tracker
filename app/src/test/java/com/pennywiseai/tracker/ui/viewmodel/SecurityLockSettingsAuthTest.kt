package com.pennywiseai.tracker.ui.viewmodel

import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AppLockRepository
import com.pennywiseai.tracker.domain.security.AppAuthManager
import com.pennywiseai.tracker.domain.security.BiometricAuthManager
import com.pennywiseai.tracker.domain.security.BiometricCapability
import com.pennywiseai.tracker.presentation.applock.AppLockViewModel
import com.pennywiseai.tracker.presentation.settings.SettingsViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SecurityLockSettingsAuthTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val appLockRepository = mockk<AppLockRepository>(relaxed = true)
    private val biometricAuthManager = mockk<BiometricAuthManager>(relaxed = true)
    private val appAuthManager = mockk<AppAuthManager>(relaxed = true)
    private val userPreferencesRepository = mockk<UserPreferencesRepository>(relaxed = true)
    private val mockActivity = mockk<FragmentActivity>(relaxed = true)

    private lateinit var appLockViewModel: AppLockViewModel
    private lateinit var settingsViewModel: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)

        every { appLockRepository.isAppLockEnabled } returns flowOf(true)
        every { appLockRepository.timeoutMinutes } returns flowOf(0)
        every { appLockRepository.shouldLockAppFlow() } returns flowOf(false)
        every { appLockRepository.unlockedOnScreen } returns flowOf(false)
        every { appAuthManager.authMethodFlow } returns flowOf(com.pennywiseai.tracker.domain.security.AuthMethod.CUSTOM_PIN)
        every { appAuthManager.isCustomPinSet() } returns true
        every { appAuthManager.getCustomPinLength() } returns 4
        every { biometricAuthManager.canAuthenticate() } returns BiometricCapability.Available
        every { mockActivity.getString(any()) } returns "Test Prompt"

        appLockViewModel = AppLockViewModel(
            appLockRepository = appLockRepository,
            biometricAuthManager = biometricAuthManager,
            appAuthManager = appAuthManager
        )

        every { mockActivity.getExternalFilesDir(any()) } returns java.io.File(System.getProperty("java.io.tmpdir") ?: ".")
        val modelRepo = com.pennywiseai.tracker.data.repository.ModelRepository(mockActivity, mockk(relaxed = true))
        settingsViewModel = SettingsViewModel(
            context = mockActivity,
            modelRepository = modelRepo,
            userPreferencesRepository = userPreferencesRepository,
            unrecognizedSmsRepository = mockk(relaxed = true),
            transactionRepository = mockk(relaxed = true),
            deleteAllTransactionsUseCase = mockk(relaxed = true),
            deleteAllDataUseCase = mockk(relaxed = true),
            accountBalanceRepository = mockk(relaxed = true),
            backupExporter = mockk(relaxed = true),
            backupImporter = mockk(relaxed = true),
            importCsvUseCase = mockk(relaxed = true),
            folderBackupWriter = mockk(relaxed = true),
            scheduledFolderBackupScheduler = mockk(relaxed = true),
            contactsResolver = mockk(relaxed = true),
            modelDownloader = mockk(relaxed = true),
            budgetGroupRepository = mockk(relaxed = true),
            currencyConversionService = mockk(relaxed = true),
            googleDriveOAuthManager = mockk(relaxed = true),
            googleDriveApiClient = mockk(relaxed = true),
            entitlementGate = mockk(relaxed = true),
            demoModeManager = mockk(relaxed = true),
            appAuthManager = appAuthManager
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `disableAppLockWithAuth uses biometricAuthManager and disables lock and clears PIN on success`() {
        val successSlot = slot<() -> Unit>()
        every {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = capture(successSlot),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        } answers {
            successSlot.captured.invoke()
        }

        appLockViewModel.disableAppLockWithAuth(mockActivity)

        // Verifies system lock (biometricAuthManager) was used
        verify(exactly = 1) {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
        // Verifies app lock was set to disabled and custom PIN cleared
        coVerify(exactly = 1) { appLockRepository.setAppLockEnabled(false) }
        verify(exactly = 1) { appAuthManager.clearCustomPin() }
    }

    @Test
    fun `disableAppLockWithAuth does not disable lock when cancelled or failed`() {
        val cancelSlot = slot<() -> Unit>()
        every {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = capture(cancelSlot),
                onNoScreenLock = any()
            )
        } answers {
            cancelSlot.captured.invoke()
        }

        appLockViewModel.disableAppLockWithAuth(mockActivity)

        // setAppLockEnabled(false) should NEVER be called on cancel
        coVerify(exactly = 0) { appLockRepository.setAppLockEnabled(false) }
        verify(exactly = 0) { appAuthManager.clearCustomPin() }
    }

    @Test
    fun `authenticateForDataDeletion prompts biometric directly when custom PIN is not required`() {
        var callbackExecuted = false
        val bioSuccessSlot = slot<() -> Unit>()
        every {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = capture(bioSuccessSlot),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        } answers {
            bioSuccessSlot.captured.invoke()
        }

        appLockViewModel.authenticateForDataDeletion(
            activity = mockActivity,
            isIncomeHiddenByDefault = false,
            onSuccess = { callbackExecuted = true }
        )

        verify(exactly = 0) { appAuthManager.requestPinPrompt(any(), any(), any(), any()) }
        verify(exactly = 1) {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
        assert(callbackExecuted)
    }

    @Test
    fun `authenticateForDataDeletion prompts custom PIN then biometric when app locked with PIN and income hidden`() {
        var callbackExecuted = false
        val pinSuccessSlot = slot<() -> Unit>()
        val bioSuccessSlot = slot<() -> Unit>()

        every {
            appAuthManager.requestPinPrompt(
                title = any(),
                subtitle = any(),
                onSuccess = capture(pinSuccessSlot),
                onCancel = any()
            )
        } answers {
            pinSuccessSlot.captured.invoke()
        }

        every {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = capture(bioSuccessSlot),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        } answers {
            bioSuccessSlot.captured.invoke()
        }

        appLockViewModel.authenticateForDataDeletion(
            activity = mockActivity,
            isIncomeHiddenByDefault = true,
            onSuccess = { callbackExecuted = true }
        )

        verify(exactly = 1) { appAuthManager.requestPinPrompt(any(), any(), any(), any()) }
        verify(exactly = 1) {
            biometricAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
        assert(callbackExecuted)
    }

    @Test
    fun `disableIncomeLockWithAuth uses appAuthManager currently set unlock method`() {
        val successSlot = slot<() -> Unit>()
        every {
            appAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = capture(successSlot),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        } answers {
            successSlot.captured.invoke()
        }

        settingsViewModel.disableIncomeLockWithAuth(mockActivity)

        // Verifies appAuthManager was called
        verify(exactly = 1) {
            appAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
        // Verifies income lock preference was updated to false
        coVerify(exactly = 1) { userPreferencesRepository.setIncomeHiddenByDefault(false) }
    }

    @Test
    fun `disableIncomeLockWithAuth keeps income lock enabled when cancelled`() {
        val cancelSlot = slot<() -> Unit>()
        every {
            appAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = capture(cancelSlot),
                onNoScreenLock = any()
            )
        } answers {
            cancelSlot.captured.invoke()
        }

        settingsViewModel.disableIncomeLockWithAuth(mockActivity)

        // setIncomeHiddenByDefault(false) should NEVER be called on cancel
        coVerify(exactly = 0) { userPreferencesRepository.setIncomeHiddenByDefault(false) }
    }
}
