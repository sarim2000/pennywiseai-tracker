package com.pennywiseai.tracker.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** A list with a screen over it that closes on a tap; each test's second touch follows within the double tap time. */
class DropSecondTapAfterCloseTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val stack = mutableStateListOf<NavKey>(Home, Settings)
    private val list = LazyListState()
    private var rowTaps = 0

    @Before
    fun closeTheTopScreen() {
        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag("host").dropSecondTapAfterClose { stack }) {
                LazyColumn(Modifier.fillMaxSize(), list) {
                    items(100) { Box(Modifier.fillMaxWidth().height(56.dp).clickable(null, null) { rowTaps++ }) }
                }
                if (stack.size > 1) Box(Modifier.fillMaxSize().clickable(null, null) { stack.removeAt(1) })
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        touch { tapAt(center) }
        composeRule.mainClock.advanceTimeBy(100)
        assertEquals(1, stack.size)
    }

    private fun touch(gesture: TouchInjectionScope.() -> Unit) {
        composeRule.onNodeWithTag("host").performTouchInput(gesture)
    }

    private fun TouchInjectionScope.tapAt(position: Offset) {
        down(position)
        advanceEventTime(20)
        up()
    }

    private fun settle() {
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    @Test
    fun aSecondTapInTheSamePlaceDoesNothing() {
        touch { tapAt(center) }
        settle()
        assertEquals(0, rowTaps)
    }

    @Test
    fun aTapElsewhereCounts() {
        touch { tapAt(Offset(centerX, height * 0.1f)) }
        settle()
        assertEquals(1, rowTaps)
    }

    @Test
    fun aScrollFromTheSamePlaceStillScrolls() {
        touch {
            down(center)
            repeat(10) { moveBy(Offset(0f, -height * 0.04f)) }
            up()
        }
        settle()
        assertTrue(list.firstVisibleItemIndex > 0)
        assertEquals(0, rowTaps)
    }
}
