package com.pennywiseai.tracker.presentation.add

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The quick add number pad: each key types at the end, as the field would take it. */
class QuickAddPadTest {

    @Test
    fun `digits and the point type an amount`() {
        assertEquals("1", padPress("", '1', 2))
        assertEquals("12.", padPress("12", '.', 2))
        assertEquals("12.5", padPress("12.", '5', 2))
    }

    @Test
    fun `a keystroke the field would turn away is ignored`() {
        assertNull(padPress("12.55", '1', 2))
        assertNull(padPress("12.5", '.', 2))
        // A currency with no minor units takes no decimals.
        assertNull(padPress("12.", '5', 0))
    }

    @Test
    fun `operators build a sum and a second one replaces the first`() {
        assertEquals("", padPress("", '+', 2))
        assertEquals("120+", padPress("120", '+', 2))
        assertEquals("120×", padPress("120+", '×', 2))
        assertEquals("120−3", padPress("120−", '3', 2))
    }

    @Test
    fun `backspace drops the last character`() {
        assertEquals("12", padPress("12+", PAD_BACKSPACE, 2))
        assertEquals("", padPress("", PAD_BACKSPACE, 2))
    }
}
