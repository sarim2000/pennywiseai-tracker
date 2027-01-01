package com.pennywiseai.tracker.navigation

import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventInput
import org.junit.Test

/** Fails with navigationevent 1.1.x, which activity and Compose bring by themselves. */
class LateBackSwipeTest {
    private class Swipe : NavigationEventInput() {
        fun start() = dispatchOnBackStarted(NavigationEvent())
        fun progress() = dispatchOnBackProgressed(NavigationEvent())
    }

    @Test
    fun `a back swipe that arrives after its screen closed is ignored`() {
        val dispatcher = NavigationEventDispatcher()
        val swipe = Swipe()
        dispatcher.addInput(swipe)
        dispatcher.removeInput(swipe)
        swipe.start()
        swipe.progress()
    }
}
