package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.ui.components.dimmedMark
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.amoled_surfaceContainerLow
import com.pennywiseai.tracker.ui.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** A donut selection holds while its grouping, view and slice do, and dims every other slice. */
class DonutSelectionTest {
    private val state = AnalyticsUiState(
        currency = "JOD",
        totalSpending = BigDecimal("1000"),
        period = TimePeriod.THIS_MONTH,
        categoryBreakdown = listOf(
            CategoryData("Food", BigDecimal("320"), 32f, 4),
            CategoryData("Travel", BigDecimal("680"), 68f, 2)
        ),
        tagBreakdown = listOf(
            TagData("Trip", BigDecimal("600"), 60f, 2),
            TagData("No tag", BigDecimal("400"), 40f, 4, isUntagged = true)
        ),
        isLoading = false
    )
    private val categoryScope = state.selectionScope(grouping = AnalyticsGroupBy.CATEGORY)
    private val tagScope = state.selectionScope(grouping = AnalyticsGroupBy.TAG)

    @Test
    fun `a selection survives saving and holds while its view does`() {
        val saved = DonutSelection(AnalyticsGroupBy.CATEGORY, "Food", categoryScope).encode()
        assertEquals("Food", DonutSelection.decode(saved)?.keyIn(state, AnalyticsGroupBy.CATEGORY, categoryScope))
    }

    @Test
    fun `a saved scope and name can both contain the record separator`() {
        val selection = DonutSelection(AnalyticsGroupBy.TAG, "a|b, c\u001Fd", "$tagScope\u001F٣")
        assertEquals(selection, DonutSelection.decode(selection.encode()))
    }

    @Test
    fun `another grouping, period or currency drops it`() {
        val selection = DonutSelection(AnalyticsGroupBy.CATEGORY, "Food", categoryScope)
        assertNull(selection.keyIn(state, AnalyticsGroupBy.TAG, tagScope))
        listOf(
            state.copy(period = TimePeriod.LAST_MONTH),
            state.copy(currency = "USD"),
            state.copy(isUnifiedMode = true),
            state.copy(profileId = 3L),
            state.copy(accountFilter = "Bank_1234")
        ).forEach { other ->
            assertNull(other.toString(), selection.keyIn(other, AnalyticsGroupBy.CATEGORY, other.selectionScope(grouping = AnalyticsGroupBy.CATEGORY)))
        }
    }

    @Test
    fun `a slice the breakdown no longer holds is dropped`() {
        val selection = DonutSelection(AnalyticsGroupBy.CATEGORY, "Food", categoryScope)
        val without = state.copy(categoryBreakdown = state.categoryBreakdown.filter { it.name != "Food" })
        assertNull(selection.keyIn(without, AnalyticsGroupBy.CATEGORY, categoryScope))
        assertNull(DonutSelection.decode(null))
        assertNull(DonutSelection.decode("garbage"))
    }

    @Test
    fun `a tag selection is a named tag, never the No tag row`() {
        assertNull(DonutSelection(AnalyticsGroupBy.TAG, "No tag", tagScope).keyIn(state, AnalyticsGroupBy.TAG, tagScope))
        val named = state.copy(totalSpending = BigDecimal("1050"), tagBreakdown = state.tagBreakdown + TagData("No tag", BigDecimal("50"), 5f, 1))
        assertEquals("No tag", DonutSelection(AnalyticsGroupBy.TAG, "No tag", tagScope).keyIn(named, AnalyticsGroupBy.TAG, tagScope))
    }

    @Test
    fun `overlapping tags get no donut, so no selection`() {
        val selection = DonutSelection(AnalyticsGroupBy.TAG, "Trip", tagScope)
        assertEquals("Trip", selection.keyIn(state, AnalyticsGroupBy.TAG, tagScope))
        assertNull(selection.keyIn(state.copy(tagsOverlap = true), AnalyticsGroupBy.TAG, tagScope))
    }

    @Test
    fun `a refund that changes the tag shares hides the donut`() {
        val refunded = state.copy(totalSpending = BigDecimal("500"))
        assertFalse(refunded.canShowDonut(AnalyticsGroupBy.TAG))
        assertNull(DonutSelection(AnalyticsGroupBy.TAG, "Trip", tagScope).keyIn(refunded, AnalyticsGroupBy.TAG, tagScope))
    }

    @Test
    fun `conversion rounding that changes category shares hides the unfocused donut`() {
        val rounded = state.copy(totalSpending = BigDecimal("999.99"))
        assertFalse(rounded.canShowDonut(AnalyticsGroupBy.CATEGORY))
        assertTrue(rounded.copy(categoryFilter = "Food").canShowDonut(AnalyticsGroupBy.CATEGORY))
    }

    @Test
    fun `zeroed slices cannot hold a selection and an all zero breakdown has no donut`() {
        val selection = DonutSelection(AnalyticsGroupBy.CATEGORY, "Food", categoryScope)
        val zeroFood = state.categoryBreakdown.first().copy(amount = BigDecimal.ZERO)
        val somePositive = state.copy(totalSpending = BigDecimal("680"), categoryBreakdown = listOf(zeroFood, state.categoryBreakdown.last()))
        assertTrue(somePositive.canShowDonut(AnalyticsGroupBy.CATEGORY))
        assertNull(selection.keyIn(somePositive, AnalyticsGroupBy.CATEGORY, categoryScope))
        assertFalse(somePositive.copy(categoryBreakdown = listOf(zeroFood)).canShowDonut(AnalyticsGroupBy.CATEGORY))
        val zeroTags = state.copy(tagBreakdown = state.tagBreakdown.map { it.copy(amount = BigDecimal.ZERO) })
        assertFalse(zeroTags.canShowDonut(AnalyticsGroupBy.TAG))
        assertNull(DonutSelection(AnalyticsGroupBy.TAG, "Trip", tagScope).keyIn(zeroTags, AnalyticsGroupBy.TAG, tagScope))
    }

    @Test
    fun `the wider hit ring finds narrow slices and skips the hole and untagged arc`() {
        val tiny = DonutSlice("Trip", "Trip", BigDecimal.ONE, 1f, Color.Blue)
        val zero = tiny.copy(key = "Zero", amount = BigDecimal.ZERO)
        val inert = tiny.copy(key = "No tag", amount = BigDecimal("90"), selectable = false)
        val large = tiny.copy(key = "Food", amount = BigDecimal("269"))
        val arcs = donutArcs(listOf(zero, tiny, inert, large))

        assertEquals(listOf(tiny, inert, large), arcs.map { it.slice })
        assertEquals(tiny, donutSliceAt(arcs, Offset(1f, -80f), radius = 94f, touchWidth = 48f))
        assertEquals(tiny, donutSliceAt(arcs, Offset(1f, -110f), radius = 94f, touchWidth = 48f))
        assertEquals(large, donutSliceAt(arcs, Offset(-1f, -94f), radius = 94f, touchWidth = 48f))
        assertNull(donutSliceAt(arcs, Offset(94f, 0f), radius = 94f, touchWidth = 48f))
        assertNull(donutSliceAt(arcs, Offset(0f, -65f), radius = 94f, touchWidth = 48f))
        assertNull(donutSliceAt(arcs, Offset(0f, -124f), radius = 94f, touchWidth = 48f))
    }

    @Test
    fun `full and dimmed colours clear the contrast floor on light dark and AMOLED surfaces`() {
        val light = Color(0xFFFFFAF3)
        val dark = Color(0xFF1F1D2E)
        val amoled = amoled_surfaceContainerLow
        val yellow = Color(0xFFFBBC05)
        assertNotEquals(yellow, yellow.donutBaseOn(light))
        assertNotEquals(Color.Black, Color.Black.donutBaseOn(dark))
        assertEquals(Color.Black, Color.Black.donutBaseOn(light))
        for (surface in listOf(light, dark, amoled)) {
            for (source in listOf(yellow, Color.Black, Color(0xFFEA4335))) {
                val base = source.donutBaseOn(surface)
                val dimmed = base.dimmedMark(surface)
                val baseContrast = contrastRatio(base, surface)
                val dimmedContrast = contrastRatio(dimmed, surface)
                assertTrue(baseContrast >= GRAPHIC_CONTRAST)
                assertTrue(dimmedContrast >= GRAPHIC_CONTRAST)
                assertTrue(dimmedContrast <= baseContrast)
                assertEquals(1f, base.alpha)
                assertEquals(1f, dimmed.alpha)
            }
        }
    }
}
