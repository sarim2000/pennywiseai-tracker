package com.pennywiseai.tracker.navigation

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondTapFilterTest {
    private val arrow = Offset(60f, 180f)

    /** A tap on a screen with two under it, lifted at 1,000 ms. */
    private val filter = SecondTapFilter(withinMillis = 300, withinPx = 120f).apply { tapped(arrow, time = 1_000, depth = 3) }

    @Test
    fun `the second tap of a double tap that closed a screen is dropped`() {
        assertTrue(filter.drops(arrow + Offset(10f, -8f), time = 1_150, depth = 2))
    }

    @Test
    fun `a quick tap elsewhere on the uncovered screen counts`() {
        assertFalse(filter.drops(Offset(400f, 1_540f), time = 1_010, depth = 2))
    }

    @Test
    fun `a later tap in the same place counts`() {
        assertFalse(filter.drops(arrow, time = 1_300, depth = 2))
    }

    @Test
    fun `a double tap that closed nothing counts`() {
        assertFalse(filter.drops(arrow, time = 1_150, depth = 3))
        assertFalse(filter.drops(arrow, time = 1_150, depth = 4))
    }

    @Test
    fun `the first tap counts`() {
        assertFalse(SecondTapFilter(withinMillis = 300, withinPx = 120f).drops(arrow, time = 10, depth = 1))
    }
}
