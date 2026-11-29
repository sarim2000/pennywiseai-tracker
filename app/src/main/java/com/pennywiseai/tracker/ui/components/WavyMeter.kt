package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.pennywiseai.tracker.ui.animations.animateMeterFraction
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.neutralSurfaces

/**
 * The app's one determinate data meter (budget spent, goal saved, category
 * share, card utilisation): an M3 Expressive wavy bar that stands still.
 *
 * `waveSpeed = 0` and no stop dot keep it a shape rather than an animation, so a
 * budget never reads as "loading"; the moving, indeterminate wave stays reserved
 * for work in progress (scans, imports, downloads).
 *
 * [dense] calms the wave for rows in a list, where a full-height crest next to
 * the next row's crest turns the screen into noise.
 *
 * [color] is drawn as given and the track moves until it reads there at 3:1, so a pale
 * budget, category or goal colour (preset yellow) the user picked still shows on its track.
 * Pass [containerColor] when the card behind isn't a neutral surface (a tinted or
 * primaryContainer card). [keepColor] false is for a theme colour that may be the card's own
 * (Home's hero): there it is nudged to 3:1 on the card too. See [readableMeterColors].
 * Don't animate [color]: each in-between frame would be checked and cached.
 *
 * It fills from empty once, when it first shows ([fillIn]; off by default for dense
 * list rows so a long list doesn't sweep in all at once), then eases to new values.
 * A status [color] comes from the target value, so the bar agrees with the status
 * text beside it for the whole ease.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WavyMeter(
    fraction: Float,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    dense: Boolean = false,
    containerColor: Color? = null,
    keepColor: Boolean = true,
    fillIn: Boolean = !dense,
) {
    val scheme = MaterialTheme.colorScheme
    // Remembered: the contrast search runs once per colour set, not per recomposition.
    val meter = remember(color, trackColor, containerColor, keepColor, scheme) {
        val cards = containerColor?.let { listOf(it) } ?: scheme.neutralSurfaces
        readableMeterColors(color, trackColor, cards, scheme.surfaceContainerHighest, keepColor)
    }
    // The drawn fraction is read only inside the bar's draw lambda, so easing doesn't recompose.
    val target = fraction.coerceIn(0f, 1f)
    val shown = animateMeterFraction(target, fillIn = fillIn)
    // A bar headed for an end (full or near empty) stays flat all the way: the indicator's own
    // amplitude easing, started mid-sweep, doesn't settle back to flat once the sweep ends.
    val amplitude = when {
        target <= FLAT_BELOW || target >= FLAT_FROM -> FlatAmplitude
        dense -> DenseAmplitude
        else -> WavyProgressIndicatorDefaults.indicatorAmplitude
    }
    LinearWavyProgressIndicator(
        progress = { shown.value },
        modifier = modifier.fillMaxWidth(),
        color = meter.indicator,
        trackColor = meter.track,
        stopSize = Dimensions.Component.wavyMeterStop,
        amplitude = amplitude,
        wavelength = if (dense) Dimensions.Component.wavyMeterDenseWavelength else WavyProgressIndicatorDefaults.LinearDeterminateWavelength,
        waveSpeed = Dimensions.Component.wavyMeterStop,
    )
}

/**
 * Composes a data [meter] only while amounts show ([hidden] false): a known limit and its
 * fill give the spend away. The meter's saveable state outlives the gap, so revealing
 * amounts shows it settled instead of replaying its fill-in.
 */
@Composable
fun HideableMeter(hidden: Boolean, meter: @Composable () -> Unit) {
    val holder = rememberSaveableStateHolder()
    if (!hidden) holder.SaveableStateProvider("meter", meter)
}

/** About a third of the standard crest, flat at the very ends like the default. */
private val DenseAmplitude: (Float) -> Float = { p -> if (p <= FLAT_BELOW || p >= FLAT_FROM) 0f else 0.35f }

private val FlatAmplitude: (Float) -> Float = { 0f }

// Where the default amplitude goes flat, at either end of the bar.
private const val FLAT_BELOW = 0.1f
private const val FLAT_FROM = 0.95f
