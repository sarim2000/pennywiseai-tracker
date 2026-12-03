package com.pennywiseai.tracker.presentation.analytics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Bringing a restored selected bar into view in the period chart's scrolling row (from its start edge). */
class PeriodBarScrollTest {
    @Test
    fun `a bar already in full view doesn't move the row`() {
        assertNull(scrollToShow(value = 100, viewport = 300f, slotStart = 150f, slotWidth = 60f))
    }

    @Test
    fun `a bar before the view scrolls back to its start`() {
        assertEquals(60, scrollToShow(value = 100, viewport = 300f, slotStart = 60f, slotWidth = 60f))
    }

    @Test
    fun `a bar past the view, or cut by its far edge, scrolls until its end shows`() {
        assertEquals(80, scrollToShow(value = 0, viewport = 300f, slotStart = 320f, slotWidth = 60f))
        assertEquals(20, scrollToShow(value = 0, viewport = 300f, slotStart = 260f, slotWidth = 60f))
    }
}
