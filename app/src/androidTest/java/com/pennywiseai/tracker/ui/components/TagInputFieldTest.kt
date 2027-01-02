package com.pennywiseai.tracker.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTextInput
import com.pennywiseai.tracker.debug.UiVerificationActivity
import com.pennywiseai.tracker.ui.text.TextFieldCommitScope
import com.pennywiseai.tracker.ui.text.withCommittedText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TagInputFieldTest {
    @get:Rule val compose = createAndroidComposeRule<UiVerificationActivity>()

    /** #2026: Save dropped a tag that was typed but not added with "+". */
    @Test
    fun saveTakesATagThatWasOnlyTyped() {
        var tags by mutableStateOf(listOf("Trip"))
        var saved: List<String>? = null
        lateinit var save: () -> Unit
        compose.setContent {
            TextFieldCommitScope {
                TagInputField(tags, emptyList(), onAddTag = { tags = tags + it }, onRemoveTag = {})
                save = withCommittedText { saved = tags }
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput(" Family ")
        compose.runOnIdle {
            save()
            assertEquals(listOf("Trip", "Family"), saved)
            save()
            assertEquals("a second Save adds nothing", listOf("Trip", "Family"), saved)
        }
    }
}
