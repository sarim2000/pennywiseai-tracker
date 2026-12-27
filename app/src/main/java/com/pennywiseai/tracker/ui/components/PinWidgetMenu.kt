package com.pennywiseai.tracker.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The launcher's last answer: a collapsing top bar builds its menu again, and the button must not blink. */
@Volatile
private var lastCanPin = false

/**
 * Whether the launcher can pin a widget; its last answer (at first, no) until it has replied. It's a
 * call to the system's widget service, which can take seconds: on the main thread it froze the goal screen.
 */
@Composable
fun rememberCanPin(isSupported: (Context) -> Boolean): Boolean {
    val context = LocalContext.current
    val canPin by produceState(lastCanPin) {
        value = withContext(Dispatchers.IO) { isSupported(context) }.also { lastCanPin = it }
    }
    return canPin
}

/**
 * A top bar overflow with "Add to home screen" for one widget, shown only where
 * [isSupported] says the launcher can pin one. The caller passes both, so this
 * component doesn't reach into the widget package.
 */
@Composable
fun PinWidgetMenu(isSupported: (Context) -> Boolean, pin: (Context) -> Boolean) {
    val context = LocalContext.current
    if (!rememberCanPin(isSupported)) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.budgets_more_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.widget_add_to_home_screen)) },
                leadingIcon = { Icon(Icons.Default.Widgets, contentDescription = null) },
                onClick = { open = false; pin(context) },
            )
        }
    }
}
