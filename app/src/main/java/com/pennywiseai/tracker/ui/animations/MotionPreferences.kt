package com.pennywiseai.tracker.ui.animations

import android.animation.ValueAnimator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** Controls whether [com.pennywiseai.tracker.ui.components.AnimatedCurrencyText] plays rolling odometer transitions. */
val LocalOdometerAnimations = staticCompositionLocalOf { true }

/**
 * False when the user enabled system "Remove animations" (animator duration scale 0).
 * Re-read on every resume so toggling it in system Settings applies on return.
 */
@Composable
fun rememberAnimationsEnabled(): Boolean {
    var enabled by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        enabled = ValueAnimator.areAnimatorsEnabled()
    }
    return enabled
}
