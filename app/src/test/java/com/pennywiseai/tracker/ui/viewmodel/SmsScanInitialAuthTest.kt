package com.pennywiseai.tracker.ui.viewmodel

import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.data.manager.SmsScanManager
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.security.AppAuthManager
import com.pennywiseai.tracker.presentation.onboarding.OnBoardingViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SmsScanInitialAuthTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val userPreferencesRepository = mockk<UserPreferencesRepository>(relaxed = true)
    private val smsScanManager = mockk<SmsScanManager>(relaxed = true)
    private val appAuthManager = mockk<AppAuthManager>(relaxed = true)
    private val mockActivity = mockk<FragmentActivity>(relaxed = true)

    private lateinit var onboardingViewModel: OnBoardingViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { mockActivity.getString(any()) } returns "Test Auth Prompt"
        every { mockActivity.getSystemService(android.telephony.TelephonyManager::class.java) } returns null

        onboardingViewModel = OnBoardingViewModel(
            userPreferencesRepository = userPreferencesRepository,
            smsScanManager = smsScanManager,
            accountBalanceRepository = mockk(relaxed = true),
            appAuthManager = appAuthManager,
            emailPreferencesStore = mockk(relaxed = true),
            context = mockActivity
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `startSmsScanWithAuth prompts for auth when initial auth not completed`() {
        coEvery { userPreferencesRepository.getHasCompletedSmsScanAuth() } returns false

        onboardingViewModel.startSmsScanWithAuth(mockActivity)

        verify(exactly = 1) {
            appAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                onSuccess = any(),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        }
        verify(exactly = 0) { smsScanManager.startSmsLoggingScan() }
    }

    @Test
    fun `startSmsScanWithAuth sets flag and starts scan on auth success`() {
        coEvery { userPreferencesRepository.getHasCompletedSmsScanAuth() } returns false

        val onSuccessSlot = slot<() -> Unit>()
        every {
            appAuthManager.authenticate(
                activity = mockActivity,
                title = any(),
                subtitle = any(),
                description = any(),
                onSuccess = capture(onSuccessSlot),
                onError = any(),
                onFailed = any(),
                onCancel = any(),
                onNoScreenLock = any()
            )
        } answers {
            onSuccessSlot.captured.invoke()
        }

        onboardingViewModel.startSmsScanWithAuth(mockActivity)

        coVerify(exactly = 1) { userPreferencesRepository.setHasCompletedSmsScanAuth(true) }
        verify(exactly = 1) { smsScanManager.startSmsLoggingScan() }
    }

    @Test
    fun `startSmsScanWithAuth skips prompt when initial auth already completed`() {
        coEvery { userPreferencesRepository.getHasCompletedSmsScanAuth() } returns true

        onboardingViewModel.startSmsScanWithAuth(mockActivity)

        verify(exactly = 0) { appAuthManager.authenticate(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { smsScanManager.startSmsLoggingScan() }
    }

    @Test
    fun `startSmsScan does not start scan when initial auth not completed`() {
        coEvery { userPreferencesRepository.getHasCompletedSmsScanAuth() } returns false

        onboardingViewModel.startSmsScan()

        verify(exactly = 0) { smsScanManager.startSmsLoggingScan() }
    }

    @Test
    fun `onboarding shows shared scan step when only email sync is configured`() {
        val emailOnlyState = com.pennywiseai.tracker.presentation.onboarding.OnBoardingUiState(
            smsPermissionGranted = false,
            emailSyncConfigured = true
        )
        org.junit.Assert.assertTrue(
            com.pennywiseai.tracker.presentation.onboarding.OnBoardingStep.SMS_SCAN in emailOnlyState.visibleSteps
        )

        val notificationsOnlyState = com.pennywiseai.tracker.presentation.onboarding.OnBoardingUiState(
            smsPermissionGranted = false,
            emailSyncConfigured = false,
            notificationAccessGranted = true
        )
        org.junit.Assert.assertFalse(
            com.pennywiseai.tracker.presentation.onboarding.OnBoardingStep.SMS_SCAN in notificationsOnlyState.visibleSteps
        )
    }
}
