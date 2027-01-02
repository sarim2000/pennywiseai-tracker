package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * For a sheet whose first text field isn't what it's opened for. Android 8 and older focus that field
 * in a new window, and the keyboard opens over the rest. By touch, only a tap (Enter) focuses a field now;
 * a hardware keyboard, which leaves touch mode first, still moves in as usual.
 */
@Composable
fun Modifier.opensWithoutKeyboard(): Modifier {
    val input = LocalInputModeManager.current
    return focusProperties {
        onEnter = {
            if (input.inputMode == InputMode.Touch && requestedFocusDirection != FocusDirection.Enter) cancelFocusChange()
        }
    }.focusGroup()
}
