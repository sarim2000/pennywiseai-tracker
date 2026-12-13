package com.pennywiseai.tracker.ui.components.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.domain.security.AppAuthManager
import com.pennywiseai.tracker.domain.security.CustomPinSecurityManager
import com.pennywiseai.tracker.domain.security.PinVerificationResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class PinSetupStep {
    ENTER_CURRENT,
    ENTER_NEW,
    CONFIRM_NEW
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetCustomPinSheet(
    appAuthManager: AppAuthManager,
    onPinSetSuccess: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    @Suppress("DEPRECATION")
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
) {
    val coroutineScope = rememberCoroutineScope()
    val isChanging = remember { appAuthManager.isCustomPinSet() }

    var currentStep by remember {
        mutableStateOf(if (isChanging) PinSetupStep.ENTER_CURRENT else PinSetupStep.ENTER_NEW)
    }

    var enteredCurrentPin by remember { mutableStateOf("") }
    var enteredNewPin by remember { mutableStateOf("") }
    var enteredConfirmPin by remember { mutableStateOf("") }
    var targetLength by remember { mutableIntStateOf(0) }

    var isProcessing by remember { mutableStateOf(false) }
    var isError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val currentInput = when (currentStep) {
        PinSetupStep.ENTER_CURRENT -> enteredCurrentPin
        PinSetupStep.ENTER_NEW -> enteredNewPin
        PinSetupStep.CONFIRM_NEW -> enteredConfirmPin
    }

    val displayTitle = when (currentStep) {
        PinSetupStep.ENTER_CURRENT -> "Enter Current PIN"
        PinSetupStep.ENTER_NEW -> if (isChanging) "Enter New PIN" else "Set Custom PIN"
        PinSetupStep.CONFIRM_NEW -> "Confirm New PIN"
    }

    val displaySubtitle = when (currentStep) {
        PinSetupStep.ENTER_CURRENT -> "Verify your current app PIN to continue"
        PinSetupStep.ENTER_NEW -> "Choose a 4 to 6 digit numeric PIN"
        PinSetupStep.CONFIRM_NEW -> "Re-enter the same PIN to confirm"
    }

    fun handleAdvance() {
        if (isProcessing) return
        when (currentStep) {
            PinSetupStep.ENTER_CURRENT -> {
                isProcessing = true
                coroutineScope.launch {
                    val res = appAuthManager.verifyCustomPin(enteredCurrentPin)
                    isProcessing = false
                    if (res is PinVerificationResult.Success) {
                        currentStep = PinSetupStep.ENTER_NEW
                        errorMessage = null
                        isError = false
                    } else {
                        isError = true
                        errorMessage = "Incorrect current PIN"
                        delay(500)
                        enteredCurrentPin = ""
                        isError = false
                    }
                }
            }
            PinSetupStep.ENTER_NEW -> {
                if (enteredNewPin.length in CustomPinSecurityManager.MIN_PIN_LENGTH..CustomPinSecurityManager.MAX_PIN_LENGTH) {
                    targetLength = enteredNewPin.length
                    currentStep = PinSetupStep.CONFIRM_NEW
                    errorMessage = null
                    isError = false
                } else {
                    errorMessage = "PIN must be between 4 and 6 digits"
                }
            }
            PinSetupStep.CONFIRM_NEW -> {
                if (enteredConfirmPin == enteredNewPin) {
                    isProcessing = true
                    coroutineScope.launch {
                        val saved = appAuthManager.setCustomPin(enteredNewPin)
                        isProcessing = false
                        if (saved) {
                            sheetState.hide()
                            onPinSetSuccess()
                        } else {
                            errorMessage = "Failed to save PIN"
                        }
                    }
                } else {
                    isError = true
                    errorMessage = "PINs do not match. Try again."
                    coroutineScope.launch {
                        delay(600)
                        enteredConfirmPin = ""
                        isError = false
                    }
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displaySubtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(16.dp))

            val dotsCount = when (currentStep) {
                PinSetupStep.ENTER_CURRENT -> appAuthManager.getCustomPinLength()
                PinSetupStep.ENTER_NEW -> 6
                PinSetupStep.CONFIRM_NEW -> targetLength
            }

            PinDotsIndicator(
                enteredLength = currentInput.length,
                maxDigits = dotsCount,
                isError = isError
            )

            if (isProcessing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (currentStep == PinSetupStep.CONFIRM_NEW) "Saving PIN..." else "Verifying...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else if (errorMessage != null) {
                Text(
                    text = errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            } else {
                Spacer(modifier = Modifier.height(18.dp))
            }

            Spacer(modifier = Modifier.height(8.dp))

            val maxAllowed = when (currentStep) {
                PinSetupStep.ENTER_CURRENT -> appAuthManager.getCustomPinLength()
                PinSetupStep.ENTER_NEW -> CustomPinSecurityManager.MAX_PIN_LENGTH
                PinSetupStep.CONFIRM_NEW -> targetLength
            }

            CustomPinKeypad(
                enabled = !isProcessing,
                onDigitClick = { digit ->
                    if (!isProcessing && currentInput.length < maxAllowed) {
                        val next = currentInput + digit
                        errorMessage = null
                        when (currentStep) {
                            PinSetupStep.ENTER_CURRENT -> {
                                enteredCurrentPin = next
                                if (next.length == maxAllowed) handleAdvance()
                            }
                            PinSetupStep.ENTER_NEW -> {
                                enteredNewPin = next
                                if (next.length == CustomPinSecurityManager.MAX_PIN_LENGTH) handleAdvance()
                            }
                            PinSetupStep.CONFIRM_NEW -> {
                                enteredConfirmPin = next
                                if (next.length == targetLength) handleAdvance()
                            }
                        }
                    }
                },
                onBackspaceClick = {
                    if (!isProcessing && currentInput.isNotEmpty()) {
                        val prev = currentInput.dropLast(1)
                        errorMessage = null
                        when (currentStep) {
                            PinSetupStep.ENTER_CURRENT -> enteredCurrentPin = prev
                            PinSetupStep.ENTER_NEW -> enteredNewPin = prev
                            PinSetupStep.CONFIRM_NEW -> enteredConfirmPin = prev
                        }
                    }
                },
                onSubmitClick = {
                    if (!isProcessing) {
                        handleAdvance()
                    }
                },
                canSubmit = !isProcessing && when (currentStep) {
                    PinSetupStep.ENTER_CURRENT -> enteredCurrentPin.length == maxAllowed
                    PinSetupStep.ENTER_NEW -> enteredNewPin.length in CustomPinSecurityManager.MIN_PIN_LENGTH..CustomPinSecurityManager.MAX_PIN_LENGTH
                    PinSetupStep.CONFIRM_NEW -> enteredConfirmPin.length == targetLength
                }
            )
        }
    }
}
