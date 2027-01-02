package com.pennywiseai.tracker.ui.effects

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import com.pennywiseai.tracker.ui.animations.pwFadeIn
import com.pennywiseai.tracker.ui.animations.pwFadeOut

@Composable
fun BlurredAnimatedVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    enter: EnterTransition = pwFadeIn(),
    exit: ExitTransition = pwFadeOut(),
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val transition = updateTransition(
        targetState = visible,
        label = "blurTransition"
    )

    val motion = MaterialTheme.motionScheme
    val blurRadius by transition.animateFloat(
        label = "blurRadius",
        transitionSpec = { motion.defaultEffectsSpec() }
    ) { state ->
        if (state && transition.currentState == transition.targetState) 0f else 5f
    }

    // For Android 12+, use the native RenderEffect
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AnimatedVisibility(
            visible = visible,
            enter = enter,
            exit = exit,
            modifier = modifier
        ) {
            Box(
                modifier = Modifier.graphicsLayer {
                    // Null once settled: even a zero-radius effect draws through an offscreen layer every frame.
                    renderEffect = if (blurRadius > 0f) {
                        BlurEffect(radiusX = blurRadius, radiusY = blurRadius, edgeTreatment = TileMode.Decal)
                    } else null
                    alpha = 0.95f + (0.05f * (1f - blurRadius / 5f))
                }
            ) {
                content()
            }
        }
    } else {
        // Below Android 12 there is no RenderEffect, so it only fades.
        AnimatedVisibility(
            visible = visible,
            enter = enter,
            exit = exit,
            modifier = modifier
        ) {
            Box { content() }
        }
    }
}
