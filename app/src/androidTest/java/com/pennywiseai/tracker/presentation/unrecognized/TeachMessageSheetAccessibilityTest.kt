package com.pennywiseai.tracker.presentation.unrecognized

import android.accessibilityservice.AccessibilityServiceInfo
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.debug.UiVerificationActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Reads the sheet the way TalkBack does, through Android's own accessibility service connection. */
class TeachMessageSheetAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<UiVerificationActivity>()

    private val longMessage = "Rs 500 spent at Test Shop, balance Rs 500. " +
        (1..40).joinToString(" ") { "word" + "abcdefghij"[it % 10] }
    private var state by mutableStateOf(TeachState.forMessage("TESTBK", longMessage, 0L))

    private fun show(active: TeachField, body: String = longMessage) {
        state = TeachState.forMessage("TESTBK", body, 0L).copy(active = active, amount = null, merchant = null, account = null)
        compose.setContent {
            MaterialTheme {
                TeachMessageSheet(
                    state = state, onTap = { state = state.tap(it) }, onSelectField = {}, onSelectType = {},
                    onSelectCurrency = {}, onSelectFormat = {}, onMerchantTyped = {}, onSave = {}, onDismiss = {},
                )
            }
        }
        settle()
    }

    /** The sheet slides up from below the screen: nothing can touch or read the message until it arrives. */
    private fun settle() {
        var last = Rect.Zero
        var still = 0
        compose.waitUntil(15_000) {
            val now = compose.onNodeWithText(state.body).fetchSemanticsNode().boundsInWindow
            still = if (!now.isEmpty && now == last) still + 1 else 0
            last = now
            still >= 20
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        fun walk(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
            listOf(node) + (0 until node.childCount).mapNotNull(node::getChild).flatMap(::walk)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // Look in every window: the sheet isn't always the one Android calls active, and Android 8 can list none.
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        var found = emptyList<AccessibilityNodeInfo>()
        try {
            compose.waitUntil(10_000) {
                found = (automation.windows.map { it.root } + automation.rootInActiveWindow).filterNotNull().map(::walk)
                    .firstOrNull { nodes -> nodes.any { it.text?.toString() == state.body } }.orEmpty()
                found.isNotEmpty()
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("The message is in none of these windows: ${automation.windows}", e)
        }
        return found
    }

    private fun words(): List<Pair<String, ClickableSpan>> {
        val text = nodes().first { it.text?.toString() == state.body }.text as Spanned
        return text.getSpans(0, text.length, ClickableSpan::class.java)
            .sortedBy(text::getSpanStart)
            .map { text.substring(text.getSpanStart(it), text.getSpanEnd(it)) to it }
    }

    private fun ClickableSpan.pick() = onClick(TextView(compose.activity))

    private fun touch(at: Offset) {
        compose.onNodeWithText(state.body).performTouchInput { down(at); up() }
        compose.waitForIdle()
    }

    private fun layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(state.body).fetchSemanticsNode()
        compose.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!(results) }
        return results.single()
    }

    @Test
    fun everyWordOfALongMessageCanBePicked() {
        show(TeachField.MERCHANT)
        val spans = state.spans
        assertTrue(spans.size > 32)
        assertEquals(spans.size, words().size)
        words()[spans.lastIndex - 1].second.pick()
        compose.waitUntil { state.merchant == spans[spans.lastIndex - 1].range }
        settle()
        words().last().second.pick()
        compose.waitUntil { state.merchant == spans[spans.lastIndex - 1].range.first..spans.last().range.last }
    }

    @Test
    fun theSecondOfTwoEqualAmountsIsTheOnePicked() {
        show(TeachField.AMOUNT)
        val amounts = words().filter { it.first == "500" }
        assertEquals(2, amounts.size)
        amounts.last().second.pick()
        compose.waitUntil { state.amount?.first == longMessage.lastIndexOf("500") }
    }

    @Test
    fun wordsAddNoUnnamedStops() {
        show(TeachField.MERCHANT)
        fun named(node: AccessibilityNodeInfo): Boolean = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank() ||
            (0 until node.childCount).mapNotNull(node::getChild).any(::named)
        assertEquals(emptyList<AccessibilityNodeInfo>(), nodes().filter { it.isVisibleToUser && it.isClickable && !named(it) })
    }

    @Test
    fun aTouchOnAWordPicksIt() {
        show(TeachField.MERCHANT)
        touch(layout().getBoundingBox(state.spans.first().range.first).center)
        assertEquals(state.spans.first().range, state.merchant)
    }

    /** A word's touch area is bigger than the word, so a number must not take a tap meant for its neighbour. */
    @Test
    fun aTouchOnAPlainWordNeverPicksTheNumberNextToIt() {
        val body = "Rs 500 at\nShop ok\nAvl 9000 left"
        show(TeachField.AMOUNT, body)
        val word = layout().getBoundingBox(body.indexOf("Shop") + 2)
        touch(Offset(word.center.x, word.top + 2f))
        assertNull(state.amount)
        touch(Offset(word.center.x, word.bottom - 2f))
        assertNull(state.amount)
        touch(layout().getBoundingBox(body.indexOf("500") + 1).center)
        assertEquals("500", state.amountText)
    }

    private fun nameField() = compose.onNode(hasSetTextAction())

    /** What a new window does before Android 9, asked for here so that every version is checked. */
    private fun focusTheWindow() {
        val root = compose.onNodeWithText(state.body).fetchSemanticsNode().root as ViewRootForTest
        compose.runOnUiThread { root.view.clearFocus(); root.view.requestFocus() }
        compose.waitForIdle()
    }

    @Test
    fun theKeyboardStaysClosedUntilTheNameIsTapped() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        show(TeachField.MERCHANT)
        nameField().assertIsNotFocused()
        focusTheWindow()
        nameField().assertIsNotFocused()
        nameField().performScrollTo().performClick().assertIsFocused()
    }

    /** Tab goes straight to the sheet: a key sent through Android can wait 30 seconds for a window to take it. */
    @Test
    fun tabStillReachesTheNameFromAHardwareKeyboard() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        show(TeachField.MERCHANT, "Rs 500 at Shop")
        val sheet = compose.onNodeWithText(state.body).fetchSemanticsNode().root as ViewRootForTest
        compose.runOnUiThread { sheet.view.requestFocus() }
        var tabs = 0
        while (tabs++ < 30 && compose.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().isEmpty()) {
            compose.runOnUiThread {
                listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { sheet.view.dispatchKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_TAB)) }
            }
            compose.waitForIdle()
        }
        nameField().assertIsFocused()
    }

    @After
    fun backToTouch() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
}
