package com.pennywiseai.tracker.presentation.settings

import android.util.Patterns
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.email.AppPasswordResult
import com.pennywiseai.tracker.data.email.ImapGmailSource
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import kotlinx.coroutines.launch

/** The address, then the app password made for it on Google's page. Closes once Gmail accepts it. */
@Composable
internal fun AppPasswordSheet(viewModel: GmailViewModel, knownAddress: String, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf(knownAddress) }
    // Kept over the trip to the browser, even if Android closes the app meanwhile. The password never is.
    var onPassword by rememberSaveable { mutableStateOf(knownAddress.isNotEmpty()) }
    var password by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val openPage = rememberAppPasswordPage { error = R.string.gmail_app_password_no_browser }
    val addressOk = Patterns.EMAIL_ADDRESS.matcher(address.trim()).matches()
    val ready = if (onPassword) password.isNotBlank() && !checking else addressOk
    val next: () -> Unit = {
        if (!onPassword) {
            onPassword = true
        } else {
            checking = true
            error = null
            scope.launch {
                val result = viewModel.connect(address, password)
                checking = false
                error = when (result) {
                    AppPasswordResult.CONNECTED -> null.also { onDismiss() }
                    AppPasswordResult.REFUSED -> R.string.gmail_app_password_refused
                    AppPasswordResult.UNREACHABLE -> R.string.gmail_app_password_unreachable
                    AppPasswordResult.NO_ALL_MAIL -> R.string.gmail_app_password_no_all_mail
                }
            }
        }
    }
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(if (onPassword) R.string.gmail_app_password_title else R.string.gmail_address_title),
        subtitle = stringResource(R.string.gmail_step, if (onPassword) 2 else 1, 2),
        dismissible = !checking,
        swipeToDismiss = false,
        actions = {
            FormSheetButtons(
                dismissText = stringResource(android.R.string.cancel),
                confirmText = stringResource(
                    when {
                        checking -> R.string.gmail_app_password_checking
                        onPassword -> R.string.gmail_app_password_connect
                        else -> R.string.gmail_address_next
                    }
                ),
                confirmEnabled = ready,
                onConfirm = next
            )
        }
    ) {
        if (!onPassword) {
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(stringResource(R.string.gmail_address_label)) },
                supportingText = { Text(stringResource(R.string.gmail_address_help)) },
                singleLine = true,
                shape = RoundedField.shape,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Next
                ),
                keyboardActions = KeyboardActions(onNext = { if (ready) next() }),
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Text(stringResource(R.string.gmail_app_password_steps, address.trim()))
            OutlinedButton(onClick = openPage, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.gmail_app_password_open))
            }
            TextButton(
                onClick = { onPassword = false; error = null },
                enabled = !checking,
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.gmail_app_password_change_address))
            }
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; error = null },
                label = { Text(stringResource(R.string.gmail_app_password_label)) },
                supportingText = { Text(stringResource(error ?: R.string.gmail_app_password_help)) },
                isError = error != null,
                enabled = !checking,
                singleLine = true,
                shape = RoundedField.shape,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { if (ready) next() }),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** Turning off an app password: what goes, what stays, and where to cancel it, which only the user can do. */
@Composable
internal fun GmailOffSheet(onDismiss: () -> Unit, onOff: () -> Unit) {
    val openPage = rememberAppPasswordPage { }
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.gmail_off_title),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(android.R.string.cancel),
                confirmText = stringResource(R.string.gmail_off_confirm),
                destructive = true,
                onConfirm = onOff
            )
        }
    ) {
        Text(stringResource(R.string.gmail_off_body))
        OutlinedButton(onClick = openPage, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.gmail_app_password_open))
        }
    }
}

/** Opens Google's page in the browser, never inside the app: nobody should sign in to Google in here. */
@Composable
private fun rememberAppPasswordPage(onNoBrowser: () -> Unit): () -> Unit {
    val uriHandler = LocalUriHandler.current
    return { runCatching { uriHandler.openUri(ImapGmailSource.APP_PASSWORDS_URL) }.onFailure { onNoBrowser() } }
}
