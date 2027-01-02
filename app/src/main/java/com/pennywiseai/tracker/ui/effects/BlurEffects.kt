package com.pennywiseai.tracker.ui.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/** Off until the app's first frames are out: compiling the blur's shaders is the slowest part of a cold start. */
private var blurReady by mutableStateOf(false)

/**
 * The app's frosted-glass blur over the [state]'s sources: no noise, transparent background, and
 * [tint] at 70% of its alpha (Haze 1.x `HazeDefaults.tint`). [Color.Unspecified] means no tint.
 */
@Composable
fun Modifier.frostedBlur(
    state: HazeState,
    tint: Color = Color.Unspecified,
    blurRadius: Dp = 20.dp,
    edgeTreatment: BlurredEdgeTreatment = BlurredEdgeTreatment.Unbounded,
    progressive: HazeProgressive? = null,
): Modifier {
    if (!blurReady) {
        LaunchedEffect(Unit) {
            // The first callback runs before the first frame draws, the next after it.
            repeat(2) { withFrameNanos {} }
            blurReady = true
        }
        return this
    }
    // Haze 2 styles compare by identity, so remember it or every recomposition re-resolves it.
    val style = remember(tint, blurRadius, edgeTreatment, progressive) {
        HazeBlurStyle {
            blurRadius(blurRadius)
            noiseFactor(0f)
            if (tint.isSpecified) {
                colorEffects(listOf(HazeColorEffect.tint(tint.copy(alpha = tint.alpha * 0.7f))))
            }
            blurredEdgeTreatment(edgeTreatment)
            progressive(progressive)
        }
    }
    val input = remember(state) { HazeInput.Sources(state) }
    return hazeBlur(input = input, style = style)
}
