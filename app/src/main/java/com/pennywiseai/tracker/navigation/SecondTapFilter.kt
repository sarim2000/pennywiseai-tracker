package com.pennywiseai.tracker.navigation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.pennywiseai.tracker.ui.theme.Dimensions

/**
 * Drops the second tap of a double tap whose first tap closed a screen (a back arrow, Save):
 * touches reach the uncovered screen at once ([rememberEntryDecorators]), and whatever sits in the
 * same place there would take it. A tap anywhere else counts. [depth] is how many screens are open.
 */
internal fun Modifier.dropSecondTapAfterClose(depth: () -> Int): Modifier = pointerInput(Unit) {
    val filter = SecondTapFilter(
        withinMillis = viewConfiguration.doubleTapTimeoutMillis,
        withinPx = Dimensions.Component.minTouchTarget.toPx(),
    )
    awaitEachGesture {
        // The initial pass, so the screens inside see a dropped tap as already taken.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val depthAtDown = depth()
        val drop = filter.drops(down.position, down.uptimeMillis, depthAtDown)
        if (drop) down.consume()
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (drop) event.changes.forEach { it.consume() }
            val lifted = event.changes.none { it.pressed }
            val up = event.changes.first()
            // A scroll or a back swipe isn't a tap, so it has no second one.
            val still = (up.position - down.position).getDistance() < viewConfiguration.touchSlop
            if (lifted && still && !drop) filter.tapped(down.position, up.uptimeMillis, depthAtDown)
        } while (!lifted)
    }
}

/** Remembers the last tap, to tell a double tap's second one from a new tap on the uncovered screen. */
internal class SecondTapFilter(private val withinMillis: Long, private val withinPx: Float) {
    private var at = Offset.Unspecified
    private var liftedAt = 0L
    private var depth = 0

    /** A tap at [position] ended at [time]; [depth] screens were open when it began. */
    fun tapped(position: Offset, time: Long, depth: Int) {
        at = position
        liftedAt = time
        this.depth = depth
    }

    /** Whether a tap starting now repeats the last one, and a screen has closed since that one began. */
    fun drops(position: Offset, time: Long, depth: Int): Boolean = at != Offset.Unspecified &&
        depth < this.depth &&
        time - liftedAt < withinMillis &&
        (position - at).getDistance() < withinPx
}
