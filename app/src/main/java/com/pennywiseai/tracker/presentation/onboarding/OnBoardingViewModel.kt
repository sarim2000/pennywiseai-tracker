package com.pennywiseai.tracker.presentation.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.manager.SmsScanManager
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.data.preferences.HomeSectionLayout
import com.pennywiseai.tracker.data.preferences.UserPreferences
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.security.AppAuthManager
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.ui.components.AvatarHelper
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.worker.OptimizedSmsReaderWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.util.Currency
import java.util.Locale
import javax.inject.Inject

/**
 * The currency of the first [countries] entry (ISO 3166 region, best guess first) that
 * resolves to a [supported] currency, else the app-wide default base currency.
 */
internal fun detectCurrency(countries: List<String?>, supported: Collection<String>): String =
    countries.firstNotNullOfOrNull { country ->
        // Blank/unknown regions throw; regions without a currency (e.g. AQ) return null.
        runCatching { Currency.getInstance(Locale.Builder().setRegion(country.orEmpty().uppercase()).build())?.currencyCode }
            .getOrNull()?.takeIf { it in supported }
    } ?: UserPreferences().baseCurrency

enum class OnBoardingStep {
    WELCOME,
    PERMISSIONS,
    SMS_SCAN,
    ACCOUNT_SETUP,
    HOME_CUSTOMIZATION
}

data class OnBoardingUiState(
    val currentStep: OnBoardingStep = OnBoardingStep.WELCOME,
    val userName: String = "",
    val selectedAvatarIndex: Int = 0,
    val profileImageUri: Uri? = null,
    val selectedBackgroundColor: Int = 0,
    val selectedCurrency: String = "INR",
    /** True once the user changes the pre-selected currency; a guess left as is stays overridable. */
    val currencyPicked: Boolean = false,
    val smsPermissionGranted: Boolean = false,
    val smsPermissionSkipped: Boolean = false,
    val emailSyncConfigured: Boolean = false,
    val notificationAccessGranted: Boolean = false,
    val isScanning: Boolean = false,
    val scanTotal: Int = 0,
    val scanProcessed: Int = 0,
    val scanParsed: Int = 0,
    val scanSaved: Int = 0,
    val scanTimeElapsed: Long = 0L,
    val scanEstimatedRemaining: Long = 0L,
    val scanCompleted: Boolean = false,
    val accounts: List<AccountBalanceEntity> = emptyList(),
    val selectedAccountKey: String? = null,
    val homeSectionLayout: List<Pair<HomeSection, Boolean>> = HomeSectionLayout.DEFAULT,
    val isCompleting: Boolean = false
) {
    val hasAnyTrackingEnabled: Boolean
        get() = smsPermissionGranted || emailSyncConfigured || notificationAccessGranted

    /** Only steps the user will actually visit given current permission & account state. */
    val visibleSteps: List<OnBoardingStep>
        get() = buildList {
            add(OnBoardingStep.WELCOME)
            add(OnBoardingStep.PERMISSIONS)
            if (smsPermissionGranted || emailSyncConfigured) add(OnBoardingStep.SMS_SCAN)
            if (accounts.isNotEmpty()) add(OnBoardingStep.ACCOUNT_SETUP)
            add(OnBoardingStep.HOME_CUSTOMIZATION)
        }
}

@HiltViewModel
class OnBoardingViewModel @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val smsScanManager: SmsScanManager,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val appAuthManager: AppAuthManager,
    private val emailPreferencesStore: EmailPreferencesStore,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    val currencies = CurrencyUtils.sortCurrencies(CurrencyUtils.getAllSupportedCurrencies())

    private val _uiState = MutableStateFlow(OnBoardingUiState(selectedCurrency = detectCurrency()))
    val uiState: StateFlow<OnBoardingUiState> = _uiState.asStateFlow()

    init {
        refreshDetectionStatuses()
        observeEmailSyncConfig()
    }

    val avatarDrawables = AvatarHelper.avatarDrawables

    val backgroundColors = listOf(
        0xFFDC8A78.toInt(), // Rosewater
        0xFFDD7878.toInt(), // Flamingo
        0xFFEA76CB.toInt(), // Pink
        0xFF8839EF.toInt(), // Mauve
        0xFFD20F39.toInt(), // Red
        0xFFFE640B.toInt(), // Peach
        0xFFDF8E1D.toInt(), // Yellow
        0xFF40A02B.toInt(), // Green
        0xFF179299.toInt(), // Teal
        0xFF04A5E5.toInt(), // Sky
        0xFF209FB5.toInt(), // Sapphire
        0xFF1E66F5.toInt(), // Blue
        0xFF7287FD.toInt(), // Lavender
        0xFF6C6F85.toInt(), // Subtext0
        0xFF8C8FA1.toInt(), // Overlay1
        0xFFACB0BE.toInt()  // Overlay2
    )

    fun updateUserName(name: String) {
        _uiState.update { it.copy(userName = name) }
    }

    fun selectAvatar(index: Int) {
        _uiState.update { it.copy(selectedAvatarIndex = index, profileImageUri = null) }
    }

    fun selectProfileImage(uri: Uri) {
        viewModelScope.launch {
            val savedUri = saveImageToInternalStorage(uri)
            _uiState.update { it.copy(profileImageUri = savedUri ?: uri, selectedAvatarIndex = -1) }
        }
    }

    private suspend fun saveImageToInternalStorage(sourceUri: Uri): Uri? = withContext(Dispatchers.IO) {
        try {
            val inputStream = context.contentResolver.openInputStream(sourceUri) ?: return@withContext null
            val file = File(context.filesDir, "profile_image.jpg")
            file.outputStream().use { output -> inputStream.use { input -> input.copyTo(output) } }
            file.toUri()
        } catch (_: Exception) {
            null
        }
    }

    fun selectBackgroundColor(colorIndex: Int) {
        _uiState.update { it.copy(selectedBackgroundColor = colorIndex) }
    }

    fun selectCurrency(currency: String) {
        _uiState.update { it.copy(selectedCurrency = currency, currencyPicked = true) }
    }

    /** Pre-selects the SIM country's currency, then the network country's, then the device locale's. */
    private fun detectCurrency(): String {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        return detectCurrency(
            countries = listOf(telephony?.simCountryIso, telephony?.networkCountryIso, Locale.getDefault().country),
            supported = currencies
        )
    }

    fun onSmsPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                smsPermissionGranted = granted,
                smsPermissionSkipped = !granted
            )
        }
    }

    fun refreshDetectionStatuses() {
        val smsGranted = runCatching {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_SMS
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val notifGranted = runCatching {
            NotificationManagerCompat
                .getEnabledListenerPackages(context)
                .contains(context.packageName)
        }.getOrDefault(false)
        _uiState.update {
            it.copy(
                smsPermissionGranted = smsGranted,
                notificationAccessGranted = notifGranted
            )
        }
    }

    private fun observeEmailSyncConfig() {
        combine(
            emailPreferencesStore.emailTrackingEnabledFlow,
            combine(emailPreferencesStore.connectionModeFlow, emailPreferencesStore.imapConfigFlow) { mode, imap ->
                mode != ConnectionMode.NONE || (imap.hasPassword && imap.email.isNotBlank())
            },
            emailPreferencesStore.syncStrategyFlow,
            emailPreferencesStore.bridgeConfigFlow
        ) { enabled, hasAccount, strategy, bridge ->
            enabled && (
                hasAccount ||
                    ((strategy == EmailSyncStrategy.EMAIL_BRIDGE || strategy == EmailSyncStrategy.NTFY_WAKEUP) &&
                        bridge.baseUrl.isNotBlank())
                )
        }.onEach { configured ->
            _uiState.update { it.copy(emailSyncConfigured = configured) }
            if (configured) {
                loadAccounts()
            }
        }.launchIn(viewModelScope)
    }

    fun skipSmsPermission() {
        _uiState.update { it.copy(smsPermissionSkipped = true) }
    }

    fun navigateToStep(step: OnBoardingStep) {
        _uiState.update { it.copy(currentStep = step) }
    }

    fun goToNextStep() {
        val state = _uiState.value
        val steps = state.visibleSteps
        val idx = steps.indexOf(state.currentStep)
        val nextStep = if (idx >= 0 && idx < steps.lastIndex) steps[idx + 1] else state.currentStep
        _uiState.update { it.copy(currentStep = nextStep) }
    }

    fun goToPreviousStep() {
        val state = _uiState.value
        val steps = state.visibleSteps
        val idx = steps.indexOf(state.currentStep)
        val previousStep = if (idx > 0) steps[idx - 1] else state.currentStep
        _uiState.update { it.copy(currentStep = previousStep) }
    }

    fun startSmsScanWithAuth(activity: FragmentActivity) {
        viewModelScope.launch {
            val state = _uiState.value
            if (!state.smsPermissionGranted && state.emailSyncConfigured) {
                performStartSmsScan()
                return@launch
            }
            if (userPreferencesRepository.getHasCompletedSmsScanAuth()) {
                performStartSmsScan()
            } else {
                appAuthManager.authenticate(
                    activity = activity,
                    title = activity.getString(R.string.sms_scan_auth_title),
                    subtitle = activity.getString(R.string.sms_scan_auth_subtitle),
                    onSuccess = {
                        viewModelScope.launch {
                            userPreferencesRepository.setHasCompletedSmsScanAuth(true)
                            performStartSmsScan()
                        }
                    },
                    onNoScreenLock = {
                        viewModelScope.launch {
                            userPreferencesRepository.setHasCompletedSmsScanAuth(true)
                            performStartSmsScan()
                        }
                    }
                )
            }
        }
    }

    fun startSmsScan() {
        viewModelScope.launch {
            val state = _uiState.value
            if (!state.smsPermissionGranted && state.emailSyncConfigured) {
                performStartSmsScan()
                return@launch
            }
            if (!userPreferencesRepository.getHasCompletedSmsScanAuth()) {
                return@launch
            }
            performStartSmsScan()
        }
    }

    private fun performStartSmsScan() {
        val state = _uiState.value
        val runSms = state.smsPermissionGranted
        val runEmail = state.emailSyncConfigured
        if (!runSms && !runEmail) return

        if (runSms) {
            smsScanManager.startSmsLoggingScan()
        }
        val workManager = runCatching { WorkManager.getInstance(context) }.getOrNull()
        if (runEmail && workManager != null) {
            val emailReq = OneTimeWorkRequestBuilder<com.pennywiseai.tracker.email.sync.EmailRescanWorker>()
                .setInputData(workDataOf(com.pennywiseai.tracker.email.sync.EmailRescanWorker.KEY_MODE to com.pennywiseai.tracker.email.sync.EmailRescanWorker.MODE_FORCE_RESYNC))
                .addTag(com.pennywiseai.tracker.email.sync.EmailRescanWorker.WORK_NAME)
                .build()
            workManager.enqueueUniqueWork(
                com.pennywiseai.tracker.email.sync.EmailRescanWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                emailReq
            )
        }
        _uiState.update { it.copy(isScanning = true, scanCompleted = false, scanTotal = 0, scanProcessed = 0, scanParsed = 0, scanSaved = 0) }
        if (workManager != null) {
            observeCombinedScanProgress(workManager, watchSms = runSms, watchEmail = runEmail)
        }
    }

    private fun observeCombinedScanProgress(
        workManager: WorkManager,
        watchSms: Boolean,
        watchEmail: Boolean
    ) {
        viewModelScope.launch {
            val smsFlow = if (watchSms) {
                workManager.getWorkInfosForUniqueWorkLiveData(OptimizedSmsReaderWorker.WORK_NAME).asFlow()
            } else {
                kotlinx.coroutines.flow.flowOf(emptyList())
            }
            val emailFlow = if (watchEmail) {
                workManager.getWorkInfosForUniqueWorkLiveData(com.pennywiseai.tracker.email.sync.EmailRescanWorker.WORK_NAME).asFlow()
            } else {
                kotlinx.coroutines.flow.flowOf(emptyList())
            }

            combine(smsFlow, emailFlow) { smsInfos, emailInfos ->
                smsInfos.firstOrNull() to emailInfos.firstOrNull()
            }.collect { (smsWork, emailWork) ->
                var total = 0
                var processed = 0
                var parsed = 0
                var saved = 0
                var elapsed = 0L
                var remaining = 0L
                var anyActive = false
                var allFinished = true

                listOfNotNull(
                    smsWork.takeIf { watchSms },
                    emailWork.takeIf { watchEmail }
                ).forEach { info ->
                    val data = if (info.state == WorkInfo.State.SUCCEEDED) info.outputData else info.progress
                    total += data.getInt(OptimizedSmsReaderWorker.PROGRESS_TOTAL, 0)
                    processed += data.getInt(OptimizedSmsReaderWorker.PROGRESS_PROCESSED, 0)
                    parsed += data.getInt(OptimizedSmsReaderWorker.PROGRESS_PARSED, 0)
                    saved += data.getInt(OptimizedSmsReaderWorker.PROGRESS_SAVED, 0)
                    elapsed = maxOf(elapsed, data.getLong(OptimizedSmsReaderWorker.PROGRESS_TIME_ELAPSED, 0L))
                    remaining = maxOf(remaining, data.getLong(OptimizedSmsReaderWorker.PROGRESS_ESTIMATED_TIME_REMAINING, 0L))

                    when (info.state) {
                        WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                            anyActive = true
                            allFinished = false
                        }
                        else -> Unit
                    }
                }

                if ((watchSms && smsWork == null) || (watchEmail && emailWork == null)) {
                    allFinished = false
                }

                if (anyActive || !allFinished) {
                    _uiState.update { state ->
                        state.copy(
                            isScanning = true,
                            scanTotal = maxOf(state.scanTotal, total),
                            scanProcessed = maxOf(state.scanProcessed, processed),
                            scanParsed = maxOf(state.scanParsed, parsed),
                            scanSaved = maxOf(state.scanSaved, saved),
                            scanTimeElapsed = elapsed,
                            scanEstimatedRemaining = remaining
                        )
                    }
                } else {
                    _uiState.update { state ->
                        state.copy(
                            isScanning = false,
                            scanCompleted = true,
                            scanTotal = if (total > 0) total else state.scanTotal,
                            scanProcessed = if (processed > 0) processed else state.scanProcessed,
                            scanParsed = if (parsed > 0) parsed else state.scanParsed,
                            scanSaved = if (saved > 0) saved else state.scanSaved
                        )
                    }
                    loadAccounts()
                }
            }
        }
    }

    fun loadAccounts() {
        viewModelScope.launch {
            val accounts = accountBalanceRepository.getAllLatestBalances().first()
                .filter { !it.isLiability && it.balance != BigDecimal.ZERO }
            _uiState.update { state ->
                state.copy(
                    accounts = accounts,
                    selectedAccountKey = if (accounts.size == 1) {
                        "${accounts[0].bankName}_${accounts[0].accountLast4}"
                    } else {
                        state.selectedAccountKey
                    }
                )
            }
        }
    }

    fun selectAccount(accountKey: String) {
        _uiState.update { it.copy(selectedAccountKey = accountKey) }
    }

    fun moveHomeSection(section: HomeSection, delta: Int) {
        _uiState.update { state ->
            state.copy(homeSectionLayout = HomeSectionLayout.move(state.homeSectionLayout, section, delta))
        }
    }

    fun setHomeSectionVisible(section: HomeSection, visible: Boolean) {
        _uiState.update { state ->
            state.copy(homeSectionLayout = HomeSectionLayout.setVisible(state.homeSectionLayout, section, visible))
        }
    }

    fun completeOnboarding(onComplete: () -> Unit) {
        _uiState.update { it.copy(isCompleting = true) }
        viewModelScope.launch {
            val state = _uiState.value
            userPreferencesRepository.updateHomeSectionLayout { state.homeSectionLayout }
            if (state.selectedAccountKey != null) {
                userPreferencesRepository.updateMainAccountKey(state.selectedAccountKey)
            }
            if (state.currencyPicked) {
                // An explicit pick: the main account doesn't override it.
                userPreferencesRepository.updateBaseCurrency(state.selectedCurrency)
            } else {
                // The pre-selection is a SIM/locale guess; the main account's currency is
                // real data. SMS-tracked accounts fall back to the bank parser's currency
                // (their stored value may be the INR default even for a non-INR bank).
                val mainAccount = state.accounts.firstOrNull {
                    "${it.bankName}_${it.accountLast4}" == state.selectedAccountKey
                }
                val currency = mainAccount?.let {
                    CurrencyFormatter.resolveAccountCurrency(
                        sourceType = it.sourceType,
                        storedCurrency = it.currency,
                        bankName = it.bankName
                    )
                } ?: state.selectedCurrency
                // Won't override a currency the user explicitly picked in Settings.
                userPreferencesRepository.applyMainAccountCurrency(currency)
            }
            // A widget added before onboarding finished holds the ₹ default.
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
            userPreferencesRepository.updateHasCompletedOnboarding(true)
            _uiState.update { it.copy(isCompleting = false) }
            onComplete()
        }
    }

}

/**
 * The state once the scan has finished. Reads the worker's output, falling back
 * to the last counts seen while it ran — `progress` is already empty by then, so
 * falling back to 0 would report "No transactions found" after a full import.
 */
internal fun OnBoardingUiState.completedWith(out: Data): OnBoardingUiState = copy(
    isScanning = false,
    scanCompleted = true,
    scanTotal = out.getInt(OptimizedSmsReaderWorker.PROGRESS_TOTAL, scanTotal),
    scanProcessed = out.getInt(OptimizedSmsReaderWorker.PROGRESS_PROCESSED, scanProcessed),
    scanParsed = out.getInt(OptimizedSmsReaderWorker.PROGRESS_PARSED, scanParsed),
    scanSaved = out.getInt(OptimizedSmsReaderWorker.PROGRESS_SAVED, scanSaved)
)
