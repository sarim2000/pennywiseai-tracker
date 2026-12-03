package com.pennywiseai.tracker.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import com.pennywiseai.tracker.debug.UiVerificationActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PennyWiseFormSheetTest {
    @get:Rule val compose = createAndroidComposeRule<UiVerificationActivity>()

    private var saves = 0

    private fun showSheet() {
        compose.setContent {
            MaterialTheme {
                PennyWiseFormSheet(
                    onDismissRequest = {},
                    title = "Synthetic form",
                    actions = { FormSheetButtons(dismissText = "Cancel", confirmText = "Save", onConfirm = { saves++ }) },
                ) { Text("Synthetic field") }
            }
        }
        compose.waitForIdle()
    }

    /** Holds Save down, optionally taps Cancel with a second finger, then lifts Save. */
    private fun pressSave(tapCancelMeanwhile: Boolean) {
        val save = compose.onNodeWithText("Save")
        val saveBounds = save.fetchSemanticsNode().boundsInRoot
        val cancelBounds = compose.onNodeWithText("Cancel").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        save.performTouchInput {
            down(0, center)
            if (tapCancelMeanwhile) {
                down(1, cancelBounds.center - saveBounds.topLeft)
                up(1)
            }
        }
        // Let Cancel's hide start, so the sheet is on its way out.
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        save.performTouchInput { up(0) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun saveHeldThroughCancelDoesNotSave() {
        showSheet()
        pressSave(tapCancelMeanwhile = true)
        assertEquals(0, saves)
    }

    @Test
    fun saveOnItsOwnStillSaves() {
        showSheet()
        pressSave(tapCancelMeanwhile = false)
        assertEquals(1, saves)
    }
}
