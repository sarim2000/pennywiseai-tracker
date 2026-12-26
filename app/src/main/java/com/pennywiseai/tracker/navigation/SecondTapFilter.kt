package com.pennywiseai.tracker.navigation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.ui.theme.Dimensions

/**
 * Drops the second tap of a double tap whose first tap closed a screen (a back arrow, Save):
 * touches reach the uncovered screen at once ([letTouchesThroughOnceClosed]), and whatever sits in the
 * same place there would take it. A tap anywhere else counts. [shownStack] is the back stack whose
 * top screen shows.
 */
internal fun Modifier.dropSecondTapAfterClose(shownStack: () -> List<NavKey>): Modifier = pointerInput(Unit) {
    val filter = SecondTapFilter(
        withinMillis = viewConfiguration.doubleTapTimeoutMillis,
        withinPx = Dimensions.Component.minTouchTarget.toPx(),
    )
    awaitEachGesture {
        // The initial pass, so the screens inside see a dropped tap as already taken. Only its
        // press: buttons need that one, while a list can still scroll if the finger moves on.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val drop = filter.drops(down.position, down.uptimeMillis)
        if (drop) down.consume()
        val stack = shownStack()
        val depth = stack.size
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val lifted = event.changes.none { it.pressed }
            val up = event.changes.first()
            // A scroll or a back swipe isn't a tap, so it has no second one.
            val still = (up.position - down.position).getDistance() < viewConfiguration.touchSlop
            if (lifted && still && !drop) filter.tapped(down.position, up.uptimeMillis, stack, depth)
        } while (!lifted)
    }
}

/** Remembers the last tap, to tell a double tap's second one from a new tap on the uncovered screen. */
internal class SecondTapFilter(private val withinMillis: Long, private val withinPx: Float) {
    private var at = Offset.Unspecified
    private var liftedAt = 0L
    private var stack = emptyList<NavKey>()
    private var depth = 0

    /** A tap at [position] ended at [time]. It began on the top screen of [stack], then [depth] deep. */
    fun tapped(position: Offset, time: Long, stack: List<NavKey>, depth: Int) {
        at = position
        liftedAt = time
        this.stack = stack
        this.depth = depth
    }

    /** Whether a tap starting now repeats the last one, and that one's screen has closed since it began. */
    fun drops(position: Offset, time: Long): Boolean = at != Offset.Unspecified &&
        stack.size < depth &&
        time - liftedAt < withinMillis &&
        (position - at).getDistance() < withinPx
}
