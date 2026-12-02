package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.ui.graphics.Color
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.ui.components.dimmedMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

/** A donut selection holds while its grouping, view and slice do, and dims every other slice. */
class DonutSelectionTest {
    private val state = AnalyticsUiState(
        currency = "JOD",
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
    fun `a name with the separators the scope uses still round-trips`() {
        val saved = DonutSelection(AnalyticsGroupBy.TAG, "a|b, c", tagScope).encode()
        assertEquals(DonutSelection(AnalyticsGroupBy.TAG, "a|b, c", tagScope), DonutSelection.decode(saved))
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
        val named = state.copy(tagBreakdown = state.tagBreakdown + TagData("No tag", BigDecimal("50"), 5f, 1))
        assertEquals("No tag", DonutSelection(AnalyticsGroupBy.TAG, "No tag", tagScope).keyIn(named, AnalyticsGroupBy.TAG, tagScope))
    }

    @Test
    fun `overlapping tags get no donut, so no selection`() {
        val selection = DonutSelection(AnalyticsGroupBy.TAG, "Trip", tagScope)
        assertEquals("Trip", selection.keyIn(state, AnalyticsGroupBy.TAG, tagScope))
        assertNull(selection.keyIn(state.copy(tagsOverlap = true), AnalyticsGroupBy.TAG, tagScope))
    }

    @Test
    fun `the selected slice keeps its colour and the rest dim into the card`() {
        val card = Color(0xFFF7F2FA)
        val food = DonutSlice("Food", "Food", BigDecimal.ONE, 10f, Color(0xFF4285F4))
        val travel = DonutSlice("Travel", "Travel", BigDecimal.ONE, 10f, Color(0xFFEA4335))
        assertEquals(food.color, donutSliceColor(food, null, card))
        assertEquals(travel.color, donutSliceColor(travel, null, card))
        assertEquals(food.color, donutSliceColor(food, "Food", card))
        val dimmed = donutSliceColor(travel, "Food", card)
        assertEquals(travel.color.dimmedMark(card), dimmed)
        assertNotEquals(travel.color, dimmed)
        assertEquals(1f, dimmed.alpha)
    }
}
