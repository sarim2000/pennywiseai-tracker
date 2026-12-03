package com.pennywiseai.tracker.presentation.share

import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareCategoryGlyphTest {

    @After
    fun tearDown() = CategoryMapping.userStyles.clear()

    @Test
    fun `a built-in keeps its own icon`() {
        assertEquals(ShareGlyph.Vector(CategoryMapping.categories.getValue("Travel").icon), categoryGlyph("Travel"))
    }

    @Test
    fun `the user's emoji or picked icon wins`() {
        val pizza = CategoryIconLibrary.sections.flatMap { it.icons }.first { it.key == "pizza" }
        CategoryMapping.userStyles["Pets"] = CategoryMapping.UserStyle("#E53935", "\uD83D\uDC36")
        CategoryMapping.userStyles["Travel"] = CategoryMapping.UserStyle("#00BCD4", pizza.stored, isBuiltin = true)

        assertEquals(ShareGlyph.Emoji("\uD83D\uDC36"), categoryGlyph("Pets"))
        assertEquals(ShareGlyph.Vector(pizza.vector), categoryGlyph("Travel"))
    }

    @Test
    fun `a renamed built-in keeps its icon and an unknown name or key falls back to Others`() {
        val others = ShareGlyph.Vector(CategoryMapping.categories.getValue("Others").icon)
        CategoryMapping.userStyles["Trips"] = CategoryMapping.UserStyle("#00BCD4", null, builtinKey = "Travel")
        CategoryMapping.userStyles["Future"] = CategoryMapping.UserStyle("#43A047", "icon:not_in_this_build")

        assertEquals(categoryGlyph("Travel"), categoryGlyph("Trips"))
        assertEquals(others, categoryGlyph("Future"))
        assertEquals(others, categoryGlyph("Plants"))
    }
}
