package com.pennywiseai.tracker.ui.components

import androidx.compose.ui.graphics.Color
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared chart-selection rules: tap toggling and the opaque, still-visible dim for unselected marks. */
class ChartSelectionTest {

    /** Category-like hues (a pale yellow among them) plus each scheme's own accent and error. */
    private val fixedMarks = listOf(
        Color(0xFF1060C0), Color(0xFFE05050), Color(0xFF2E7D32), Color(0xFFFFD54F), Color(0xFF8E24AA), Color(0xFF00897B)
    )

    @Test
    fun `tapping a mark selects it, tapping it again clears it`() {
        assertEquals("Food", toggledSelection(null, "Food"))
        assertEquals("Fuel", toggledSelection("Food", "Fuel"))
        assertNull(toggledSelection("Food", "Food"))
    }

    @Test
    fun `a dimmed mark is opaque and reaches 3 to 1 on the card, light and dark`() {
        val failures = builtInSchemes.flatMap { (name, scheme) ->
            val marks = fixedMarks + scheme.primary + scheme.error + scheme.tertiary
            listOf(scheme.surfaceContainerLow, scheme.surface).flatMap { card ->
                marks.mapNotNull { mark ->
                    val dimmed = mark.dimmedMark(card)
                    when {
                        dimmed.alpha != 1f -> "$name: $mark dims translucent"
                        contrastRatio(dimmed, card) < GRAPHIC_CONTRAST -> "$name: $mark dims to ${contrastRatio(dimmed, card)} on $card"
                        else -> null
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `a strong mark dims to something quieter than itself`() {
        val failures = builtInSchemes.flatMap { (name, scheme) ->
            val card = scheme.surfaceContainerLow
            (fixedMarks + scheme.primary).filter { contrastRatio(it, card) >= 4.5f }.mapNotNull { mark ->
                val dimmed = mark.dimmedMark(card)
                if (contrastRatio(dimmed, card) < contrastRatio(mark, card)) null
                else "$name: $mark doesn't dim on $card"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `no dimming keeps a mark that already shows`() {
        val card = Color(0xFFF7F2FA)
        val mark = Color(0xFF1060C0)
        val kept = mark.dimmedMark(card, alpha = 1f)
        assertEquals(mark.red, kept.red, 0.005f)
        assertEquals(mark.green, kept.green, 0.005f)
        assertEquals(mark.blue, kept.blue, 0.005f)
    }

    @Test
    fun `a translucent mark still dims to an opaque colour`() {
        val dimmed = Color(0x801060C0).dimmedMark(Color(0xFFFFFFFF))
        assertEquals(1f, dimmed.alpha, 0f)
    }
}
