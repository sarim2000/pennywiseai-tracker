package com.pennywiseai.tracker.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow

/** Fires when the tab on screen is tapped again on its first screen. Provided by MainScreen; silent elsewhere. */
val LocalTabReselect = staticCompositionLocalOf<Flow<Unit>> { emptyFlow() }

/**
 * Runs [onReselect] when the current tab is tapped again: a list goes back to its top, a header opens.
 * Only once the screen is settled: mid-crossfade the tab being left is still composed, and a double
 * tap on the new tab mustn't lose its place.
 */
@Composable
fun OnTabReselect(onReselect: suspend () -> Unit) {
    val reselect = LocalTabReselect.current
    val action by rememberUpdatedState(onReselect)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(reselect, lifecycle) {
        reselect.collectLatest { if (lifecycle.currentState == Lifecycle.State.RESUMED) action() }
    }
}
