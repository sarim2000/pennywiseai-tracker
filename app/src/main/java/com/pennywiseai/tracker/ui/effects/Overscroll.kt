package com.pennywiseai.tracker.ui.effects

import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier

@Stable
fun parabolaScrollEasing(
    currentOffset: Float,
    newOffset: Float,
    p: Float = 50f,
    density: Float = 4f
): Float = 0f

val LinearScrollEasing: (currentOffset: Float, newOffset: Float) -> Float =
    { currentOffset, newOffset -> currentOffset + newOffset }

internal const val OutBoundSpringStiff = 150f
internal const val OutBoundSpringDamp = 0.86f

/**
 * Disabled overscroll: returns [this] to prevent dragging content out of bounds
 * or bouncing back.
 */
fun Modifier.overScrollVertical(
    nestedScrollToParent: Boolean = true,
    scrollEasing: ((currentOffset: Float, newOffset: Float) -> Float)? = null,
    springStiff: Float = OutBoundSpringStiff,
    springDamp: Float = OutBoundSpringDamp,
): Modifier = this

/**
 * Disabled overscroll: returns [this] to prevent dragging content out of bounds
 * or bouncing back.
 */
fun Modifier.overScrollHorizontal(
    nestedScrollToParent: Boolean = true,
    scrollEasing: ((currentOffset: Float, newOffset: Float) -> Float)? = null,
    springStiff: Float = OutBoundSpringStiff,
    springDamp: Float = OutBoundSpringDamp,
): Modifier = this

/**
 * Disabled overscroll: returns [this] to prevent dragging content out of bounds
 * or bouncing back.
 */
fun Modifier.overScrollOutOfBound(
    isVertical: Boolean = true,
    nestedScrollToParent: Boolean = true,
    scrollEasing: ((currentOffset: Float, newOffset: Float) -> Float)? = null,
    springStiff: Float = OutBoundSpringStiff,
    springDamp: Float = OutBoundSpringDamp,
): Modifier = this

/**
 * Standard fling behavior that stops firmly at bounds without rubber-band overscroll.
 */
@Composable
fun rememberOverscrollFlingBehavior(
    decaySpec: DecayAnimationSpec<Float> = exponentialDecay(),
    getScrollState: () -> ScrollableState,
): FlingBehavior = ScrollableDefaults.flingBehavior()
