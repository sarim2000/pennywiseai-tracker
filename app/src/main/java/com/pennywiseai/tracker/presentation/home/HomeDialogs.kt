package com.pennywiseai.tracker.presentation.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.theme.*

/**
 * "Read messages again": scan every message again, or rebuild SMS
 * transactions from scratch. Scanning again closes the sheet and acts; a
 * rebuild first asks again over the sheet, since it resets edits and can't be
 * undone (#1555).
 */
@Composable
internal fun FullResyncDialog(
    onDismiss: () -> Unit,
    onScanAgain: () -> Unit,
    onRebuild: () -> Unit
) {
    var confirmRebuild by rememberSaveable { mutableStateOf(false) }
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.home_resync_title),
        actions = {
            TextButton(
                onClick = { dismiss() },
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.home_cancel))
            }
        }
    ) {
        // Two ways to re-read: the gentle one first, since a full rebuild
        // resets edits to SMS transactions.
        ResyncOption(
            title = stringResource(R.string.home_resync_scan_again),
            description = stringResource(R.string.home_resync_scan_again_desc),
            onClick = {
                onDismiss()
                onScanAgain()
            }
        )
        ResyncOption(
            title = stringResource(R.string.home_resync_rebuild),
            description = stringResource(R.string.home_resync_rebuild_desc),
            onClick = { confirmRebuild = true }
        )
    }
    if (confirmRebuild) {
        // Opens over the sheet, so Cancel goes back to the two choices.
        AlertDialog(
            onDismissRequest = { confirmRebuild = false },
            title = { Text(stringResource(R.string.home_resync_rebuild_confirm_title)) },
            text = { Text(stringResource(R.string.home_resync_rebuild_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDismiss()
                        onRebuild()
                    },
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.home_resync_rebuild_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRebuild = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.home_cancel))
                }
            }
        )
    }
}

/** One choice in the "Read messages again" sheet: a tappable title + what it does. */
@Composable
private fun ResyncOption(title: String, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        // The sheet itself is surfaceContainerLow, so a few steps up keeps each
        // option reading as a tappable card.
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
