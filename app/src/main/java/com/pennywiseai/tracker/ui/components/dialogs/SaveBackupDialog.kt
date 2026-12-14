package com.pennywiseai.tracker.ui.components.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing

@Composable
fun SaveBackupDialog(
    onDismissRequest: () -> Unit,
    isGoogleDriveConnected: Boolean,
    googleDriveEmail: String?,
    onGoogleDriveClick: () -> Unit,
    onSaveToFilesClick: () -> Unit,
    onShareClick: () -> Unit,
    skippedReceipts: Int = 0
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.settings_save_backup_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(
                    if (skippedReceipts > 0) {
                        pluralStringResource(R.plurals.settings_backup_created_skipped_receipts, skippedReceipts, skippedReceipts)
                    } else {
                        stringResource(R.string.settings_save_backup_created)
                    }
                )
                if (isGoogleDriveConnected) {
                    Text(
                        "Google Drive: Connected (${googleDriveEmail ?: "Account linked"})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(stringResource(R.string.settings_save_backup_choose), style = MaterialTheme.typography.bodyMedium)
                Spacer(modifier = Modifier.height(Spacing.xs))

                OutlinedButton(
                    onClick = onGoogleDriveClick,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CloudUpload, contentDescription = null)
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(
                        if (isGoogleDriveConnected) "Google Drive" else "Connect Google Drive",
                        maxLines = 1,
                        softWrap = false
                    )
                }

                OutlinedButton(
                    onClick = onSaveToFilesClick,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.SaveAlt, contentDescription = null)
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.settings_save_backup_to_files), maxLines = 1, softWrap = false)
                }

                OutlinedButton(
                    onClick = onShareClick,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.settings_save_backup_share), maxLines = 1, softWrap = false)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismissRequest,
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.settings_action_cancel), maxLines = 1, softWrap = false)
            }
        }
    )
}
