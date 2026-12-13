package com.pennywiseai.tracker.presentation.applock

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.repository.AppLockRepository
import com.pennywiseai.tracker.domain.security.AppAuthManager
import com.pennywiseai.tracker.domain.security.AuthMethod
import com.pennywiseai.tracker.domain.security.BiometricAuthManager
import com.pennywiseai.tracker.domain.security.BiometricCapability
import com.pennywiseai.tracker.domain.security.PinVerificationResult
import com.pennywiseai.tracker.ui.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AppLockViewModel @Inject constructor(
    private val appLockRepository: AppLockRepository,
    val biometricAuthManager: BiometricAuthManager,
    val appAuthManager: AppAuthManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(AppLockUiState())
    val uiState: StateFlow<AppLockUiState> = _uiState.asStateFlow()

    init {
        observeAppLockState()
        checkBiometricCapability()
    }

    private fun observeAppLockState() {
        combine(
            appLockRepository.isAppLockEnabled,
            appLockRepository.timeoutMinutes,
            appLockRepository.shouldLockAppFlow(),
            appLockRepository.unlockedOnScreen,
            appAuthManager.authMethodFlow
        ) { isEnabled, timeoutMinutes, shouldLock, unlockedOnScreen, authMethod ->
            _uiState.update {
                it.copy(
                    isLockEnabled = isEnabled,
                    timeoutMinutes = timeoutMinutes,
                    isLocked = shouldLock && isEnabled,
                    unlockedOnScreen = unlockedOnScreen,
                    authMethod = authMethod,
                    isCustomPinSet = appAuthManager.isCustomPinSet(),
                    customPinLength = appAuthManager.getCustomPinLength(),
                    checks = it.checks + 1
                )
            }
        }
            .launchIn(viewModelScope)
    }

    private fun checkBiometricCapability() {
        val capability = biometricAuthManager.canAuthenticate()
        _uiState.update {
            it.copy(
                biometricCapability = capability,
                canUseBiometric = capability == BiometricCapability.Available
            )
        }
    }

    /**
     * Called when authentication succeeds
     */
    fun onAuthenticationSuccess() {
        viewModelScope.launch {
            appLockRepository.updateAuthTimestamp()
            _uiState.update {
                it.copy(
                    isLocked = false,
                    authenticationError = null,
                    authenticationSucceeded = true
                )
            }
        }
    }

    /**
     * Reset authentication succeeded flag after navigation
     */
    fun resetAuthenticationSucceeded() {
        _uiState.update { it.copy(authenticationSucceeded = false) }
    }

    /**
     * Called when authentication fails
     */
    fun onAuthenticationError(errorMessage: String) {
        _uiState.update { it.copy(authenticationError = UiText.Plain(errorMessage)) }
    }

    /**
     * Called when authentication fails (wrong fingerprint, etc.)
     */
    fun onAuthenticationFailed() {
        _uiState.update { it.copy(authenticationError = UiText.Res(R.string.applock_auth_failed)) }
    }

    /**
     * Verify Custom PIN directly from AppLockScreen keypad
     */
    suspend fun verifyCustomPin(candidate: String): PinVerificationResult {
        val result = appAuthManager.verifyCustomPin(candidate)
        if (result is PinVerificationResult.Success) {
            onAuthenticationSuccess()
        }
        return result
    }

    /**
     * Disable app lock after system authentication (always uses system biometric/device credential)
     */
    fun disableAppLockWithAuth(
        activity: FragmentActivity,
        onSuccess: () -> Unit = {}
    ) {
        biometricAuthManager.authenticate(
            activity = activity,
            title = activity.getString(R.string.settings_app_lock_title),
            subtitle = activity.getString(R.string.applock_prompt_subtitle),
            onSuccess = {
                setAppLockEnabled(false)
                appAuthManager.clearCustomPin()
                viewModelScope.launch {
                    appAuthManager.setAuthMethod(AuthMethod.DEVICE_CREDENTIAL)
                }
                onSuccess()
            },
            onError = { /* Keep enabled */ },
            onFailed = { /* Keep enabled */ },
            onCancel = { /* Keep enabled */ },
            onNoScreenLock = {
                setAppLockEnabled(false)
                appAuthManager.clearCustomPin()
                viewModelScope.launch {
                    appAuthManager.setAuthMethod(AuthMethod.DEVICE_CREDENTIAL)
                }
                onSuccess()
            }
        )
    }

    /**
     * Authenticate before deleting all transactions.
     * Always requires mandatory biometric / device credential authentication (fingerprint or phone PIN).
     * If the app is locked with custom PIN AND income/investments are hidden, custom PIN is requested first.
     */
    fun authenticateForDataDeletion(
        activity: FragmentActivity,
        isIncomeHiddenByDefault: Boolean,
        onSuccess: () -> Unit
    ) {
        val currentState = uiState.value
        val isSensitiveDataCurrentlyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
        val requiresCustomPin = currentState.authMethod == AuthMethod.CUSTOM_PIN &&
            currentState.isCustomPinSet &&
            isIncomeHiddenByDefault &&
            isSensitiveDataCurrentlyLocked

        val runBiometricAuth = {
            biometricAuthManager.authenticate(
                activity = activity,
                title = activity.getString(R.string.settings_delete_all_dialog_title),
                subtitle = activity.getString(R.string.applock_prompt_subtitle),
                onSuccess = onSuccess,
                onError = { /* Auth failed */ },
                onFailed = { /* Auth failed */ },
                onCancel = { /* Auth cancelled */ }
            )
        }

        if (requiresCustomPin) {
            appAuthManager.requestPinPrompt(
                title = activity.getString(R.string.settings_delete_all_dialog_title),
                subtitle = activity.getString(R.string.applock_prompt_subtitle),
                onSuccess = runBiometricAuth
            )
        } else {
            runBiometricAuth()
        }
    }

    /**
     * Authenticate before disabling privacy lock (income/investments lock) using currently set Unlock Method
     */
    fun disableIncomeLockWithAuth(
        activity: FragmentActivity,
        onSuccess: () -> Unit
    ) {
        appAuthManager.authenticate(
            activity = activity,
            title = activity.getString(R.string.settings_hide_income_by_default_title),
            subtitle = activity.getString(R.string.applock_prompt_subtitle),
            onSuccess = onSuccess,
            onError = { /* Keep enabled */ },
            onFailed = { /* Keep enabled */ },
            onCancel = { /* Keep enabled */ },
            onNoScreenLock = onSuccess
        )
    }

    /**
     * Clear authentication error
     */
    fun clearAuthError() {
        _uiState.update { it.copy(authenticationError = null) }
    }

    /**
     * Enable or disable app lock
     */
    fun setAppLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            appLockRepository.setAppLockEnabled(enabled)
        }
    }

    /**
     * Set timeout in minutes (0 = immediately)
     */
    fun setTimeoutMinutes(minutes: Int) {
        viewModelScope.launch {
            appLockRepository.setTimeoutMinutes(minutes)
        }
    }

    /**
     * Manually lock the app (used when app goes to background)
     */
    fun lockApp() {
        viewModelScope.launch {
            val shouldLock = appLockRepository.shouldLockApp()
            _uiState.update { it.copy(isLocked = shouldLock, checks = it.checks + 1) }
        }
    }

    /**
     * Refresh lock state (check if app should be locked)
     */
    fun refreshLockState() {
        viewModelScope.launch {
            val shouldLock = appLockRepository.shouldLockApp()
            _uiState.update { it.copy(isLocked = shouldLock, checks = it.checks + 1) }
        }
    }

    /**
     * Trigger authentication
     * This must be called with a FragmentActivity from the UI layer
     */
    fun triggerAuthentication(activity: FragmentActivity, onNoScreenLockNotice: () -> Unit = {}) {
        appAuthManager.authenticate(
            activity = activity,
            title = activity.getString(R.string.applock_prompt_title),
            subtitle = activity.getString(R.string.applock_prompt_subtitle),
            description = activity.getString(R.string.applock_prompt_description),
            onSuccess = { onAuthenticationSuccess() },
            onError = { error -> onAuthenticationError(error) },
            onFailed = { onAuthenticationFailed() },
            onNoScreenLock = {
                viewModelScope.launch {
                    if (appLockRepository.claimNoScreenLockNotice()) onNoScreenLockNotice()
                    onAuthenticationSuccess()
                }
            }
        )
    }
}

data class AppLockUiState(
    val checks: Int = 0,
    val isLockEnabled: Boolean = false,
    val isLocked: Boolean = false,
    val unlockedOnScreen: Boolean = false,
    val timeoutMinutes: Int = 1,
    val canUseBiometric: Boolean = false,
    val biometricCapability: BiometricCapability = BiometricCapability.Unknown,
    val authenticationError: UiText? = null,
    val authenticationSucceeded: Boolean = false,
    val authMethod: AuthMethod = AuthMethod.DEVICE_CREDENTIAL,
    val isCustomPinSet: Boolean = false,
    val customPinLength: Int = 4
)
