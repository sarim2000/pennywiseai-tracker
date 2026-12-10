package com.pennywiseai.tracker.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSupportTest {
    @Test
    fun `the model runs only where a 64-bit library can load`() {
        assertTrue(canRunAiModel(arrayOf("arm64-v8a")))
        assertFalse(canRunAiModel(emptyArray()))
    }
}
