package com.pennywiseai.tracker.presentation.settings

import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.domain.security.AppAuthManager
import androidx.fragment.app.FragmentActivity

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.core.Constants.Links
import com.pennywiseai.tracker.data.repository.ModelRepository
import com.pennywiseai.tracker.data.repository.ModelState
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.data.preferences.DateFormatStyle
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.data.preferences.NumberFormatStyle
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.manager.SmsScanParamsCalculator
import com.pennywiseai.tracker.data.backup.BackupExporter
import com.pennywiseai.tracker.data.backup.BackupImporter
import com.pennywiseai.tracker.data.backup.ExportResult
import com.pennywiseai.tracker.data.backup.ImportResult
import com.pennywiseai.tracker.data.backup.ImportStrategy
import com.pennywiseai.tracker.backup.folder.FolderBackupWriter
import com.pennywiseai.tracker.backup.folder.ScheduledFolderBackupScheduler
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.FreezePeriodRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.usecase.DeleteAllTransactionsUseCase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.SmsReportUrlBuilder
import android.content.Intent
import androidx.core.content.FileProvider
import com.pennywiseai.tracker.core.Constants
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import java.net.URLEncoder
import java.io.File
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val modelRepository: ModelRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val transactionRepository: TransactionRepository,
    private val deleteAllTransactionsUseCase: DeleteAllTransactionsUseCase,
    private val deleteAllDataUseCase: com.pennywiseai.tracker.domain.usecase.DeleteAllDataUseCase,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val backupExporter: BackupExporter,
    private val backupImporter: BackupImporter,
    private val importCsvUseCase: com.pennywiseai.tracker.data.csv.ImportCsvUseCase,
    private val folderBackupWriter: FolderBackupWriter,
    private val scheduledFolderBackupScheduler: ScheduledFolderBackupScheduler,
    private val contactsResolver: com.pennywiseai.tracker.data.contacts.ContactsResolver,
    private val modelDownloader: com.pennywiseai.tracker.data.manager.ModelDownloader,
    private val budgetGroupRepository: com.pennywiseai.tracker.data.repository.BudgetGroupRepository,
    private val currencyConversionService: com.pennywiseai.tracker.data.currency.CurrencyConversionService,
    private val googleDriveOAuthManager: com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager,
    private val googleDriveApiClient: com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient,
    private val beancountExporter: com.pennywiseai.tracker.backup.beancount.BeancountExporter = com.pennywiseai.tracker.backup.beancount.BeancountExporter(),
    entitlementGate: EntitlementGate,
    val demoModeManager: DemoModeManager,
    val appAuthManager: AppAuthManager,
    private val budgetThresholdAlertEvaluator: com.pennywiseai.tracker.worker.BudgetThresholdAlertEvaluator? = null,
    private val ignoredAccountsStore: com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore? = null,
    private val accountConnectionCoordinator: com.pennywiseai.tracker.email.data.AccountConnectionCoordinator? = null,
    private val emailPreferencesStore: com.pennywiseai.tracker.email.data.EmailPreferencesStore? = null,
    private val freezePeriodRepository: FreezePeriodRepository? = null
) : ViewModel() {

    val isDemoModeEnabled: StateFlow<Boolean> = demoModeManager.isDemoModeActive

    fun enableDemoMode() {
        viewModelScope.launch {
            demoModeManager.enableDemoMode()
        }
    }

    fun disableDemoModeWithAuth(activity: FragmentActivity, onSuccess: () -> Unit = {}) {
        appAuthManager.authenticate(
            activity = activity,
            title = "Exit Demo Mode",
            subtitle = "Authenticate to return to your real data",
            onSuccess = {
                viewModelScope.launch {
                    demoModeManager.disableDemoMode()
                    onSuccess()
                }
            }
        )
    }

    /** Set while Settings asks whether to convert the budgets to a new base currency. */
    private val _budgetConversionPrompt = MutableStateFlow<BudgetConversionPrompt?>(null)
    val budgetConversionPrompt: StateFlow<BudgetConversionPrompt?> = _budgetConversionPrompt.asStateFlow()
    private var budgetConversionJob: kotlinx.coroutines.Job? = null
    private var budgetConversionDrops = 0
    private val baseCurrencyChange = kotlinx.coroutines.sync.Mutex()

    /** Drives the Settings → Pro row: shows "Active" when true, "Upgrade" when false. */
    val isProEntitled: StateFlow<Boolean> = entitlementGate.isProEntitled
    
    
    // Download state
    // Starts from the cheap marker check, so a ready model doesn't flash "Download".
    private val _selectedModel = MutableStateFlow(Constants.ModelDownload.DEFAULT_MODEL)
    val selectedModel: StateFlow<Constants.AiModelSpec> = _selectedModel.asStateFlow()

    private val _modelItems = MutableStateFlow(
        Constants.ModelDownload.MODELS.map { spec ->
            AiModelUiItem(
                spec = spec,
                downloadState = if (modelRepository.isModelVerified(spec)) DownloadState.COMPLETED else DownloadState.NOT_DOWNLOADED,
                progressPercent = if (modelRepository.isModelVerified(spec)) 100 else 0,
                downloadedMB = if (modelRepository.isModelVerified(spec)) spec.sizeMb else 0L,
                totalMB = spec.sizeMb
            )
        }
    )
    val modelItems: StateFlow<List<AiModelUiItem>> = _modelItems.asStateFlow()

    private val _downloadState = MutableStateFlow(
        if (modelRepository.isModelVerified()) DownloadState.COMPLETED else DownloadState.NOT_DOWNLOADED
    )
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()
    
    private val _downloadProgress = MutableStateFlow(0)
    val downloadProgress: StateFlow<Int> = _downloadProgress.asStateFlow()
    
    private val _downloadedMB = MutableStateFlow(0L)
    val downloadedMB: StateFlow<Long> = _downloadedMB.asStateFlow()
    
    private val _totalMB = MutableStateFlow(0L)
    val totalMB: StateFlow<Long> = _totalMB.asStateFlow()
    
    // Import/Export state
    private val _importExportMessage = MutableStateFlow<UiText?>(null)
    val importExportMessage: StateFlow<UiText?> = _importExportMessage.asStateFlow()
    
    private val _exportedBackupFile = MutableStateFlow<File?>(null)
    val exportedBackupFile: StateFlow<File?> = _exportedBackupFile.asStateFlow()

    // Receipts too large for the backup just created; the Save/Share dialog says so.
    private val _exportSkippedReceipts = MutableStateFlow(0)
    val exportSkippedReceipts: StateFlow<Int> = _exportSkippedReceipts.asStateFlow()

    private val _isBackupOperationInProgress = MutableStateFlow(false)
    val isBackupOperationInProgress: StateFlow<Boolean> = _isBackupOperationInProgress.asStateFlow()

    private val _backupOperationStatusText = MutableStateFlow<String?>(null)
    val backupOperationStatusText: StateFlow<String?> = _backupOperationStatusText.asStateFlow()

    val backupPassphrase: StateFlow<String?> = userPreferencesRepository.backupPassphrase
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val isGoogleDriveConnected: StateFlow<Boolean> = googleDriveOAuthManager.isConnectedFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val googleDriveEmail: StateFlow<String?> = googleDriveOAuthManager.accountEmailFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val googleDriveCustomClientId: StateFlow<String?> = googleDriveOAuthManager.customClientIdFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val googleDriveDefaultClientId: String = com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager.DEFAULT_CLIENT_ID

    val emailConnectionSummary: StateFlow<com.pennywiseai.tracker.email.data.ActiveConnectionSummary> =
        (accountConnectionCoordinator?.activeConnectionFlow
            ?: kotlinx.coroutines.flow.flowOf(
                com.pennywiseai.tracker.email.data.ActiveConnectionSummary(
                    mode = com.pennywiseai.tracker.email.model.ConnectionMode.NONE,
                    accountEmail = null,
                    hasGmailScope = false,
                    isDriveAvailable = false
                )
            ))
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                com.pennywiseai.tracker.email.data.ActiveConnectionSummary(
                    mode = com.pennywiseai.tracker.email.model.ConnectionMode.NONE,
                    accountEmail = null,
                    hasGmailScope = false,
                    isDriveAvailable = false
                )
            )

    val emailSyncStrategy: StateFlow<com.pennywiseai.tracker.email.model.EmailSyncStrategy> =
        (emailPreferencesStore?.syncStrategyFlow
            ?: kotlinx.coroutines.flow.flowOf(com.pennywiseai.tracker.email.model.EmailSyncStrategy.DIRECT_POLLING))
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                com.pennywiseai.tracker.email.model.EmailSyncStrategy.DIRECT_POLLING
            )

    val smsTrackingEnabled: StateFlow<Boolean> = userPreferencesRepository.smsTrackingEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val emailTrackingEnabled: StateFlow<Boolean> =
        (emailPreferencesStore?.emailTrackingEnabledFlow ?: kotlinx.coroutines.flow.flowOf(false))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val freezePeriods: StateFlow<List<com.pennywiseai.tracker.data.database.entity.FreezePeriodEntity>> =
        (freezePeriodRepository?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSmsTrackingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setSmsTrackingEnabled(enabled)
        }
    }

    fun setEmailTrackingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            emailPreferencesStore?.setEmailTrackingEnabled(enabled)
        }
    }

    private val _pendingPassphraseUri = MutableStateFlow<Uri?>(null)
    val pendingPassphraseUri: StateFlow<Uri?> = _pendingPassphraseUri.asStateFlow()

    private val _isPassphrasePromptVisible = MutableStateFlow(false)
    val isPassphrasePromptVisible: StateFlow<Boolean> = _isPassphrasePromptVisible.asStateFlow()

    private val _isInvalidPassphraseAttempt = MutableStateFlow(false)
    val isInvalidPassphraseAttempt: StateFlow<Boolean> = _isInvalidPassphraseAttempt.asStateFlow()

    private val _showSetPassphraseOnExportDialog = MutableStateFlow(false)
    val showSetPassphraseOnExportDialog: StateFlow<Boolean> = _showSetPassphraseOnExportDialog.asStateFlow()

    // "Delete all transactions": null while the confirmation isn't open, else the
    // number of rows the delete would remove — observed, not snapshotted, so the
    // figure the user is consenting to stays the one the delete will act on even
    // if a background scan writes a row while the dialog is up.
    private val _deleteAllTransactionsRequested = MutableStateFlow(false)
    val deleteAllTransactionsCount: StateFlow<Int?> = _deleteAllTransactionsRequested
        .flatMapLatest { requested ->
            if (requested) transactionRepository.observeAllTransactionCount().map { it as Int? }
            else flowOf(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _isDeletingAllTransactions = MutableStateFlow(false)
    val isDeletingAllTransactions: StateFlow<Boolean> = _isDeletingAllTransactions.asStateFlow()

    // Kept separate from [importExportMessage] so the outcome isn't reported
    // under that flow's "Backup Status" dialog.
    // One or more sentences, shown space-separated.
    private val _deleteAllTransactionsResult = MutableStateFlow<List<UiText>?>(null)
    val deleteAllTransactionsResult: StateFlow<List<UiText>?> = _deleteAllTransactionsResult.asStateFlow()

    fun clearDeleteAllTransactionsResult() {
        _deleteAllTransactionsResult.value = null
    }

    val scheduledFolderBackupEnabled = userPreferencesRepository.scheduledFolderBackupEnabled
    val scheduledFolderBackupLastTimestamp = userPreferencesRepository.scheduledFolderBackupLastTimestamp
    val exportIncludeReceipts = userPreferencesRepository.exportIncludeReceipts
    val folderBackupIncludeReceipts = userPreferencesRepository.folderBackupIncludeReceipts

    fun setExportIncludeReceipts(include: Boolean) {
        viewModelScope.launch { userPreferencesRepository.setExportIncludeReceipts(include) }
    }

    fun setFolderBackupIncludeReceipts(include: Boolean) {
        viewModelScope.launch { userPreferencesRepository.setFolderBackupIncludeReceipts(include) }
    }

    private val _requestFolderPicker = MutableStateFlow(false)
    val requestFolderPicker: StateFlow<Boolean> = _requestFolderPicker.asStateFlow()

    private var currentFolderPickerAction: FolderPickerAction = FolderPickerAction.ENABLE

    
    // Developer mode state
    val isDeveloperModeEnabled = userPreferencesRepository.isDeveloperModeEnabled
    
    // SMS scan period state
    val smsScanMonths = userPreferencesRepository.smsScanMonths
    val smsScanAllTime = userPreferencesRepository.smsScanAllTime
    val smsScanUseCustomDate = userPreferencesRepository.smsScanUseCustomDate
    val smsScanCustomDate = userPreferencesRepository.smsScanCustomDate

    // Unified Currency Mode
    val unifiedCurrencyMode = userPreferencesRepository.unifiedCurrencyMode
    val displayCurrency = userPreferencesRepository.displayCurrency

    // Count credit-card spend toward the "Spent this month" total (#705)
    val countCreditCardAsExpense = userPreferencesRepository.countCreditCardAsExpense

    val dailySummaryEnabled = userPreferencesRepository.dailySummaryEnabled

    val budgetThresholdAlertEnabled = userPreferencesRepository.budgetThresholdAlertEnabled
    val budgetThresholdPercent = userPreferencesRepository.budgetThresholdPercent
    val goalProgressNotificationEnabled = userPreferencesRepository.goalProgressNotificationEnabled

    fun setBudgetThresholdAlertEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setBudgetThresholdAlertEnabled(enabled)
            if (enabled) {
                budgetThresholdAlertEvaluator?.evaluateAndNotify()
            }
        }
    }

    fun setBudgetThresholdPercent(percent: Int) {
        viewModelScope.launch {
            userPreferencesRepository.setBudgetThresholdPercent(percent)
            budgetThresholdAlertEvaluator?.evaluateAndNotify()
        }
    }

    fun setGoalProgressNotificationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setGoalProgressNotificationEnabled(enabled)
        }
    }

    val tagsReviewEnabled = userPreferencesRepository.tagsReviewEnabled
    val tagsReviewPeriod = userPreferencesRepository.tagsReviewPeriod
    val unreviewedTagCount: StateFlow<Int> = combine(
        transactionRepository.observeUnreviewedTagTransactions(),
        ignoredAccountsStore?.keysFlow ?: flowOf(emptySet())
    ) { rows, ignored ->
        rows.count { !com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore.isIgnored(ignored, it.bankName, it.accountNumber) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun setTagsReviewEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setTagsReviewEnabled(enabled)
        }
    }

    fun setTagsReviewPeriod(period: com.pennywiseai.tracker.data.preferences.TagsReviewPeriod) {
        viewModelScope.launch {
            userPreferencesRepository.setTagsReviewPeriod(period)
        }
    }

    // Replace UPI VPAs with contact names (gated by READ_CONTACTS).
    val useContactsForVpa = userPreferencesRepository.useContactsForVpa

    // Your own UPI ID for split-bill requests (#346).
    val upiId = userPreferencesRepository.upiId

    /** Blank clears it; the dialog only passes a valid UPI ID otherwise. */
    fun setUpiId(id: String) {
        viewModelScope.launch { userPreferencesRepository.setUpiId(id) }
    }

    // Derive the selectable set from the user's ACTUAL data (transaction + account
    // currencies) on top of the common seed list. This way any currency the user
    // really holds — e.g. MZN held only in an account — is always selectable, instead
    // of silently missing because it wasn't in the hand-maintained supported list.
    val availableCurrencies: StateFlow<List<String>> = combine(
        transactionRepository.getAllCurrencies(),
        accountBalanceRepository.getAllLatestBalances()
    ) { transactionCurrencies, accounts ->
        val accountCurrencies = accounts.map { it.currency }
        val supportedCurrencies = CurrencyUtils.getAllSupportedCurrencies()
        val allCurrencies = (transactionCurrencies + accountCurrencies + supportedCurrencies).distinct()
        CurrencyUtils.sortCurrencies(allCurrencies)
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = CurrencyUtils.getAllSupportedCurrencies()
        )
    
    // Base currency state
    val baseCurrency = userPreferencesRepository.baseCurrency

    val isIncomeHiddenByDefault = userPreferencesRepository.isIncomeHiddenByDefault
    fun updateIsIncomeHiddenByDefault(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setIncomeHiddenByDefault(enabled)
        }
    }

    fun disableIncomeLockWithAuth(activity: FragmentActivity, onSuccess: () -> Unit = {}) {
        appAuthManager.authenticate(
            activity = activity,
            title = activity.getString(R.string.settings_hide_income_by_default_title),
            subtitle = activity.getString(R.string.applock_prompt_subtitle),
            onSuccess = {
                updateIsIncomeHiddenByDefault(false)
                onSuccess()
            },
            onError = { /* Keep enabled */ },
            onFailed = { /* Keep enabled */ },
            onCancel = { /* Keep enabled */ },
            onNoScreenLock = {
                updateIsIncomeHiddenByDefault(false)
                onSuccess()
            }
        )
    }

    val recordTransactionLocation = userPreferencesRepository.recordTransactionLocation
    fun updateRecordTransactionLocation(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setRecordTransactionLocation(enabled)
        }
    }

    val isAiSectionShown: StateFlow<Boolean> = userPreferencesRepository.userPreferences
        .map { "chat" !in it.hiddenNavTabs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    fun updateIsAiSectionShown(shown: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setNavTabHidden("chat", !shown)
        }
    }

    val isAutomationIntegrationEnabled = userPreferencesRepository.isAutomationIntegrationEnabled
    val automationSecretKey = userPreferencesRepository.automationSecretKey

    fun setAutomationIntegrationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setAutomationIntegrationEnabled(enabled)
        }
    }

    fun setAutomationSecretKey(key: String) {
        viewModelScope.launch {
            userPreferencesRepository.setAutomationSecretKey(key)
        }
    }

    // Number format style (digit grouping: Auto / Indian / International)
    val numberFormatStyle = userPreferencesRepository.numberFormatStyle

    val dateFormatStyle = userPreferencesRepository.dateFormatStyle

    // Budget cycle start day (1..31). Drives Home/Budgets/Analytics so a user
    // whose salary doesn't land on the 1st can define their own pay cycle.
    val budgetCycleStartDay = userPreferencesRepository.budgetCycleStartDay

    // Main account selection (drives the default currency unless overridden above).
    val accounts: StateFlow<List<AccountBalanceEntity>> =
        accountBalanceRepository.getAllLatestBalances()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyList()
            )

    val mainAccountKey: StateFlow<String?> = userPreferencesRepository.userPreferences
        .map { it.mainAccountKey }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )
    
    // Unrecognized SMS state
    val unreportedSmsCount = unrecognizedSmsRepository.getUnreportedCount()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 0
        )
    
    private var watchingModelStatus = false

    /**
     * Called by the AI page, the one place this state shows. Every Settings page has
     * its own ViewModel, so doing this on init would resume downloads and re-verify
     * the model from pages that have nothing to do with it.
     *
     * Resolves the shared ModelState (verifying a present file when needed) across
     * every branch below, so it replaces the old size-only checkModelState().
     */
    fun watchModelStatus() {
        if (watchingModelStatus) return
        watchingModelStatus = true
        viewModelScope.launch {
            modelRepository.syncSelectedModel()
            modelDownloader.adoptLegacyDownload()
            modelDownloader.resumeIfInterrupted()
            modelRepository.refreshAllModelStates()
        }
        viewModelScope.launch {
            combine(
                modelRepository.selectedModel,
                modelRepository.modelStates,
                modelDownloader.downloads
            ) { selected, states, downloads ->
                Triple(selected, states, downloads)
            }.collect { (selected, states, downloads) ->
                _selectedModel.value = selected
                val items = Constants.ModelDownload.MODELS.map { spec ->
                    val state = states[spec.id] ?: ModelState.NOT_DOWNLOADED
                    val prog = downloads[spec.id]
                    val dlState = when {
                        state == ModelState.DOWNLOADING -> DownloadState.DOWNLOADING
                        prog?.failure == com.pennywiseai.tracker.data.manager.ModelDownloader.Failure.NO_SPACE ->
                            DownloadState.ERROR_INSUFFICIENT_SPACE
                        prog?.failure != null -> DownloadState.FAILED
                        state == ModelState.READY -> DownloadState.COMPLETED
                        state == ModelState.ERROR -> DownloadState.FAILED
                        else -> DownloadState.NOT_DOWNLOADED
                    }
                    val totalBytes = (prog?.totalBytes ?: spec.sizeBytes).coerceAtLeast(1L)
                    val downloadedBytes = prog?.downloadedBytes ?: 0L
                    val pct = when (dlState) {
                        DownloadState.COMPLETED -> 100
                        DownloadState.DOWNLOADING -> (downloadedBytes * 100 / totalBytes).toInt().coerceIn(0, 100)
                        else -> 0
                    }
                    AiModelUiItem(
                        spec = spec,
                        downloadState = dlState,
                        progressPercent = pct,
                        downloadedMB = if (dlState == DownloadState.COMPLETED) spec.sizeMb else downloadedBytes / BYTES_PER_MB,
                        totalMB = totalBytes / BYTES_PER_MB
                    )
                }
                _modelItems.value = items

                val activeItem = items.firstOrNull { it.spec.id == selected.id }
                if (activeItem != null) {
                    _downloadState.value = activeItem.downloadState
                    _downloadProgress.value = activeItem.progressPercent
                    _downloadedMB.value = activeItem.downloadedMB
                    _totalMB.value = activeItem.totalMB
                }
            }
        }
    }

    fun selectAiModel(modelId: String) {
        viewModelScope.launch {
            modelRepository.selectModel(modelId)
        }
    }

    fun startModelDownload(modelId: String = _selectedModel.value.id) {
        modelDownloader.start(Constants.ModelDownload.findById(modelId))
    }

    fun cancelDownload(modelId: String = _selectedModel.value.id) {
        modelDownloader.cancel(modelId)
    }

    fun deleteModel(modelId: String = _selectedModel.value.id) {
        viewModelScope.launch {
            val spec = Constants.ModelDownload.findById(modelId)
            if (modelRepository.deleteModel(spec)) {
                userPreferencesRepository.clearActiveDownloadId()
                Log.d("SettingsViewModel", "Model deleted: ${spec.id}")
            }
        }
    }
    
    fun setUnifiedCurrencyMode(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setUnifiedCurrencyMode(enabled)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    /**
     * Opens the "delete all transactions" confirmation, loading the row count
     * it will report. Transactions only: accounts, budgets, loans, categories
     * and rules are left alone, and the cascading foreign keys clear the
     * splits / tags / rule-applications that hang off the deleted rows.
     */
    fun requestDeleteAllTransactions() {
        _deleteAllTransactionsRequested.value = true
    }

    fun requestDeleteAllData() {
        _deleteAllTransactionsRequested.value = true
    }

    fun cancelDeleteAllTransactions() {
        _deleteAllTransactionsRequested.value = false
    }

    fun cancelDeleteAllData() {
        _deleteAllTransactionsRequested.value = false
    }

    fun clearDeleteAllDataResult() {
        _deleteAllTransactionsResult.value = null
    }

    /**
     * Wipes ALL user data from the app (database tables, balances, budgets, loans, rules,
     * tags, backup profiles, safe to spend exclusions, etc.) leaving 0 data anywhere.
     */
    fun deleteAllData() {
        viewModelScope.launch {
            _isDeletingAllTransactions.value = true
            try {
                when (val result = deleteAllDataUseCase()) {
                    is com.pennywiseai.tracker.domain.usecase.DeleteAllDataUseCase.Result.Success -> {
                        com.pennywiseai.tracker.widget.RecentTransactionsWidgetDataStore.clear(context)
                        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                        _deleteAllTransactionsResult.value = listOf(
                            UiText.Res(R.string.settings_delete_all_result_success)
                        )
                    }
                    is com.pennywiseai.tracker.domain.usecase.DeleteAllDataUseCase.Result.Error -> {
                        _deleteAllTransactionsResult.value = listOf(
                            UiText.Res(R.string.settings_delete_all_result_error, listOf(result.message))
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e("SettingsViewModel", "Delete all data failed", e)
                _deleteAllTransactionsResult.value = listOf(
                    UiText.Res(R.string.settings_delete_all_result_error, listOf("${e.message}"))
                )
            } finally {
                _isDeletingAllTransactions.value = false
                _deleteAllTransactionsRequested.value = false
            }
        }
    }

    fun deleteAllTransactions(expectedCount: Int = 0) {
        deleteAllData()
    }

    fun setCountCreditCardAsExpense(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setCountCreditCardAsExpense(enabled)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun setDisplayCurrency(currency: String) {
        viewModelScope.launch {
            userPreferencesRepository.setDisplayCurrency(currency)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun setDailySummaryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setDailySummaryEnabled(enabled)
            com.pennywiseai.tracker.worker.DailySummaryWorker.sync(context, enabled)
        }
    }

    fun toggleDeveloperMode(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setDeveloperModeEnabled(enabled)
        }
    }

    /**
     * Flip the UPI-contact-resolution preference. The screen is responsible
     * for ensuring READ_CONTACTS is granted before passing `true` — this
     * just persists. Toggling either direction wipes the resolver cache so
     * stale results don't leak across the flag flip (and so a re-enable
     * after permission grant picks up the user's contacts immediately).
     */
    fun setUseContactsForVpa(enabled: Boolean) {
        viewModelScope.launch {
            userPreferencesRepository.setUseContactsForVpa(enabled)
            contactsResolver.clearCache()
        }
    }
    
    fun updateSmsScanMonths(months: Int) {
        viewModelScope.launch {
            val currentMonths = userPreferencesRepository.getSmsScanMonths()

            // If increasing scan period, reset scan timestamp to force full scan
            if (months > currentMonths) {
                userPreferencesRepository.setLastScanTimestamp(0L)
                Log.d("SettingsViewModel", "Scan period increased from $currentMonths to $months months - will perform full scan")
            }

            userPreferencesRepository.updateSmsScanUseCustomDate(false)
            userPreferencesRepository.updateSmsScanMonths(months)
        }
    }

    fun updateSmsScanAllTime(allTime: Boolean) {
        viewModelScope.launch {
            // If enabling all time scanning, reset scan timestamp to force full scan
            if (allTime) {
                userPreferencesRepository.setLastScanTimestamp(0L)
                Log.d("SettingsViewModel", "All time scanning enabled - will perform full scan")
            }

            userPreferencesRepository.updateSmsScanUseCustomDate(false)
            userPreferencesRepository.updateSmsScanAllTime(allTime)
        }
    }

    fun updateSmsScanCustomDate(selectedDateMillis: Long) {
        viewModelScope.launch {
            val normalizedDate = SmsScanParamsCalculator.normalizePickerDateToLocalStartOfDay(selectedDateMillis)
            val currentDate = userPreferencesRepository.getSmsScanCustomDate()
            val wasUsingCustomDate = userPreferencesRepository.getSmsScanUseCustomDate()

            if (!wasUsingCustomDate || currentDate == null || normalizedDate < currentDate) {
                userPreferencesRepository.setLastScanTimestamp(0L)
                Log.d("SettingsViewModel", "Custom SMS scan date updated - will perform full scan")
            }

            userPreferencesRepository.updateSmsScanAllTime(false)
            userPreferencesRepository.updateSmsScanUseCustomDate(true)
            userPreferencesRepository.updateSmsScanCustomDate(normalizedDate)
        }
    }
    
    fun openUnrecognizedSmsReport(context: Context) {
        viewModelScope.launch {
            try {
                val firstUnreported = unrecognizedSmsRepository.getFirstUnreported()
                
                if (firstUnreported != null) {
                    val url = SmsReportUrlBuilder.buildUrl(context, firstUnreported.smsBody, firstUnreported.sender)
                    Log.d("SettingsViewModel", "Full URL length: ${url.length}")
                    
                    // Open in browser
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    context.startActivity(intent)
                    
                    // Mark as reported
                    unrecognizedSmsRepository.markAsReported(listOf(firstUnreported.id))
                    
                    Log.d("SettingsViewModel", "Opened report for unrecognized SMS from: ${firstUnreported.sender}")
                } else {
                    Log.d("SettingsViewModel", "No unreported SMS messages found")
                }
            } catch (e: Exception) {
                Log.e("SettingsViewModel", "Error opening unrecognized SMS report", e)
            }
        }
    }
    
    fun setBackupPassphrase(passphrase: String?) {
        viewModelScope.launch {
            userPreferencesRepository.setBackupPassphrase(passphrase)
        }
    }

    fun onExportBackupClicked() {
        viewModelScope.launch {
            if (com.pennywiseai.tracker.utils.AmountPrivacy.isDataProtectedAndLocked(userPreferencesRepository.isIncomeHiddenByDefault.first())) {
                _importExportMessage.value = UiText.Plain("Authentication required. Unlock sensitive data before creating backups.")
                return@launch
            }
            val configuredPassphrase = userPreferencesRepository.backupPassphrase.first()
            if (configuredPassphrase.isNullOrBlank()) {
                _showSetPassphraseOnExportDialog.value = true
            } else {
                exportBackup(configuredPassphrase)
            }
        }
    }

    fun onDismissSetPassphraseExportDialog() {
        _showSetPassphraseOnExportDialog.value = false
    }

    fun exportWithCustomPassphrase(passphrase: String?, saveToSettings: Boolean) {
        _showSetPassphraseOnExportDialog.value = false
        viewModelScope.launch {
            if (saveToSettings && !passphrase.isNullOrBlank()) {
                userPreferencesRepository.setBackupPassphrase(passphrase)
            }
            exportBackup(passphrase)
        }
    }

    fun exportBackup(passphrase: String? = null) {
        viewModelScope.launch {
            if (com.pennywiseai.tracker.utils.AmountPrivacy.isDataProtectedAndLocked(userPreferencesRepository.isIncomeHiddenByDefault.first())) {
                _importExportMessage.value = UiText.Plain("Authentication required. Unlock sensitive data before creating backups.")
                return@launch
            }
            _isBackupOperationInProgress.value = true
            _backupOperationStatusText.value = "Generating PennyWise backup..."
            try {
                val result = backupExporter.exportBackup(
                    includeReceipts = userPreferencesRepository.exportIncludeReceipts.first(),
                    passphrase = passphrase
                )
                when (result) {
                    is ExportResult.Success -> {
                        // Store the file for later saving
                        _exportedBackupFile.value = result.file
                        _exportSkippedReceipts.value = result.skippedReceipts
                        // Always this message: it opens the Save/Share dialog, which names skipped receipts.
                        _importExportMessage.value = UiText.Res(R.string.settings_backup_created_choose)
                    }
                    is ExportResult.Error -> {
                        _importExportMessage.value = UiText.Res(R.string.settings_export_failed, listOf("${result.message}"))
                        Log.e("SettingsViewModel", "Export failed: ${result.message}")
                    }
                }
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Res(R.string.settings_export_error, listOf("${e.message}"))
                Log.e("SettingsViewModel", "Export error", e)
            } finally {
                _isBackupOperationInProgress.value = false
                _backupOperationStatusText.value = null
            }
        }
    }

    fun exportBeancount(passphrase: String? = null, includeReceipts: Boolean = false) {
        viewModelScope.launch {
            if (com.pennywiseai.tracker.utils.AmountPrivacy.isDataProtectedAndLocked(userPreferencesRepository.isIncomeHiddenByDefault.first())) {
                _importExportMessage.value = UiText.Plain("Authentication required. Unlock sensitive data before creating backups.")
                return@launch
            }
            _isBackupOperationInProgress.value = true
            _backupOperationStatusText.value = "Generating Beancount export..."
            try {
                val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                val result = beancountExporter.exportToFile(
                    cacheDir = exportDir,
                    passphrase = passphrase,
                    includeReceipts = includeReceipts
                )
                when (result) {
                    is com.pennywiseai.tracker.backup.beancount.BeancountExporter.Result.Success -> {
                        _exportedBackupFile.value = result.file
                        _importExportMessage.value = UiText.Res(R.string.settings_backup_created_choose)
                    }
                    is com.pennywiseai.tracker.backup.beancount.BeancountExporter.Result.Error -> {
                        _importExportMessage.value = UiText.Res(R.string.settings_export_failed, listOf(result.message))
                        Log.e("SettingsViewModel", "Beancount export failed: ${result.message}")
                    }
                }
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Res(R.string.settings_export_error, listOf("${e.message}"))
                Log.e("SettingsViewModel", "Beancount export error", e)
            } finally {
                _isBackupOperationInProgress.value = false
                _backupOperationStatusText.value = null
            }
        }
    }
    
    fun saveBackupToFile(uri: android.net.Uri) {
        viewModelScope.launch {
            if (com.pennywiseai.tracker.utils.AmountPrivacy.isDataProtectedAndLocked(userPreferencesRepository.isIncomeHiddenByDefault.first())) {
                _importExportMessage.value = UiText.Plain("Authentication required. Unlock sensitive data before saving backups.")
                return@launch
            }
            try {
                _exportedBackupFile.value?.let { file ->
                    context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                        file.inputStream().use { inputStream ->
                            inputStream.copyTo(outputStream)
                        }
                    }
                    _importExportMessage.value = UiText.Res(R.string.settings_backup_saved)
                    _exportedBackupFile.value = null
                }
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Res(R.string.settings_backup_save_failed, listOf("${e.message}"))
                Log.e("SettingsViewModel", "Error saving backup", e)
            }
        }
    }
    
    fun shareBackup() {
        viewModelScope.launch {
            if (com.pennywiseai.tracker.utils.AmountPrivacy.isDataProtectedAndLocked(userPreferencesRepository.isIncomeHiddenByDefault.first())) {
                _importExportMessage.value = UiText.Plain("Authentication required. Unlock sensitive data before sharing backups.")
                return@launch
            }
            _exportedBackupFile.value?.let { file ->
                shareBackupFile(file)
            }
        }
    }
    
    private fun shareBackupFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.settings_share_backup_subject))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.settings_share_backup_chooser)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            Log.e("SettingsViewModel", "Error sharing backup file", e)
        }
    }

    fun connectGoogleDrive(context: Context, clientIdOverride: String? = null) {
        viewModelScope.launch {
            try {
                if (!clientIdOverride.isNullOrBlank()) {
                    googleDriveOAuthManager.setCustomClientId(clientIdOverride)
                }
                val intent = googleDriveOAuthManager.createAuthorizationIntent()
                context.startActivity(intent)
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Plain("Failed to start Google sign-in: ${e.message}")
            }
        }
    }

    fun disconnectGoogleDrive() {
        viewModelScope.launch {
            if (accountConnectionCoordinator != null) {
                accountConnectionCoordinator.disconnectGoogleOAuth()
            } else {
                googleDriveOAuthManager.disconnect()
            }
        }
    }

    fun uploadBackupToGoogleDrive(file: File, fileName: String, folderName: String = "PennyWise Backups") {
        viewModelScope.launch {
            if (com.pennywiseai.tracker.utils.AmountPrivacy.isDataProtectedAndLocked(userPreferencesRepository.isIncomeHiddenByDefault.first())) {
                _importExportMessage.value = UiText.Plain("Authentication required. Unlock sensitive data before uploading backups.")
                return@launch
            }
            _isBackupOperationInProgress.value = true
            _backupOperationStatusText.value = "Uploading backup to Google Drive..."
            try {
                val folderRes = googleDriveApiClient.getOrCreateFolder(folderName)
                val folderId = when (folderRes) {
                    is com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient.Result.Success -> folderRes.data
                    is com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient.Result.Failure -> {
                        _importExportMessage.value = UiText.Plain("Google Drive error: ${folderRes.message}")
                        return@launch
                    }
                }

                val uploadRes = googleDriveApiClient.uploadFile(file, fileName, folderId)
                when (uploadRes) {
                    is com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient.Result.Success -> {
                        _importExportMessage.value = UiText.Plain("Backup successfully uploaded to Google Drive folder '$folderName'")
                        _exportedBackupFile.value = null
                    }
                    is com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient.Result.Failure -> {
                        _importExportMessage.value = UiText.Plain("Google Drive upload failed: ${uploadRes.message}")
                    }
                }
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Plain("Google Drive upload failed: ${e.message}")
            } finally {
                _isBackupOperationInProgress.value = false
                _backupOperationStatusText.value = null
            }
        }
    }
    
    enum class DetectedBackupType {
        PENNYWISE_BACKUP,
        BEANCOUNT_LEDGER,
        UNKNOWN
    }

    suspend fun detectBackupType(uri: android.net.Uri): DetectedBackupType = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(8192)
                val read = stream.read(buffer)
                if (read <= 0) return@withContext DetectedBackupType.UNKNOWN
                buffer.copyOf(read)
            } ?: return@withContext DetectedBackupType.UNKNOWN

            // 1. Check if OpenPGP encrypted (.gpg)
            if (com.pennywiseai.tracker.domain.security.GpgEncryption.isPgpEncrypted(bytes)) {
                return@withContext DetectedBackupType.BEANCOUNT_LEDGER
            }

            // 2. Decode header as UTF-8
            val text = String(bytes, Charsets.UTF_8).trim()

            // 3. Native PennyWise JSON check
            if (text.startsWith("{")) {
                if (text.contains("\"_encrypted\"") || text.contains("\"format\"") || text.contains("PennyWise")) {
                    return@withContext DetectedBackupType.PENNYWISE_BACKUP
                }
            }

            // 4. Beancount directives check (dates, plugin, option, account roots)
            val beancountPatterns = listOf(
                Regex("""(?m)^\d{4}[-/]\d{2}[-/]\d{2}\s+([*!]|open|close|balance|commodity|custom|pad|event|note|document)\b"""),
                Regex("""(?m)^(plugin|option|include)\s+"""),
                Regex("""(?m)^\s*(Expenses|Assets|Liabilities|Income|Equity):""")
            )

            if (beancountPatterns.any { it.containsMatchIn(text) }) {
                return@withContext DetectedBackupType.BEANCOUNT_LEDGER
            }

            if (text.startsWith("{")) {
                return@withContext DetectedBackupType.PENNYWISE_BACKUP
            }

            // Fallback check: lines with comments or accounts
            if (text.lines().any { line ->
                val trimmed = line.trim()
                trimmed.startsWith(";") || trimmed.startsWith("*") || trimmed.contains("Assets:") || trimmed.contains("Expenses:")
            }) {
                return@withContext DetectedBackupType.BEANCOUNT_LEDGER
            }

            DetectedBackupType.PENNYWISE_BACKUP
        } catch (e: Exception) {
            Log.e("SettingsViewModel", "Error detecting backup file type", e)
            DetectedBackupType.UNKNOWN
        }
    }

    fun handleImportUri(uri: android.net.Uri, onNavigateToBeancountReview: (androidx.navigation3.runtime.NavKey) -> Unit) {
        viewModelScope.launch {
            _isBackupOperationInProgress.value = true
            _backupOperationStatusText.value = "Analyzing file content..."
            try {
                when (detectBackupType(uri)) {
                    DetectedBackupType.BEANCOUNT_LEDGER -> {
                        _isBackupOperationInProgress.value = false
                        _backupOperationStatusText.value = null
                        onNavigateToBeancountReview(com.pennywiseai.tracker.navigation.BeancountReview(uriString = uri.toString()))
                    }
                    DetectedBackupType.PENNYWISE_BACKUP -> {
                        _backupOperationStatusText.value = "Restoring backup data..."
                        importBackup(uri)
                    }
                    DetectedBackupType.UNKNOWN -> {
                        _isBackupOperationInProgress.value = false
                        _backupOperationStatusText.value = null
                        _importExportMessage.value = UiText.Plain("Could not read or recognize the selected file format.")
                    }
                }
            } catch (e: Exception) {
                _isBackupOperationInProgress.value = false
                _backupOperationStatusText.value = null
                _importExportMessage.value = UiText.Plain("Import failed: ${e.message}")
            }
        }
    }

    fun importBackup(uri: android.net.Uri, passphrase: String? = null) {
        viewModelScope.launch {
            _isBackupOperationInProgress.value = true
            _backupOperationStatusText.value = "Restoring backup data..."
            try {
                val result = backupImporter.importBackup(uri, ImportStrategy.MERGE, passphrase)
                when (result) {
                    is ImportResult.Success -> {
                        _isPassphrasePromptVisible.value = false
                        _pendingPassphraseUri.value = null
                        _isInvalidPassphraseAttempt.value = false
                        val counts = listOf(result.importedTransactions, result.importedCategories, result.skippedDuplicates)
                        _importExportMessage.value = if (result.skippedRows > 0 && result.skippedReceipts > 0) {
                            UiText.Plural(
                                R.plurals.settings_import_backup_success_skipped_rows_and_receipts,
                                result.skippedReceipts,
                                counts + result.skippedRows + result.skippedReceipts
                            )
                        } else if (result.skippedRows > 0) {
                            UiText.Res(R.string.settings_import_backup_success_with_skipped_rows, counts + result.skippedRows)
                        } else if (result.skippedReceipts > 0) {
                            UiText.Plural(R.plurals.settings_import_backup_success_skipped_receipts, result.skippedReceipts, counts + result.skippedReceipts)
                        } else {
                            UiText.Res(R.string.settings_import_backup_success, counts)
                        }
                    }
                    is ImportResult.RequiresPassphrase -> {
                        _pendingPassphraseUri.value = uri
                        _isPassphrasePromptVisible.value = true
                        _isInvalidPassphraseAttempt.value = result.isInvalidAttempt
                        _importExportMessage.value = null
                    }
                    is ImportResult.Error -> {
                        _isPassphrasePromptVisible.value = false
                        _pendingPassphraseUri.value = null
                        _importExportMessage.value = UiText.Res(R.string.settings_import_failed, listOf("${result.message}"))
                        Log.e("SettingsViewModel", "Import failed: ${result.message}")
                    }
                }
            } catch (e: Exception) {
                _isPassphrasePromptVisible.value = false
                _pendingPassphraseUri.value = null
                _importExportMessage.value = UiText.Res(R.string.settings_import_error, listOf("${e.message}"))
                Log.e("SettingsViewModel", "Import error", e)
            } finally {
                _isBackupOperationInProgress.value = false
                _backupOperationStatusText.value = null
            }
        }
    }

    fun onPassphraseEnteredForImport(enteredPassphrase: String) {
        _pendingPassphraseUri.value?.let { uri ->
            importBackup(uri, enteredPassphrase)
        }
    }

    fun onDismissPassphrasePrompt() {
        _isPassphrasePromptVisible.value = false
        _pendingPassphraseUri.value = null
        _isInvalidPassphraseAttempt.value = false
    }
    
    /**
     * Imports historical transactions from a CSV in PennyWise's own export format.
     * Free feature (onboarding/migration) — not gated behind Pro.
     */
    fun importCsv(uri: android.net.Uri) {
        viewModelScope.launch {
            _isBackupOperationInProgress.value = true
            try {
                when (val result = importCsvUseCase.execute(uri)) {
                    is com.pennywiseai.tracker.data.csv.ImportCsvUseCase.Result.Success -> {
                        _importExportMessage.value = if (result.failed > 0) {
                            UiText.Res(
                                R.string.settings_import_csv_success_with_failed_rows,
                                listOf(result.imported, result.skippedDuplicate, result.failed)
                            )
                        } else {
                            UiText.Res(R.string.settings_import_csv_success, listOf(result.imported, result.skippedDuplicate))
                        }
                    }
                    is com.pennywiseai.tracker.data.csv.ImportCsvUseCase.Result.Error -> {
                        _importExportMessage.value = UiText.Plain(result.message)
                        Log.e("SettingsViewModel", "CSV import failed: ${result.message}")
                    }
                }
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Res(R.string.settings_import_error, listOf("${e.message}"))
                Log.e("SettingsViewModel", "CSV import error", e)
            } finally {
                _isBackupOperationInProgress.value = false
            }
        }
    }

    fun clearImportExportMessage() {
        _importExportMessage.value = null
    }

    fun setScheduledFolderBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                val treeUri = userPreferencesRepository.getScheduledFolderBackupTreeUri()
                if (treeUri.isNullOrBlank()) {
                    currentFolderPickerAction = FolderPickerAction.ENABLE
                    _requestFolderPicker.value = true
                    return@launch
                }
                enableScheduledFolderBackup(treeUri)
            } else {
                userPreferencesRepository.setScheduledFolderBackupEnabled(false)
                scheduledFolderBackupScheduler.cancel()
                _importExportMessage.value = UiText.Res(R.string.settings_folder_backup_disabled)
            }
        }
    }

    fun requestChangeBackupFolder() {
        currentFolderPickerAction = FolderPickerAction.CHANGE
        _requestFolderPicker.value = true
    }

    fun onFolderPickerLaunched() {
        _requestFolderPicker.value = false
    }

    fun onBackupFolderSelected(uri: Uri) {
        viewModelScope.launch {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, flags)

                val treeUri = uri.toString()
                userPreferencesRepository.setScheduledFolderBackupTreeUri(treeUri)

                when (currentFolderPickerAction) {
                    FolderPickerAction.ENABLE -> enableScheduledFolderBackup(treeUri)
                    FolderPickerAction.CHANGE -> {
                        if (userPreferencesRepository.isScheduledFolderBackupEnabled()) {
                            scheduledFolderBackupScheduler.schedule()
                        }
                        backupToFolderNow(showSuccessMessage = true)
                    }
                }
            } catch (e: Exception) {
                _importExportMessage.value = UiText.Res(R.string.settings_folder_access_failed, listOf("${e.message}"))
                Log.e("SettingsViewModel", "Failed to persist backup folder", e)
            }
        }
    }

    fun backupToFolderNow(showSuccessMessage: Boolean = true) {
        viewModelScope.launch {
            performFolderBackup(showSuccessMessage)
        }
    }

    /** Writes a backup to the folder; returns how many receipts it left out, or null when it failed. */
    private suspend fun performFolderBackup(showSuccessMessage: Boolean): Int? {
        val treeUri = userPreferencesRepository.getScheduledFolderBackupTreeUri()
        if (treeUri.isNullOrBlank()) {
            _importExportMessage.value = UiText.Res(R.string.settings_folder_select_first)
            return null
        }

        if (!folderBackupWriter.canWriteToFolder(treeUri)) {
            _importExportMessage.value = UiText.Res(R.string.settings_folder_not_writable)
            return null
        }

        val includeReceipts = userPreferencesRepository.folderBackupIncludeReceipts.first()
        return when (val exportResult = backupExporter.exportBackup(includeReceipts = includeReceipts)) {
            is ExportResult.Success -> {
                val writeResult = try {
                    folderBackupWriter.writeBackup(treeUri, exportResult.file)
                } finally {
                    exportResult.file.delete()
                }
                when (writeResult) {
                    is FolderBackupWriter.Result.Success,
                    is FolderBackupWriter.Result.NameUnconfirmed -> {
                        userPreferencesRepository.recordScheduledFolderBackup(
                            System.currentTimeMillis(),
                            exportResult.skippedReceipts
                        )
                        if (showSuccessMessage) {
                            _importExportMessage.value = if (exportResult.skippedReceipts > 0) {
                                UiText.Plural(R.plurals.settings_folder_backup_saved_skipped_receipts, exportResult.skippedReceipts)
                            } else {
                                UiText.Res(R.string.settings_folder_backup_saved)
                            }
                        }
                        exportResult.skippedReceipts
                    }
                    is FolderBackupWriter.Result.Failure -> {
                        _importExportMessage.value = UiText.Plain(writeResult.message)
                        null
                    }
                }
            }
            is ExportResult.Error -> {
                _importExportMessage.value = UiText.Plain(exportResult.message)
                null
            }
        }
    }

    private suspend fun enableScheduledFolderBackup(treeUri: String) {
        if (!folderBackupWriter.canWriteToFolder(treeUri)) {
            _importExportMessage.value = UiText.Res(R.string.settings_folder_not_writable)
            return
        }

        userPreferencesRepository.setScheduledFolderBackupEnabled(true)
        scheduledFolderBackupScheduler.schedule()
        // Only claim success if the immediate backup actually wrote. On failure,
        // performFolderBackup has already surfaced the reason — don't clobber it.
        val skippedReceipts = performFolderBackup(showSuccessMessage = false) ?: return
        _importExportMessage.value = if (skippedReceipts > 0) {
            UiText.Plural(R.plurals.settings_folder_backup_enabled_skipped_receipts, skippedReceipts)
        } else {
            UiText.Res(R.string.settings_folder_backup_enabled)
        }
    }
    
    fun updateBaseCurrency(currency: String) {
        changeBaseCurrency { userPreferencesRepository.updateBaseCurrency(currency) }
    }

    /**
     * Applies the change straight away, keeping the budgets' numbers, then asks
     * whether to convert them. That's the user's call, not ours: someone correcting
     * a wrong currency typed their limits meaning the new one, and converting would
     * turn their 360 into 2.71. No rate, or leaving first, means the numbers stay.
     */
    private fun changeBaseCurrency(save: suspend () -> Unit) {
        val drops = budgetConversionDrops
        viewModelScope.launch {
            // NonCancellable: leaving Settings must not stop a pick the user just made.
            val (from, to) = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                baseCurrencyChange.withLock {
                    val from = userPreferencesRepository.baseCurrency.first()
                    save()
                    val to = userPreferencesRepository.baseCurrency.first()
                    if (to != from) {
                        budgetGroupRepository.moveBudgetsToCurrency(to, rate = null)
                        // The widgets' snapshots still carry the old currency.
                        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                    }
                    from to to
                }
            }
            if (to == from || drops != budgetConversionDrops) return@launch
            // A newer change replaces the question; a no-op must not lose it, so only here.
            budgetConversionJob?.cancel()
            _budgetConversionPrompt.value = null
            budgetConversionJob = launch {
                if (!budgetGroupRepository.hasActiveBudgets()) return@launch
                val rate = currencyConversionService.getExchangeRate(from, to) ?: return@launch
                _budgetConversionPrompt.value = BudgetConversionPrompt(from, to, rate)
            }
        }
    }

    /** The user left Settings, so the question is off, even one the save hasn't reached yet. */
    fun dropBudgetConversion() {
        budgetConversionDrops++
        budgetConversionJob?.cancel()
        _budgetConversionPrompt.value = null
    }

    fun resolveBudgetConversion(convert: Boolean) {
        val prompt = _budgetConversionPrompt.value ?: return
        _budgetConversionPrompt.value = null
        if (!convert) return
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                baseCurrencyChange.withLock {
                    // A newer pick may have saved while this question was still on screen.
                    if (userPreferencesRepository.baseCurrency.first() == prompt.to) {
                        budgetGroupRepository.moveBudgetsToCurrency(prompt.to, prompt.rate)
                    }
                }
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
            }
        }
    }

    fun updateNumberFormatStyle(style: NumberFormatStyle) {
        viewModelScope.launch {
            userPreferencesRepository.updateNumberFormatStyle(style)
        }
    }

    fun updateDateFormatStyle(style: DateFormatStyle) {
        viewModelScope.launch {
            userPreferencesRepository.updateDateFormatStyle(style)
            // Widgets store pre-formatted dates. Set the style before refreshing so
            // the worker doesn't race the app-level collector and render the old one.
            AppDates.dateFormatStyle = style
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun updateBudgetCycleStartDay(day: Int) {
        viewModelScope.launch {
            budgetGroupRepository.updateBudgetCycleStartDay(day)
        }
    }

    /**
     * Sets the main account and derives the default currency from it — unless the user
     * has already picked a currency explicitly, in which case that choice is kept.
     */
    fun setMainAccount(account: AccountBalanceEntity) {
        viewModelScope.launch {
            userPreferencesRepository.updateMainAccountKey(
                "${account.bankName}_${account.accountLast4}"
            )
        }
        val currency = CurrencyFormatter.resolveAccountCurrency(
            sourceType = account.sourceType,
            storedCurrency = account.currency,
            bankName = account.bankName
        )
        changeBaseCurrency { userPreferencesRepository.applyMainAccountCurrency(currency) }
    }
}

private const val BYTES_PER_MB = 1024L * 1024L

data class BudgetConversionPrompt(val from: String, val to: String, val rate: java.math.BigDecimal)

data class AiModelUiItem(
    val spec: Constants.AiModelSpec,
    val downloadState: DownloadState,
    val progressPercent: Int,
    val downloadedMB: Long,
    val totalMB: Long
)

enum class DownloadState {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    ERROR_INSUFFICIENT_SPACE
}

private enum class FolderPickerAction {
    ENABLE,
    CHANGE
}