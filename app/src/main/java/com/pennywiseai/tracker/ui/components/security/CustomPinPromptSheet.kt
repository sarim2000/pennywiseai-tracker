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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomPinPromptSheet(
    title: String,
    subtitle: String? = null,
    appAuthManager: AppAuthManager,
    onSuccess: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    @Suppress("DEPRECATION")
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
) {
    val coroutineScope = rememberCoroutineScope()
    val expectedLength = remember { appAuthManager.getCustomPinLength() }
    var enteredPin by remember { mutableStateOf("") }
    var isVerifying by remember { mutableStateOf(false) }
    var isError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun checkPin(candidate: String) {
        if (isVerifying) return
        isVerifying = true
        coroutineScope.launch {
            val result = appAuthManager.verifyCustomPin(candidate)
            isVerifying = false
            when (result) {
                is PinVerificationResult.Success -> {
                    sheetState.hide()
                    onSuccess()
                }
                is PinVerificationResult.Incorrect -> {
                    isError = true
                    errorMessage = "Incorrect PIN (${result.remainingAttempts} attempts remaining)"
                    delay(500)
                    enteredPin = ""
                    isError = false
                }
                is PinVerificationResult.LockedOut -> {
                    isError = true
                    errorMessage = "Too many attempts. Locked out for ${result.remainingSeconds}s"
                    delay(500)
                    enteredPin = ""
                    isError = false
                }
                is PinVerificationResult.NoPinSet -> {
                    isError = true
                    errorMessage = "No PIN configured"
                }
                is PinVerificationResult.Error -> {
                    isError = true
                    errorMessage = result.message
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
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                textAlign = TextAlign.Center
            )

            if (!subtitle.isNullOrEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            PinDotsIndicator(
                enteredLength = enteredPin.length,
                maxDigits = expectedLength,
                isError = isError
            )

            if (isVerifying) {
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
                        text = "Unlocking...",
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

            CustomPinKeypad(
                enabled = !isVerifying,
                onDigitClick = { digit ->
                    if (!isVerifying && enteredPin.length < expectedLength) {
                        val next = enteredPin + digit
                        enteredPin = next
                        errorMessage = null
                        if (next.length == expectedLength) {
                            checkPin(next)
                        }
                    }
                },
                onBackspaceClick = {
                    if (!isVerifying && enteredPin.isNotEmpty()) {
                        enteredPin = enteredPin.dropLast(1)
                        errorMessage = null
                    }
                },
                onSubmitClick = {
                    if (!isVerifying && enteredPin.length in CustomPinSecurityManager.MIN_PIN_LENGTH..CustomPinSecurityManager.MAX_PIN_LENGTH) {
                        checkPin(enteredPin)
                    }
                },
                canSubmit = !isVerifying && enteredPin.length in CustomPinSecurityManager.MIN_PIN_LENGTH..CustomPinSecurityManager.MAX_PIN_LENGTH
            )
        }
    }
}
