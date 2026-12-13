package com.pennywiseai.tracker.ui.effects

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.graphics.shapes.RoundedPolygon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

val LocalHideStatusBar = compositionLocalOf { false }

fun View.findWindow(): Window? {
    var current: Any? = this
    while (current is View) {
        if (current is DialogWindowProvider) {
            return current.window
        }
        val parent = current.parent
        if (parent is DialogWindowProvider) {
            return parent.window
        }
        current = parent
    }
    var ctx = this.context
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx.window
        ctx = ctx.baseContext
    }
    return null
}

/**
 * Enforces status bar concealment on the current window (activity or dialog/bottom sheet).
 */
@Composable
fun KeepStatusBarHiddenEffect(enabled: Boolean = LocalHideStatusBar.current) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        if (enabled) {
            val win = view.findWindow()
            win?.let { window ->
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                insetsController.hide(WindowInsetsCompat.Type.statusBars())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    window.attributes.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        onDispose { }
    }
}

/**
 * Derives an expressive tonal (container, content) color pair from an accent color.
 * Works seamlessly across both dark and light modes with WCAG AA compliance.
 */
fun tonal(color: Color, isDark: Boolean = true): Pair<Color, Color> {
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(color.toArgb(), it) }
    val bg = Color.hsl(
        hsl[0],
        (hsl[1] * if (!isDark) 0.55f else 0.72f).coerceAtMost(if (!isDark) 0.65f else 0.80f),
        if (!isDark) 0.94f else 0.22f
    )
    val fg = Color.hsl(
        hsl[0],
        hsl[1].coerceAtMost(0.85f),
        if (!isDark) 0.18f else 0.85f
    )
    return bg to fg
}

/**
 * Spring press squash physics responding to an external [interactionSource].
 */
@Composable
fun Modifier.springSquash(
    interactionSource: androidx.compose.foundation.interaction.InteractionSource,
    pressedScale: Float = 0.965f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "spring_squash"
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Spring press squash physics with subtle haptic tick.
 */
@Composable
fun Modifier.springClick(
    shape: Shape = MaterialTheme.shapes.large,
    onLongClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    onClick: () -> Unit
): Modifier {
    val view = LocalView.current
    return this
        .springSquash(interactionSource, pressedScale = 0.95f)
        .clip(shape)
        .combinedClickable(
            interactionSource = interactionSource,
            indication = ripple(),
            onLongClick = onLongClick,
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        )
}

/**
 * Staggered rise-and-fade entrance for the first screenful of list items.
 */
@Composable
fun Modifier.reveal(index: Int = 0): Modifier {
    if (index > 8) return this
    var done by rememberSaveable { mutableStateOf(false) }
    val progress = remember { Animatable(if (done) 1f else 0f) }
    val spec = androidx.compose.animation.core.tween<Float>(durationMillis = 220, easing = androidx.compose.animation.core.FastOutSlowInEasing)
    LaunchedEffect(Unit) {
        if (!done) {
            kotlinx.coroutines.delay(index.coerceIn(0, 8) * 35L)
            progress.animateTo(1f, spec)
            done = true
        }
    }
    return this.graphicsLayer {
        alpha = progress.value.coerceIn(0f, 1f)
        translationY = (1f - progress.value) * 20.dp.toPx()
    }
}

/**
 * Rotating decorative geometric shape watermark for hero cards and backgrounds.
 */
@Composable
fun TurningShape(
    shape: RoundedPolygon,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    periodMs: Int = 28_000
) {
    val rotation by rememberInfiniteTransition(label = "watermark_spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(periodMs, easing = LinearEasing)),
        label = "rot"
    )
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { rotationZ = rotation }
            .background(color, shape.toShape())
    )
}
