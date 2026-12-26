package com.pennywiseai.tracker.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R

/**
 * A form's Back: while [dirty] (it differs from how it opened), system back and the
 * returned top-bar action ask "Discard changes?" before [onDiscard]; a clean form
 * runs [onDiscard] at once, and system back is left to the screen as before.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun discardChangesGuard(dirty: Boolean, onDiscard: () -> Unit): () -> Unit {
    var asking by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = dirty) { asking = true }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.discard_changes_title)) },
            confirmButton = {
                TextButton(onClick = { asking = false; onDiscard() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.discard_changes_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { asking = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.discard_changes_keep_editing))
                }
            }
        )
    }
    return { if (dirty) asking = true else onDiscard() }
}
