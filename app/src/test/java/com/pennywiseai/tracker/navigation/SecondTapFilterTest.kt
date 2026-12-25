package com.pennywiseai.tracker.navigation

import androidx.compose.ui.geometry.Offset
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondTapFilterTest {
    private val arrow = Offset(60f, 180f)
    private val stack = mutableListOf<NavKey>(Home, Settings, Rules())

    /** A tap on the top screen of [stack], lifted at 1,000 ms. */
    private val filter = SecondTapFilter(withinMillis = 300, withinPx = 120f)
        .apply { tapped(arrow, time = 1_000, stack, depth = stack.size) }

    @Test
    fun `the second tap of a double tap that closed a screen is dropped`() {
        stack.removeAt(stack.lastIndex)
        assertTrue(filter.drops(arrow + Offset(10f, -8f), time = 1_150))
    }

    @Test
    fun `a quick tap elsewhere on the uncovered screen counts`() {
        stack.removeAt(stack.lastIndex)
        assertFalse(filter.drops(Offset(400f, 1_540f), time = 1_010))
    }

    @Test
    fun `a later tap in the same place counts`() {
        stack.removeAt(stack.lastIndex)
        assertFalse(filter.drops(arrow, time = 1_300))
    }

    @Test
    fun `a double tap that closed nothing counts`() {
        assertFalse(filter.drops(arrow, time = 1_150))
        stack.add(Chat)
        assertFalse(filter.drops(arrow, time = 1_150))
    }

    @Test
    fun `the first tap counts`() {
        assertFalse(SecondTapFilter(withinMillis = 300, withinPx = 120f).drops(arrow, time = 10))
    }
}
