package com.pennywiseai.tracker.presentation.settings.email

import android.content.Context
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.client.EmailBridgeClient
import com.pennywiseai.tracker.email.data.AccountConnectionCoordinator
import com.pennywiseai.tracker.email.data.ActiveConnectionSummary
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.idle.ImapIdleService
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailBridgeConfigSnapshot
import com.pennywiseai.tracker.email.model.EmailScanPeriodConfig
import com.pennywiseai.tracker.email.model.EmailSyncStatus
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.model.ImapConfigSnapshot
import com.pennywiseai.tracker.email.model.NtfyConfigSnapshot
import com.pennywiseai.tracker.email.sync.EmailRescanWorker
import com.pennywiseai.tracker.email.sync.EmailSyncManager
import com.pennywiseai.tracker.worker.OptimizedSmsReaderWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class EmailSyncUiState(
    val connection: ActiveConnectionSummary = ActiveConnectionSummary(
        mode = ConnectionMode.NONE,
        accountEmail = null,
        hasGmailScope = false,
        isDriveAvailable = false
    ),
    val defaultOAuthClientId: String = GoogleDriveOAuthManager.DEFAULT_CLIENT_ID,
    val customOAuthClientId: String? = null,
    val imapConfig: ImapConfigSnapshot = ImapConfigSnapshot(),
    val bridgeConfig: EmailBridgeConfigSnapshot = EmailBridgeConfigSnapshot(),
    val ntfyConfig: NtfyConfigSnapshot = NtfyConfigSnapshot(),
    val syncStrategy: EmailSyncStrategy = EmailSyncStrategy.DIRECT_POLLING,
    val pollingIntervalMinutes: Int = EmailPreferencesStore.DEFAULT_POLLING_MINUTES,
    val syncOnAppOpen: Boolean = true,
    val emailScanPeriod: EmailScanPeriodConfig = EmailScanPeriodConfig(),
    val syncStatus: EmailSyncStatus = EmailSyncStatus(),
    val isIdleServiceRunning: Boolean = false,
    val isBusy: Boolean = false,
    val isVerifyingImap: Boolean = false,
    val statusMessage: String? = null,
    val isStatusError: Boolean = false
)

@HiltViewModel
class EmailSyncViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val coordinator: AccountConnectionCoordinator,
    private val oAuthManager: GoogleDriveOAuthManager,
    private val preferencesStore: EmailPreferencesStore,
    private val emailSyncManager: EmailSyncManager,
    private val bridgeClient: EmailBridgeClient
) : ViewModel() {

    private val _uiState = MutableStateFlow(EmailSyncUiState())
    val uiState: StateFlow<EmailSyncUiState> = _uiState.asStateFlow()

    private val _toastMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastMessages: SharedFlow<String> = _toastMessages.asSharedFlow()

    private val _syncWorkInfo = MutableStateFlow<WorkInfo?>(null)
    val syncWorkInfo: StateFlow<WorkInfo?> = _syncWorkInfo.asStateFlow()

    private val _isSyncProgressVisible = MutableStateFlow(false)
    val isSyncProgressVisible: StateFlow<Boolean> = _isSyncProgressVisible.asStateFlow()

    private val workLiveData by lazy {
        WorkManager.getInstance(appContext).getWorkInfosByTagLiveData(EmailRescanWorker.WORK_NAME)
    }
    private var activeWorkId: java.util.UUID? = null
    private val workObserver = Observer<List<WorkInfo>> { infos ->
        val tracked = activeWorkId?.let { id -> infos.firstOrNull { it.id == id } } ?: return@Observer
        _syncWorkInfo.value = tracked
        when (tracked.state) {
            WorkInfo.State.SUCCEEDED -> {
                activeWorkId = null
                _isSyncProgressVisible.value = false
                _uiState.update { it.copy(isBusy = false) }
                val count = tracked.outputData.getInt(OptimizedSmsReaderWorker.PROGRESS_SAVED, 0)
                _toastMessages.tryEmit("Sync Complete! $count new email(s).")
            }
            WorkInfo.State.FAILED,
            WorkInfo.State.CANCELLED,
            WorkInfo.State.BLOCKED -> {
                activeWorkId = null
                _isSyncProgressVisible.value = false
                _uiState.update { it.copy(isBusy = false) }
                val err = tracked.outputData.getString(EmailRescanWorker.KEY_ERROR)
                if (!err.isNullOrBlank()) {
                    setMessage(err, isError = true)
                }
            }
            WorkInfo.State.ENQUEUED,
            WorkInfo.State.RUNNING -> {
                _isSyncProgressVisible.value = true
                _uiState.update { it.copy(isBusy = true) }
            }
        }
    }

    init {
        viewModelScope.launch {
            combine(
                coordinator.activeConnectionFlow,
                oAuthManager.customClientIdFlow,
                preferencesStore.imapConfigFlow,
                preferencesStore.bridgeConfigFlow,
                preferencesStore.ntfyConfigFlow
            ) { connection, customClientId, imapConfig, bridgeConfig, ntfyConfig ->
                AccountSlice(connection, customClientId, imapConfig, bridgeConfig, ntfyConfig)
            }.collect { slice ->
                _uiState.update {
                    it.copy(
                        connection = slice.connection,
                        customOAuthClientId = slice.customClientId,
                        imapConfig = slice.imapConfig,
                        bridgeConfig = slice.bridgeConfig,
                        ntfyConfig = slice.ntfyConfig
                    )
                }
            }
        }

        viewModelScope.launch {
            combine(
                preferencesStore.syncStrategyFlow,
                preferencesStore.pollingIntervalMinutesFlow,
                preferencesStore.syncOnAppOpenFlow,
                preferencesStore.emailScanPeriodFlow,
                preferencesStore.syncStatusFlow
            ) { strategy, intervalMin, onAppOpen, scanPeriod, status ->
                SyncSlice(strategy, intervalMin, onAppOpen, scanPeriod, status)
            }.collect { slice ->
                _uiState.update {
                    it.copy(
                        syncStrategy = slice.strategy,
                        pollingIntervalMinutes = slice.intervalMin,
                        syncOnAppOpen = slice.onAppOpen,
                        emailScanPeriod = slice.scanPeriod,
                        syncStatus = slice.status
                    )
                }
            }
        }

        viewModelScope.launch {
            ImapIdleService.isRunningFlow.collect { running ->
                _uiState.update { it.copy(isIdleServiceRunning = running) }
            }
        }
    }

    fun connectGoogleOAuth(context: Context, clientIdOverride: String? = null) {
        viewModelScope.launch {
            try {
                if (clientIdOverride != null) {
                    oAuthManager.setCustomClientId(clientIdOverride)
                }
                val intent = oAuthManager.createAuthorizationIntent(
                    scopes = GoogleDriveOAuthManager.DEFAULT_COMBINED_SCOPES
                )
                context.startActivity(intent)
            } catch (e: Exception) {
                setMessage(e.message ?: "Failed to start Google OAuth sign-in", isError = true)
            }
        }
    }

    fun disconnectGoogleOAuth() {
        viewModelScope.launch {
            coordinator.disconnectGoogleOAuth()
            _toastMessages.tryEmit("Disconnected Google account")
        }
    }

    fun connectImap(
        email: String,
        password: String,
        host: String,
        portText: String,
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            val port = portText.trim().toIntOrNull() ?: ImapConfigSnapshot.DEFAULT_IMAP_PORT
            _uiState.update { it.copy(isBusy = true, isVerifyingImap = true, statusMessage = null) }
            val result = coordinator.connectImap(
                email = email,
                plainPassword = password.ifEmpty { null },
                host = host,
                port = port
            )
            _uiState.update { it.copy(isBusy = false, isVerifyingImap = false) }
            if (result.isSuccess) {
                _toastMessages.tryEmit("IMAP verified and saved securely")
                onSuccess()
            } else {
                setMessage(
                    result.exceptionOrNull()?.message ?: "Failed to verify IMAP credentials",
                    isError = true
                )
            }
        }
    }

    fun disconnectImap() {
        viewModelScope.launch {
            coordinator.disconnectImap()
            setMessage("IMAP credentials cleared", isError = false)
        }
    }

    fun selectSyncStrategy(strategy: EmailSyncStrategy) {
        viewModelScope.launch {
            val hasImap = _uiState.value.connection.isImapConnected ||
                (_uiState.value.imapConfig.hasPassword && _uiState.value.imapConfig.email.isNotBlank())
            if (strategy == EmailSyncStrategy.IMAP_IDLE && !hasImap) {
                setMessage("Direct IMAP IDLE requires saved IMAP + App Password credentials", isError = true)
                return@launch
            }
            preferencesStore.setSyncStrategy(strategy)
        }
    }

    fun setPollingIntervalMinutes(minutes: Int) {
        viewModelScope.launch {
            preferencesStore.setPollingIntervalMinutes(minutes)
        }
    }

    fun setSyncOnAppOpen(enabled: Boolean) {
        viewModelScope.launch {
            preferencesStore.setSyncOnAppOpen(enabled)
        }
    }

    fun updateEmailScanMonths(months: Int) {
        viewModelScope.launch {
            preferencesStore.setEmailScanMonths(months)
        }
    }

    fun updateEmailScanAllTime(allTime: Boolean) {
        viewModelScope.launch {
            preferencesStore.setEmailScanAllTime(allTime)
        }
    }

    fun updateEmailScanCustomDate(dateMillis: Long?) {
        viewModelScope.launch {
            preferencesStore.setEmailScanCustomDate(dateMillis)
        }
    }

    fun saveBridgeConfig(baseUrl: String, bearerToken: String, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            val trimmed = baseUrl.trim()
            if (trimmed.isNotBlank()) {
                val valid = runCatching { EmailBridgeClient.validateAndNormalizeUrl(trimmed) }
                if (valid.isFailure) {
                    setMessage(valid.exceptionOrNull()?.message ?: "Invalid Email Bridge URL", isError = true)
                    return@launch
                }
            }
            preferencesStore.saveBridgeConfig(trimmed, bearerToken.ifBlank { null })
            _toastMessages.tryEmit("Email Bridge settings saved")
            onSaved()
        }
    }

    fun clearBridgeToken() {
        viewModelScope.launch {
            preferencesStore.clearBridgeToken()
            setMessage("Email Bridge bearer token cleared", isError = false)
        }
    }

    fun testBridge(baseUrl: String, unsavedToken: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = null) }
            val tokenToUse = unsavedToken.ifBlank { preferencesStore.readBridgeToken() }
            val result = bridgeClient.testHealth(baseUrl, tokenToUse)
            _uiState.update { it.copy(isBusy = false) }
            if (result.isSuccess) {
                setMessage("Email Bridge reachable: ${result.getOrNull()}", isError = false)
            } else {
                setMessage(result.exceptionOrNull()?.message ?: "Email Bridge check failed", isError = true)
            }
        }
    }

    fun saveNtfyConfig(topic: String, secret: String, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            preferencesStore.saveNtfyConfig(topic, secret.ifBlank { null })
            setMessage("ntfy settings saved", isError = false)
            onSaved()
        }
    }

    fun clearNtfySecret() {
        viewModelScope.launch {
            preferencesStore.clearNtfySecret()
            setMessage("ntfy secret cleared", isError = false)
        }
    }

    fun syncNow(forceResync: Boolean = false) {
        _uiState.update { it.copy(isBusy = true, statusMessage = null) }
        val mode = if (forceResync) {
            EmailRescanWorker.MODE_FORCE_RESYNC
        } else {
            EmailRescanWorker.MODE_INCREMENTAL_SYNC
        }
        val request = OneTimeWorkRequestBuilder<EmailRescanWorker>()
            .setInputData(workDataOf(EmailRescanWorker.KEY_MODE to mode))
            .addTag(EmailRescanWorker.WORK_NAME)
            .build()
        activeWorkId = request.id
        _isSyncProgressVisible.value = true
        workLiveData.removeObserver(workObserver)
        workLiveData.observeForever(workObserver)
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            EmailRescanWorker.WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun cancelSyncNow() {
        WorkManager.getInstance(appContext).cancelUniqueWork(EmailRescanWorker.WORK_NAME)
        activeWorkId = null
        _isSyncProgressVisible.value = false
        _uiState.update { it.copy(isBusy = false) }
    }

    fun dismissSyncProgress() {
        _isSyncProgressVisible.value = false
    }

    override fun onCleared() {
        workLiveData.removeObserver(workObserver)
        super.onCleared()
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun setMessage(message: String, isError: Boolean) {
        _uiState.update { it.copy(statusMessage = message, isStatusError = isError) }
    }

    private data class AccountSlice(
        val connection: ActiveConnectionSummary,
        val customClientId: String?,
        val imapConfig: ImapConfigSnapshot,
        val bridgeConfig: EmailBridgeConfigSnapshot,
        val ntfyConfig: NtfyConfigSnapshot
    )

    private data class SyncSlice(
        val strategy: EmailSyncStrategy,
        val intervalMin: Int,
        val onAppOpen: Boolean,
        val scanPeriod: EmailScanPeriodConfig,
        val status: EmailSyncStatus
    )
}
