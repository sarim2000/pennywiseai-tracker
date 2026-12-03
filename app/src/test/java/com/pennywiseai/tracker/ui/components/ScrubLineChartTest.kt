package com.pennywiseai.tracker.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ScrubLineChartTest {
    @Test
    fun `drawn points snap to the same index in both directions`() {
        val ltr = PlotX(width = 200f, start = 40f, end = 10f, count = 6, rtl = false)
        val rtl = ltr.copy(rtl = true)
        for (index in 0 until ltr.count) {
            assertEquals(index, ltr.indexAt(ltr.xOf(index)))
            assertEquals(index, rtl.indexAt(rtl.xOf(index)))
            assertEquals(200f - ltr.xOf(index), rtl.xOf(index), 0f)
        }
        assertEquals(1, ltr.indexAt(63f))
        assertEquals(1, rtl.indexAt(137f))
    }

    @Test
    fun `one point stays centered and two points snap and clamp`() {
        val plot = PlotX(width = 200f, start = 40f, end = 10f, count = 1, rtl = false)
        assertEquals(115f, plot.xOf(0), 0f)
        assertEquals(0, plot.indexAt(0f))
        assertEquals(0, plot.copy(rtl = true).indexAt(200f))

        val ltr = plot.copy(count = 2)
        val rtl = ltr.copy(rtl = true)
        assertEquals(listOf(0, 0, 1, 1), listOf(0f, 114f, 116f, 220f).map(ltr::indexAt))
        assertEquals(listOf(1, 1, 0, 0), listOf(-20f, 84f, 86f, 220f).map(rtl::indexAt))
    }

    @Test
    fun `axis ticks cover zero and negative balances and fit two slots for mixed signs`() {
        assertEquals(listOf(-100.0, -50.0, 0.0), niceAxis(-83.0, -23.0, 3))
        assertEquals(listOf(-3.0, 6.0), niceAxis(-2.5, 5.4, 2))
        assertEquals(listOf(-5.0, 0.0, 5.0), niceAxis(-2.5, 3.4, 3))
        assertEquals(listOf(0.0, 1.0), niceAxis(0.0, 0.0, 2))
    }

    @Test
    fun `date ticks are real points and keep the latest when only one label fits`() {
        assertEquals(emptyList<Int>(), xTickIndices(0, 3))
        assertEquals(listOf(0), xTickIndices(1, 3))
        assertEquals(listOf(0, 1), xTickIndices(2, 4))
        assertEquals(listOf(0, 3, 6, 9), xTickIndices(10, 4))
        assertEquals(listOf(9), xTickIndices(10, 1))
    }
}
