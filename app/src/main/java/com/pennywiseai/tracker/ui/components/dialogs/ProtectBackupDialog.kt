package com.pennywiseai.tracker.ui.components.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.pennywiseai.tracker.ui.theme.Spacing

enum class BackupExportFormat {
    PENNYWISE_BACKUP,
    BEANCOUNT,
    CSV
}

@Composable
fun ProtectBackupDialog(
    format: BackupExportFormat,
    onDismissRequest: () -> Unit,
    onConfirm: (passphrase: String?, saveToSettings: Boolean, includeReceipts: Boolean) -> Unit,
    title: String = "Protect Backup",
    savedAppPassphrase: String? = null,
    allowSaveToSettings: Boolean = false
) {
    var enteredPassphrase by rememberSaveable { mutableStateOf("") }
    var useAppPassphrase by rememberSaveable { mutableStateOf(!savedAppPassphrase.isNullOrBlank()) }
    var saveToSettings by rememberSaveable { mutableStateOf(false) }
    var includeReceipts by rememberSaveable { mutableStateOf(false) }

    val hasSavedPassphrase = !savedAppPassphrase.isNullOrBlank()
    val isEncrypted = (hasSavedPassphrase && useAppPassphrase) || enteredPassphrase.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismissRequest,
        icon = { Icon(Icons.Default.Lock, contentDescription = null) },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column {
                val descriptionText = when (format) {
                    BackupExportFormat.PENNYWISE_BACKUP ->
                        "Encrypting your backup protects your financial data, account numbers, and location coordinates using AES-256."
                    BackupExportFormat.BEANCOUNT ->
                        "Optionally encrypt your Beancount ledger using OpenPGP (AES-256) or password-protect your export package with a passphrase. Leave blank for unencrypted export."
                    BackupExportFormat.CSV ->
                        "CSV files are plain text. Setting a passphrase will package your CSV inside a password-protected ZIP archive. Leave blank for unencrypted CSV."
                }
                Text(
                    text = descriptionText,
                    style = MaterialTheme.typography.bodyMedium
                )

                if (hasSavedPassphrase) {
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { useAppPassphrase = !useAppPassphrase }
                    ) {
                        Checkbox(checked = useAppPassphrase, onCheckedChange = { useAppPassphrase = it })
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(
                            text = "Use app backup passphrase (AES-256)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                if (!hasSavedPassphrase || !useAppPassphrase) {
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    OutlinedTextField(
                        value = enteredPassphrase,
                        onValueChange = { enteredPassphrase = it },
                        label = { Text("Passphrase (optional)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (allowSaveToSettings && enteredPassphrase.isNotBlank()) {
                        Spacer(modifier = Modifier.height(Spacing.sm))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { saveToSettings = !saveToSettings }
                        ) {
                            Checkbox(checked = saveToSettings, onCheckedChange = { saveToSettings = it })
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(
                                text = "Save passphrase in Settings for future exports",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                if (format == BackupExportFormat.BEANCOUNT) {
                    Spacer(modifier = Modifier.height(Spacing.sm))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { includeReceipts = !includeReceipts }
                    ) {
                        Checkbox(
                            checked = includeReceipts,
                            onCheckedChange = { includeReceipts = it }
                        )
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(
                            text = "Export with receipt images",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val finalPassphrase = when {
                        hasSavedPassphrase && useAppPassphrase -> savedAppPassphrase
                        enteredPassphrase.isNotBlank() -> enteredPassphrase.trim()
                        else -> null
                    }
                    onConfirm(finalPassphrase, saveToSettings, includeReceipts)
                },
                shapes = ButtonDefaults.shapes()
            ) {
                Text(if (isEncrypted) "Encrypt & Export" else "Export Unencrypted")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismissRequest,
                shapes = ButtonDefaults.shapes()
            ) {
                Text("Cancel")
            }
        }
    )
}
