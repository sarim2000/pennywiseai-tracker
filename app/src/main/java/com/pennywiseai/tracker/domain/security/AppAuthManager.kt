package com.pennywiseai.tracker.domain.security

import androidx.fragment.app.FragmentActivity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.utils.AmountPrivacy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

enum class AuthMethod {
    DEVICE_CREDENTIAL,
    CUSTOM_PIN
}

data class PinPromptRequest(
    val title: String,
    val subtitle: String? = null,
    val onSuccess: () -> Unit,
    val onCancel: () -> Unit = {}
)

@Singleton
class AppAuthManager @Inject constructor(
    private val biometricAuthManager: BiometricAuthManager,
    private val customPinSecurityManager: CustomPinSecurityManager,
    private val userPreferencesRepository: UserPreferencesRepository
) {
    internal var scope: CoroutineScope = CoroutineScope(Dispatchers.Default)

    val authMethodFlow: Flow<AuthMethod> = userPreferencesRepository.authMethod.map {
        try {
            AuthMethod.valueOf(it)
        } catch (_: Exception) {
            AuthMethod.DEVICE_CREDENTIAL
        }
    }

    private val _pinPromptRequest = MutableStateFlow<PinPromptRequest?>(null)
    val pinPromptRequest: StateFlow<PinPromptRequest?> = _pinPromptRequest.asStateFlow()

    fun getAuthMethod(): AuthMethod {
        return runBlocking {
            try {
                AuthMethod.valueOf(userPreferencesRepository.authMethod.first())
            } catch (_: Exception) {
                AuthMethod.DEVICE_CREDENTIAL
            }
        }
    }

    suspend fun setAuthMethod(method: AuthMethod) {
        userPreferencesRepository.setAuthMethod(method.name)
    }

    fun isCustomPinSet(): Boolean = customPinSecurityManager.isPinSet()

    fun getCustomPinLength(): Int = customPinSecurityManager.getPinLength()

    suspend fun verifyCustomPin(pin: String): PinVerificationResult = customPinSecurityManager.verifyPin(pin)

    suspend fun setCustomPin(pin: String): Boolean = customPinSecurityManager.setPin(pin)

    fun clearCustomPin() = customPinSecurityManager.clearPin()

    fun requestPinPrompt(
        title: String,
        subtitle: String? = null,
        onSuccess: () -> Unit,
        onCancel: () -> Unit = {}
    ) {
        _pinPromptRequest.value = PinPromptRequest(
            title = title,
            subtitle = subtitle,
            onSuccess = onSuccess,
            onCancel = onCancel
        )
    }

    fun dismissPinPrompt() {
        val req = _pinPromptRequest.value
        _pinPromptRequest.value = null
        req?.onCancel?.invoke()
    }

    fun onPinPromptSuccess() {
        val req = _pinPromptRequest.value
        _pinPromptRequest.value = null
        req?.onSuccess?.invoke()
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String = "",
        description: String = "",
        onSuccess: () -> Unit,
        onError: (String) -> Unit = {},
        onFailed: () -> Unit = {},
        onCancel: () -> Unit = {},
        onNoScreenLock: () -> Unit = onSuccess
    ) {
        scope.launch {
            val isLockSensitiveDataEnabled = userPreferencesRepository.isIncomeHiddenByDefault.first()
            val isSensitiveDataCurrentlyLocked = AmountPrivacy.shouldMaskIncome(isLockSensitiveDataEnabled)

            val method = if (isLockSensitiveDataEnabled && isSensitiveDataCurrentlyLocked) {
                try {
                    AuthMethod.valueOf(userPreferencesRepository.authMethod.first())
                } catch (_: Exception) {
                    AuthMethod.DEVICE_CREDENTIAL
                }
            } else {
                AuthMethod.DEVICE_CREDENTIAL
            }

            if (method == AuthMethod.CUSTOM_PIN) {
                if (!customPinSecurityManager.isPinSet()) {
                    // Fall back to biometric/screen lock if custom PIN is not yet set
                    activity.runOnUiThread {
                        biometricAuthManager.authenticate(
                            activity = activity,
                            title = title,
                            subtitle = subtitle,
                            description = description,
                            onSuccess = onSuccess,
                            onError = onError,
                            onFailed = onFailed,
                            onCancel = onCancel,
                            onNoScreenLock = onNoScreenLock
                        )
                    }
                } else {
                    activity.runOnUiThread {
                        requestPinPrompt(
                            title = title,
                            subtitle = subtitle.ifEmpty { null },
                            onSuccess = onSuccess,
                            onCancel = onCancel
                        )
                    }
                }
            } else {
                activity.runOnUiThread {
                    biometricAuthManager.authenticate(
                        activity = activity,
                        title = title,
                        subtitle = subtitle,
                        description = description,
                        onSuccess = onSuccess,
                        onError = onError,
                        onFailed = onFailed,
                        onCancel = onCancel,
                        onNoScreenLock = onNoScreenLock
                    )
                }
            }
        }
    }

    /**
     * Directly authenticates using device credentials (biometrics or device screen lock PIN/pattern/password),
     * bypassing the app-specific custom PIN. Used when app-specific 'Lock Sensitive Data' is disabled
     * but system-level security (e.g. Data & Backup screen) is required.
     */
    fun authenticateDeviceCredential(
        activity: FragmentActivity,
        title: String,
        subtitle: String = "",
        description: String = "",
        onSuccess: () -> Unit,
        onError: (String) -> Unit = {},
        onFailed: () -> Unit = {},
        onCancel: () -> Unit = {},
        onNoScreenLock: () -> Unit = onSuccess
    ) {
        activity.runOnUiThread {
            biometricAuthManager.authenticate(
                activity = activity,
                title = title,
                subtitle = subtitle,
                description = description,
                onSuccess = onSuccess,
                onError = onError,
                onFailed = onFailed,
                onCancel = onCancel,
                onNoScreenLock = onNoScreenLock
            )
        }
    }
}
