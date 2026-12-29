package com.pennywiseai.tracker.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow

/** Fires when the tab on screen is tapped again on its first screen. Provided by MainScreen; silent elsewhere. */
val LocalTabReselect = staticCompositionLocalOf<Flow<Unit>> { emptyFlow() }

/** Runs [onReselect] when the current tab is tapped again: a list goes back to its top, a header opens. */
@Composable
fun OnTabReselect(onReselect: suspend () -> Unit) {
    val reselect = LocalTabReselect.current
    val action by rememberUpdatedState(onReselect)
    LaunchedEffect(reselect) { reselect.collectLatest { action() } }
}
