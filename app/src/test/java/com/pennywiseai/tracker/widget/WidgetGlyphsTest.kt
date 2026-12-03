package com.pennywiseai.tracker.widget

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.SwapHoriz
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.icons.BrandIcons
import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetGlyphsTest {

    private val pizza = CategoryIconLibrary.sections.flatMap { it.icons }.first { it.key == "pizza" }
    private val others = CategoryMapping.builtinIcon("Others")!!

    // The widgets draw these with their own renderer, so each must stay within what it draws.
    @Test
    fun `the renderer draws every icon the app can show`() {
        val vectors = CategoryIconLibrary.sections.flatMap { it.icons }.map { it.vector } +
            CategoryMapping.categories.keys.mapNotNull(CategoryMapping::builtinIcon) +
            listOf(Icons.AutoMirrored.Filled.Help, Icons.AutoMirrored.Filled.CallSplit, Icons.Default.SwapHoriz)
        vectors.forEach { assertEquals(it.name, emptyList<String>(), glyphRendererGaps(it)) }
    }

    @Test
    fun `a snapshot from before glyphs keeps its text badge`() {
        assertNull(widgetGlyph(icon = "", builtinKey = ""))
    }

    @Test
    fun `a stored emoji or picked icon wins, then the built-in's, then Others'`() {
        assertEquals(WidgetGlyph.Emoji("\uD83C\uDF7F"), widgetGlyph("\uD83C\uDF7F", "Entertainment"))
        assertEquals(WidgetGlyph.Vector(pizza.vector), widgetGlyph(pizza.stored, "Food & Dining"))
        assertEquals(WidgetGlyph.Vector(CategoryMapping.builtinIcon("Travel")!!), widgetGlyph("", "Travel"))
        assertEquals(WidgetGlyph.Vector(CategoryMapping.builtinIcon("Travel")!!), widgetGlyph("icon:not_in_this_build", "Travel"))
        assertEquals(WidgetGlyph.Vector(others), widgetGlyph("", "Pets"))
    }

    @Test
    fun `the ref comes from the loaded rows, not the style mirror`() {
        val rows = listOf(
            CategoryEntity(name = "Trips", color = "#00BCD4", isSystem = true, systemName = "Travel"), // renamed built-in
            CategoryEntity(name = "Pets", color = "#E53935", icon = "\uD83D\uDC36"),
            CategoryEntity(name = "Treats", color = "#E53935", icon = pizza.stored)
        ).associateBy { it.name }
        assertEquals(CategoryGlyphRef("", "Travel"), categoryGlyphRef("Trips", "Any", rows))
        assertEquals(CategoryGlyphRef("\uD83D\uDC36", "Pets"), categoryGlyphRef("Pets", "Any", rows))
        assertEquals(CategoryGlyphRef(pizza.stored, "Treats"), categoryGlyphRef("Treats", "Any", rows))
        // No category given: derived from the merchant, as the app's list does.
        assertEquals(CategoryGlyphRef("", "Food & Dining"), categoryGlyphRef("", "Piri Piri Flaming Grill", rows))
        assertEquals(CategoryGlyphRef("", "Food & Dining"), categoryGlyphRef("Uncategorized", "Piri Piri Flaming Grill", rows))
    }

    @Test
    fun `a logo is kept by a key that finds it again`() {
        val key = BrandIcons.brandKey("STARBUCKS COFFEE")!!
        assertEquals("starbucks", key)
        assertEquals(BrandIcons.getIconResource("Starbucks"), BrandIcons.iconForKey(key))
        assertNull(BrandIcons.brandKey("Twin Made"))
        assertNull(BrandIcons.iconForKey("not_a_brand"))
    }
}
