package com.pennywiseai.tracker.presentation.onboarding

import android.content.Context
import android.net.Uri
import android.telephony.TelephonyManager
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.backup.BackupImporter
import com.pennywiseai.tracker.data.backup.ImportResult
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.widget.WidgetRefresher
import com.pennywiseai.tracker.worker.DailySummaryWorker
import com.pennywiseai.tracker.worker.WeeklySummaryWorker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A restore on the first step finishes onboarding without Finish's writes, which would
 * overwrite the restored name, avatar and base currency with onboarding defaults.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingRestoreTest {
    private val prefs = mockk<UserPreferencesRepository>(relaxed = true)
    private val importer = mockk<BackupImporter>(relaxed = true)
    private val context = mockk<Context>(relaxed = true) {
        every { getSystemService(TelephonyManager::class.java) } returns null
    }
    private val uri = mockk<Uri>()

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { prefs.getOnboardingProgress() } returns null
        every { prefs.dailySummaryEnabled } returns flowOf(false)
        every { prefs.weeklySummaryEnabled } returns flowOf(true)
        // WorkManager isn't there on the JVM; what matters is that they're asked to run.
        mockkObject(DailySummaryWorker.Companion, WeeklySummaryWorker.Companion, WidgetRefresher)
        every { DailySummaryWorker.sync(any(), any()) } just runs
        every { WeeklySummaryWorker.sync(any(), any()) } just runs
        every { WidgetRefresher.refreshTransactionWidgets(any()) } just runs
    }

    @After fun tearDown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun viewModel() = OnBoardingViewModel(prefs, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), importer, context)

    @Test
    fun `a restored backup completes onboarding without the Finish writes`() {
        coEvery { importer.importBackup(uri, any(), null) } returns ImportResult.Success(10, 2, 0)
        val vm = viewModel()

        vm.restoreBackup(uri)

        assertTrue(vm.uiState.value.restored)
        coVerify { WeeklySummaryWorker.sync(context, true) }
        coVerify { WidgetRefresher.refreshTransactionWidgets(context) }
        coVerify { prefs.updateHasCompletedOnboarding(true, true) }
        coVerify(exactly = 0) { prefs.updateUserName(any()) }
        coVerify(exactly = 0) { prefs.updateProfileImageUri(any()) }
        coVerify(exactly = 0) { prefs.updateProfileBackgroundColor(any()) }
        coVerify(exactly = 0) { prefs.updateBaseCurrency(any()) }
        coVerify(exactly = 0) { prefs.applyMainAccountCurrency(any()) }
        coVerify(exactly = 0) { prefs.updateMainAccountKey(any()) }
    }

    @Test
    fun `a failed restore stays on the step with a plain message`() {
        coEvery { importer.importBackup(uri, any(), null) } returns ImportResult.Error("Unexpected JSON token at offset 0")
        val vm = viewModel()

        vm.restoreBackup(uri)

        val state = vm.uiState.value
        assertFalse(state.restored)
        assertFalse(state.isRestoring)
        assertEquals(R.string.onboarding_restore_failed, state.restoreError)
        coVerify(exactly = 0) { prefs.updateHasCompletedOnboarding(any(), any()) }
    }

    @Test
    fun `an encrypted backup asks for its passphrase and completes nothing yet`() {
        coEvery { importer.importBackup(uri, any(), null) } returns ImportResult.PassphraseRequired
        val vm = viewModel()

        vm.restoreBackup(uri)

        assertEquals(uri, vm.uiState.value.restorePassphrasePrompt?.uri)
        coVerify(exactly = 0) { prefs.updateHasCompletedOnboarding(any(), any()) }
    }
}
