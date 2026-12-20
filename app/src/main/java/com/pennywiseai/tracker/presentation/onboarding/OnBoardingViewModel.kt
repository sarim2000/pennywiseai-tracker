package com.pennywiseai.tracker.presentation.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.backup.BackupImporter
import com.pennywiseai.tracker.data.backup.ImportResult
import com.pennywiseai.tracker.data.backup.ImportStrategy
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.preferences.OnboardingProgress
import com.pennywiseai.tracker.data.preferences.UserPreferences
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.presentation.settings.BackupPassphrasePrompt
import com.pennywiseai.tracker.ui.components.AvatarHelper
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.ProfilePhotos
import com.pennywiseai.tracker.worker.OptimizedSmsReaderWorker
import com.pennywiseai.tracker.worker.SmsScanManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
        runCatching { Currency.getInstance(Locale("", country.orEmpty().uppercase()))?.currencyCode }
            .getOrNull()?.takeIf { it in supported }
    } ?: UserPreferences().baseCurrency

enum class OnBoardingStep {
    WELCOME,
    PROFILE,
    PERMISSIONS,
    BACKGROUND_ACCESS,
    SMS_SCAN,
    ACCOUNT_SETUP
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
    val isScanning: Boolean = false,
    val scanTotal: Int = 0,
    val scanProcessed: Int = 0,
    val scanParsed: Int = 0,
    val scanSaved: Int = 0,
    val scanEstimatedRemaining: Long = 0L,
    val scanCompleted: Boolean = false,
    /** The scan stopped with an error; the step offers a retry instead of a result. */
    val scanFailed: Boolean = false,
    val accounts: List<AccountBalanceEntity> = emptyList(),
    val selectedAccountKey: String? = null,
    val isCompleting: Boolean = false,
    /** A backup picked on the first step is being restored. */
    val isRestoring: Boolean = false,
    /** Why the last restore failed, in plain words; the file can be picked again. */
    @param:StringRes val restoreError: Int? = null,
    val restorePassphrasePrompt: BackupPassphrasePrompt? = null,
    /** The restore landed and onboarding is marked complete: go to Home. */
    val restored: Boolean = false
) {
    /** Back (the on-screen arrow and system Back) returns a step; on the first step it leaves the app. */
    val canGoBack: Boolean get() = currentStep != OnBoardingStep.WELCOME && !isScanning
}

@HiltViewModel
class OnBoardingViewModel @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val smsScanManager: SmsScanManager,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val transactionRepository: TransactionRepository,
    private val backupImporter: BackupImporter,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    val currencies = CurrencyUtils.sortCurrencies(CurrencyUtils.getAllSupportedCurrencies())

    private val _uiState = MutableStateFlow(OnBoardingUiState(selectedCurrency = detectCurrency()))
    val uiState: StateFlow<OnBoardingUiState> = _uiState.asStateFlow()

    init {
        resumeOnboarding()
    }

    /**
     * A kill mid-onboarding (e.g. Back during the scan) reopens at the step it was on with the
     * name kept. The scan is a WorkManager job, so from the scan step on we re-attach to it.
     */
    private fun resumeOnboarding() {
        viewModelScope.launch {
            val progress = userPreferencesRepository.getOnboardingProgress() ?: return@launch
            val smsGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
                PackageManager.PERMISSION_GRANTED
            val step = resumeStep(progress.step, smsGranted)
            _uiState.update { it.restoredFrom(progress, step, smsGranted, AvatarHelper.backgroundColors) }
            if (step >= OnBoardingStep.SMS_SCAN) {
                observeScanProgress()
                if (smsGranted) {
                    // A scan killed with the app is rescheduled: it is still running, not done.
                    val pending = WorkManager.getInstance(context)
                        .getWorkInfosForUniqueWorkFlow(OptimizedSmsReaderWorker.WORK_NAME)
                        .first().any { !it.state.isFinished }
                    // A pending job is shown as scanning by the observer (ENQUEUED below), so
                    // this snapshot never writes over a state the observer already finished.
                    if (!pending) applyStoredTransactions()
                }
                loadAccounts()
            }
        }
    }

    /** Persists the step and name; the name is only written on step changes, not per keystroke. */
    private fun saveProgress() {
        val state = _uiState.value
        viewModelScope.launch {
            userPreferencesRepository.saveOnboardingProgress(state.toProgress(AvatarHelper.backgroundColors))
        }
    }

    /** What is already stored counts as found, even when this run's scan added nothing new. */
    private suspend fun applyStoredTransactions() {
        val stored = transactionRepository.observeActiveTransactionCount().first()
        _uiState.update { it.withStoredTransactions(stored) }
    }

    val avatarDrawables = AvatarHelper.avatarDrawables

    val backgroundColors = AvatarHelper.backgroundColors

    fun updateUserName(name: String) {
        _uiState.update { it.copy(userName = name) }
    }

    fun selectAvatar(index: Int) {
        _uiState.update { it.copy(selectedAvatarIndex = index, profileImageUri = null) }
    }

    fun selectProfileImage(uri: Uri) {
        viewModelScope.launch {
            // A photo that can't be used keeps the previous pick; the import says why.
            val savedUri = ProfilePhotos.import(context, uri) ?: return@launch
            _uiState.update { it.copy(profileImageUri = savedUri.toUri(), selectedAvatarIndex = -1) }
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
            it.copy(smsPermissionGranted = granted)
        }
        // Granted from the dialog or app settings: move on rather than wait for Continue.
        if (granted && _uiState.value.currentStep == OnBoardingStep.PERMISSIONS) goToNextStep()
    }

    fun goToNextStep() {
        val currentStep = _uiState.value.currentStep
        val nextStep = when (currentStep) {
            OnBoardingStep.WELCOME -> OnBoardingStep.PROFILE
            OnBoardingStep.PROFILE -> OnBoardingStep.PERMISSIONS
            OnBoardingStep.PERMISSIONS -> {
                if (_uiState.value.smsPermissionGranted) {
                    OnBoardingStep.BACKGROUND_ACCESS
                } else {
                    // Skip the SMS-only steps if permissions not granted
                    OnBoardingStep.ACCOUNT_SETUP
                }
            }
            OnBoardingStep.BACKGROUND_ACCESS -> OnBoardingStep.SMS_SCAN
            OnBoardingStep.SMS_SCAN -> OnBoardingStep.ACCOUNT_SETUP
            OnBoardingStep.ACCOUNT_SETUP -> OnBoardingStep.ACCOUNT_SETUP // Already last
        }
        _uiState.update { it.copy(currentStep = nextStep) }
        saveProgress()
    }

    fun goToPreviousStep() {
        val currentStep = _uiState.value.currentStep
        val previousStep = when (currentStep) {
            OnBoardingStep.WELCOME -> OnBoardingStep.WELCOME
            OnBoardingStep.PROFILE -> OnBoardingStep.WELCOME
            OnBoardingStep.PERMISSIONS -> OnBoardingStep.PROFILE
            OnBoardingStep.BACKGROUND_ACCESS -> OnBoardingStep.PERMISSIONS
            OnBoardingStep.SMS_SCAN -> OnBoardingStep.BACKGROUND_ACCESS
            OnBoardingStep.ACCOUNT_SETUP -> {
                if (_uiState.value.smsPermissionGranted) {
                    OnBoardingStep.SMS_SCAN
                } else {
                    OnBoardingStep.PERMISSIONS
                }
            }
        }
        _uiState.update { it.copy(currentStep = previousStep) }
        saveProgress()
    }

    fun startSmsScan() {
        smsScanManager.startSmsLoggingScan()
        _uiState.update { it.copy(isScanning = true, scanCompleted = false, scanFailed = false) }
        observeScanProgress()
    }

    private fun observeScanProgress() {
        val workManager = WorkManager.getInstance(context)
        viewModelScope.launch {
            workManager.getWorkInfosForUniqueWorkLiveData(OptimizedSmsReaderWorker.WORK_NAME)
                .asFlow()
                .collect { workInfos ->
                    val workInfo = workInfos.firstOrNull() ?: return@collect

                    val progress = workInfo.progress
                    val total = progress.getInt(OptimizedSmsReaderWorker.PROGRESS_TOTAL, 0)
                    val processed = progress.getInt(OptimizedSmsReaderWorker.PROGRESS_PROCESSED, 0)
                    val parsed = progress.getInt(OptimizedSmsReaderWorker.PROGRESS_PARSED, 0)
                    val saved = progress.getInt(OptimizedSmsReaderWorker.PROGRESS_SAVED, 0)
                    val remaining = progress.getLong(OptimizedSmsReaderWorker.PROGRESS_ESTIMATED_TIME_REMAINING, 0L)

                    when (workInfo.state) {
                        WorkInfo.State.RUNNING -> {
                            _uiState.update {
                                it.copy(
                                    isScanning = true,
                                    scanFailed = false,
                                    scanTotal = total,
                                    scanProcessed = processed,
                                    scanParsed = parsed,
                                    scanSaved = saved,
                                    scanEstimatedRemaining = remaining
                                )
                            }
                        }
                        WorkInfo.State.SUCCEEDED -> {
                            // `progress` is already empty once the work has
                            // finished, so fall back to the last counts seen
                            // while it ran — never to zero.
                            _uiState.update { it.completedWith(workInfo.outputData) }
                            applyStoredTransactions()
                            loadAccounts()
                        }
                        WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                            _uiState.update { it.failed() }
                            loadAccounts()
                        }
                        else -> {
                            // ENQUEUED, BLOCKED: queued (or rescheduled after a kill) counts as running.
                            _uiState.update { it.copy(isScanning = true, scanCompleted = false, scanFailed = false) }
                        }
                    }
                }
        }
    }

    fun loadAccounts() {
        viewModelScope.launch {
            val accounts = accountBalanceRepository.getAllLatestBalances().first()
                .filter { !it.isLiability && !it.isInvestment && it.balance != BigDecimal.ZERO }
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

    /**
     * Restores a backup instead of setting up from scratch, with the same import Settings runs.
     * No "replaces your data" confirm: onboarding isn't done, so there is nothing to lose yet.
     * On success onboarding is marked complete WITHOUT the Finish writes (name, avatar, base
     * currency, main account): those would overwrite what the backup just restored.
     */
    fun restoreBackup(uri: Uri, passphrase: CharArray? = null) {
        if (_uiState.value.isRestoring) {
            passphrase?.fill('\u0000')
            return
        }
        _uiState.update { it.copy(isRestoring = true, restoreError = null, restorePassphrasePrompt = null) }
        viewModelScope.launch {
            try {
                when (val result = backupImporter.importBackup(uri, ImportStrategy.MERGE, passphrase)) {
                    ImportResult.PassphraseRequired, ImportResult.WrongPassphrase -> _uiState.update {
                        it.copy(
                            isRestoring = false,
                            restorePassphrasePrompt = BackupPassphrasePrompt(
                                uri,
                                wrongPassphrase = result == ImportResult.WrongPassphrase,
                                attempt = (it.restorePassphrasePrompt?.attempt ?: 0) + 1
                            )
                        )
                    }
                    is ImportResult.Success -> {
                        // As Settings' restore does: the restored switches only saved; schedule what they turn on, redraw widgets.
                        // The data is in by now: a hiccup here must not read as a failed restore.
                        runCatching {
                            com.pennywiseai.tracker.worker.DailySummaryWorker.sync(context, userPreferencesRepository.dailySummaryEnabled.first())
                            com.pennywiseai.tracker.worker.WeeklySummaryWorker.sync(context, userPreferencesRepository.weeklySummaryEnabled.first())
                            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                        }.onFailure {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                            Log.e("OnBoardingViewModel", "Restore follow-up failed", it)
                        }
                        // Seeds Home's layout only if the backup had none; clears saved onboarding progress.
                        userPreferencesRepository.updateHasCompletedOnboarding(true, freshInstall = true)
                        _uiState.update { it.copy(isRestoring = false, restored = true) }
                    }
                    is ImportResult.Error -> {
                        Log.e("OnBoardingViewModel", "Restore failed: ${result.message}")
                        _uiState.update {
                            it.copy(isRestoring = false, restoreError = result.userMessageRes ?: R.string.onboarding_restore_failed)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e("OnBoardingViewModel", "Restore error", e)
                _uiState.update { it.copy(isRestoring = false, restoreError = R.string.onboarding_restore_failed) }
            } finally {
                passphrase?.fill('\u0000')
            }
        }
    }

    fun cancelRestorePassphrase() {
        _uiState.update { it.copy(restorePassphrasePrompt = null) }
    }

    fun completeOnboarding(onComplete: () -> Unit) {
        _uiState.update { it.copy(isCompleting = true) }
        viewModelScope.launch {
            val state = _uiState.value
            userPreferencesRepository.updateUserName(state.userName.trim())
            if (state.profileImageUri != null) {
                userPreferencesRepository.updateProfileImageUri(state.profileImageUri.toString())
            } else if (state.selectedAvatarIndex in avatarDrawables.indices) {
                userPreferencesRepository.updateProfileImageUri("avatar://${state.selectedAvatarIndex}")
            }
            if (state.selectedBackgroundColor >= 0 && state.selectedBackgroundColor < backgroundColors.size) {
                userPreferencesRepository.updateProfileBackgroundColor(backgroundColors[state.selectedBackgroundColor])
            }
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
            // Onboarding already scanned: Home's "tap here to scan" hint would teach a step done.
            if (state.scanCompleted) userPreferencesRepository.markScanTutorialShown()
            userPreferencesRepository.updateHasCompletedOnboarding(true, freshInstall = true)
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
    scanFailed = false,
    scanTotal = out.getInt(OptimizedSmsReaderWorker.PROGRESS_TOTAL, scanTotal),
    scanProcessed = out.getInt(OptimizedSmsReaderWorker.PROGRESS_PROCESSED, scanProcessed),
    scanParsed = out.getInt(OptimizedSmsReaderWorker.PROGRESS_PARSED, scanParsed),
    scanSaved = out.getInt(OptimizedSmsReaderWorker.PROGRESS_SAVED, scanSaved)
)

/** A scan that stopped with an error: not "complete", so it can't read as "No transactions found". */
internal fun OnBoardingUiState.failed(): OnBoardingUiState =
    copy(isScanning = false, scanCompleted = false, scanFailed = true)

/**
 * The step to reopen at for a saved step name. Steps from the background-access step on
 * need the SMS permission; without it the user is sent back to ask for it again.
 */
internal fun resumeStep(saved: String, smsGranted: Boolean): OnBoardingStep {
    val step = OnBoardingStep.entries.firstOrNull { it.name == saved } ?: return OnBoardingStep.WELCOME
    val needsSms = step == OnBoardingStep.BACKGROUND_ACCESS || step == OnBoardingStep.SMS_SCAN
    return if (needsSms && !smsGranted) OnBoardingStep.PERMISSIONS else step
}

/**
 * What a finished scan shows: the transactions stored, when that is more than this run
 * inserted (a resumed or repeated scan only counts its own inserts, and one that added
 * nothing new is not "No transactions found"). Left alone while a scan is running or failed.
 */
internal fun OnBoardingUiState.withStoredTransactions(stored: Int): OnBoardingUiState =
    if (isScanning || scanFailed || stored <= scanSaved) {
        this
    } else {
        copy(
            scanCompleted = true,
            scanSaved = stored,
            scanTotal = maxOf(scanTotal, stored)
        )
    }

/** The choices to keep across a kill, in the forms onboarding finally writes them. */
internal fun OnBoardingUiState.toProgress(backgroundColors: List<Int>) = OnboardingProgress(
    step = currentStep.name,
    name = userName.trim(),
    profileImageUri = profileImageUri?.toString() ?: "avatar://$selectedAvatarIndex".takeIf { selectedAvatarIndex >= 0 },
    backgroundColor = backgroundColors.getOrNull(selectedBackgroundColor),
    pickedCurrency = selectedCurrency.takeIf { currencyPicked }
)

/**
 * This state with [progress] put back: step, name, avatar or photo, background colour and an
 * explicitly picked currency (so Finish saves it, not the default). Typing before the restore
 * lands wins over the stored name; an unpicked currency stays the fresh guess.
 */
internal fun OnBoardingUiState.restoredFrom(
    progress: OnboardingProgress,
    step: OnBoardingStep,
    smsGranted: Boolean,
    backgroundColors: List<Int>
): OnBoardingUiState {
    val avatar = progress.profileImageUri?.takeIf { it.startsWith("avatar://") }
        ?.removePrefix("avatar://")?.toIntOrNull()
    return copy(
        currentStep = step,
        userName = userName.ifEmpty { progress.name },
        smsPermissionGranted = smsGranted,
        selectedAvatarIndex = when {
            avatar != null -> avatar
            progress.profileImageUri != null -> -1
            else -> selectedAvatarIndex
        },
        profileImageUri = if (avatar == null) progress.profileImageUri?.toUri() else null,
        selectedBackgroundColor = backgroundColors.indexOf(progress.backgroundColor).takeIf { it >= 0 }
            ?: selectedBackgroundColor,
        // A currency picked before the restore landed wins, like a name typed before it.
        selectedCurrency = if (currencyPicked) selectedCurrency else progress.pickedCurrency ?: selectedCurrency,
        currencyPicked = progress.pickedCurrency != null || currencyPicked
    )
}
