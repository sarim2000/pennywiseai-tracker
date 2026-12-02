package com.pennywiseai.tracker.ui.icons

import com.pennywiseai.tracker.ui.components.lastEmoji
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryIconLibraryTest {

    private val all = CategoryIconLibrary.sections.flatMap { it.icons }

    @Test
    fun `keys are unique and storable`() {
        assertEquals(all.size, all.map { it.key }.toSet().size)
        all.forEach {
            assertTrue("bad key ${it.key}", it.key.matches(Regex("[a-z0-9_]+")))
            assertEquals(it, (CategoryIconLibrary.parse(it.stored) as CategoryIconLibrary.Choice.Vector).icon)
        }
    }

    @Test
    fun `parse tells emoji, icon, unknown key and blank apart`() {
        assertNull(CategoryIconLibrary.parse(null))
        assertNull(CategoryIconLibrary.parse(" "))
        assertEquals(CategoryIconLibrary.Choice.Emoji("🍕"), CategoryIconLibrary.parse("🍕"))
        assertEquals("home", (CategoryIconLibrary.parse("icon:home") as CategoryIconLibrary.Choice.Vector).icon.key)
        // Written by a newer build: no icon, and never shown as an emoji either.
        assertNull(CategoryIconLibrary.parse("icon:not_in_this_build"))
        assertTrue(CategoryIconLibrary.isIconKey("icon:not_in_this_build"))
        assertNull(CategoryIconLibrary.emojiFor("icon:not_in_this_build"))
        assertNull(CategoryIconLibrary.vectorFor("🍕"))
    }

    @Test
    fun `no stored key can be typed into the emoji field`() {
        // The emoji field rejects letters, so a typed value can't collide with an icon key.
        assertNull(lastEmoji("icon:home"))
        assertFalse(CategoryIconLibrary.isIconKey(lastEmoji("🏠")))
    }

    @Test
    fun `emoji field keeps the last whole emoji`() {
        assertEquals("", lastEmoji(""))
        assertNull(lastEmoji("c"))
        assertEquals("😃", lastEmoji("😀😃"))
        // A ZWJ family is one emoji.
        val family = "👨‍👩‍👧"
        assertEquals(family, lastEmoji(family))
    }

    @Test
    fun `emoji field rejects CJK and Hangul letters`() {
        // Each sits above U+2600 but is a letter, not an emoji.
        assertNull(lastEmoji("漢"))
        assertNull(lastEmoji("か"))
        assertNull(lastEmoji("한"))
    }

    @Test
    fun `emoji field keeps symbols the keyboard sends as emoji`() {
        assertEquals("❤️", lastEmoji("❤️"))
        assertEquals("⭐", lastEmoji("⭐"))
        assertEquals("◽", lastEmoji("◽"))
        assertEquals("◾", lastEmoji("◾"))
        assertEquals("1️⃣", lastEmoji("1️⃣"))
        assertEquals("🇯🇴", lastEmoji("🇯🇴"))
    }
}
