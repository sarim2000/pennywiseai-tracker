package com.pennywiseai.tracker.presentation.applock

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.security.AuthMethod
import com.pennywiseai.tracker.domain.security.CustomPinSecurityManager
import com.pennywiseai.tracker.domain.security.PinVerificationResult
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.security.CustomPinKeypad
import com.pennywiseai.tracker.ui.components.security.PinDotsIndicator
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.presentation.applock.AppLockViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLockScreen(
    onUnlocked: () -> Unit,
    viewModel: AppLockViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var enteredPin by remember { mutableStateOf("") }
    var isVerifying by remember { mutableStateOf(false) }
    var isPinError by remember { mutableStateOf(false) }
    var pinErrorMessage by remember { mutableStateOf<String?>(null) }

    // Prevent back navigation when app is locked
    BackHandler(enabled = true) {
        // Do nothing - user must authenticate to proceed
    }

    // Auto-trigger biometric authentication when screen is shown IF method is DEVICE_CREDENTIAL
    LaunchedEffect(uiState.authMethod, uiState.isCustomPinSet) {
        if (uiState.authMethod == AuthMethod.DEVICE_CREDENTIAL || !uiState.isCustomPinSet) {
            if (context is FragmentActivity) {
                triggerAuthentication(context, viewModel)
            }
        }
    }

    // Navigate away only on explicit authentication success
    LaunchedEffect(uiState.authenticationSucceeded) {
        if (uiState.authenticationSucceeded) {
            viewModel.resetAuthenticationSucceeded()
            onUnlocked()
        }
    }

    fun submitPin(pin: String) {
        if (isVerifying) return
        isVerifying = true
        coroutineScope.launch {
            val result = viewModel.verifyCustomPin(pin)
            isVerifying = false
            when (result) {
                is PinVerificationResult.Success -> {
                    // Handled via uiState.authenticationSucceeded
                }
                is PinVerificationResult.Incorrect -> {
                    isPinError = true
                    pinErrorMessage = "Incorrect PIN (${result.remainingAttempts} attempts remaining)"
                    delay(500)
                    enteredPin = ""
                    isPinError = false
                }
                is PinVerificationResult.LockedOut -> {
                    isPinError = true
                    pinErrorMessage = "Locked out. Try again in ${result.remainingSeconds}s"
                    delay(500)
                    enteredPin = ""
                    isPinError = false
                }
                is PinVerificationResult.NoPinSet -> {
                    pinErrorMessage = "No PIN set"
                }
                is PinVerificationResult.Error -> {
                    pinErrorMessage = result.message
                }
            }
        }
    }

    PennyWiseScaffold(
        modifier = modifier,
        transparentTopBar = true
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Lock icon
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.applock_icon_cd),
                    modifier = Modifier.size(if (uiState.authMethod == AuthMethod.CUSTOM_PIN && uiState.isCustomPinSet) 56.dp else 100.dp),
                    tint = MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.height(Spacing.sm))

                // Title
                Text(
                    text = stringResource(R.string.applock_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(Spacing.xs))

                // Description
                Text(
                    text = if (uiState.authMethod == AuthMethod.CUSTOM_PIN && uiState.isCustomPinSet) {
                        "Enter your custom PIN to unlock"
                    } else {
                        stringResource(R.string.applock_subtitle)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(Spacing.md))

                if (uiState.authMethod == AuthMethod.CUSTOM_PIN && uiState.isCustomPinSet) {
                    // PIN Dots
                    PinDotsIndicator(
                        enteredLength = enteredPin.length,
                        maxDigits = uiState.customPinLength,
                        isError = isPinError
                    )

                    if (isVerifying) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Unlocking...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else if (pinErrorMessage != null) {
                        Text(
                            text = pinErrorMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    } else {
                        Spacer(modifier = Modifier.height(20.dp))
                    }

                    // Keypad
                    CustomPinKeypad(
                        enabled = !isVerifying,
                        onDigitClick = { digit ->
                            if (!isVerifying && enteredPin.length < uiState.customPinLength) {
                                val next = enteredPin + digit
                                enteredPin = next
                                pinErrorMessage = null
                                if (next.length == uiState.customPinLength) {
                                    submitPin(next)
                                }
                            }
                        },
                        onBackspaceClick = {
                            if (!isVerifying && enteredPin.isNotEmpty()) {
                                enteredPin = enteredPin.dropLast(1)
                                pinErrorMessage = null
                            }
                        },
                        onSubmitClick = {
                            if (!isVerifying && enteredPin.length in CustomPinSecurityManager.MIN_PIN_LENGTH..CustomPinSecurityManager.MAX_PIN_LENGTH) {
                                submitPin(enteredPin)
                            }
                        },
                        canSubmit = !isVerifying && enteredPin.length in CustomPinSecurityManager.MIN_PIN_LENGTH..CustomPinSecurityManager.MAX_PIN_LENGTH
                    )

                    // Optional biometric fallback
                    if (uiState.canUseBiometric) {
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        TextButton(
                            onClick = {
                                if (context is FragmentActivity) {
                                    triggerAuthentication(context, viewModel)
                                }
                            }
                        ) {
                            Text("Use Biometric Unlock")
                        }
                    }
                } else {
                    // Device Lock (Biometric / Phone PIN)
                    Spacer(modifier = Modifier.height(Spacing.lg))

                    if (uiState.authenticationError != null) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = uiState.authenticationError!!.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(Spacing.md),
                                textAlign = TextAlign.Center
                            )
                        }
                        Spacer(modifier = Modifier.height(Spacing.md))
                    }

                    Button(
                        onClick = {
                            if (context is FragmentActivity) {
                                viewModel.clearAuthError()
                                triggerAuthentication(context, viewModel)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.applock_unlock))
                    }
                }

                Spacer(modifier = Modifier.height(Spacing.sm))

                // Privacy note
                Text(
                    text = when (uiState.timeoutMinutes) {
                        0 -> stringResource(R.string.applock_protected_immediate)
                        else -> pluralStringResource(
                            R.plurals.applock_protected_timeout,
                            uiState.timeoutMinutes,
                            uiState.timeoutMinutes
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun triggerAuthentication(
    activity: FragmentActivity,
    viewModel: AppLockViewModel
) {
    val appContext = activity.applicationContext
    viewModel.triggerAuthentication(activity) {
        Toast.makeText(appContext, R.string.applock_no_screen_lock_notice, Toast.LENGTH_LONG).show()
    }
}
