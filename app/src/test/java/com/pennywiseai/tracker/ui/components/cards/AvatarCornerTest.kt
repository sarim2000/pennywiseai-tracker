package com.pennywiseai.tracker.ui.components.cards

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AvatarCornerTest {

    private fun corner(
        hasLogo: Boolean = true,
        category: String = "Food & Dining",
        unsorted: Boolean = false,
        split: Boolean = false,
        transfer: Boolean = false,
    ) = avatarCorner(hasLogo, category, unsorted, split, transfer)

    @Test
    fun `a logo carries the category the user gave the row`() {
        assertEquals(AvatarCorner.Category, corner())
        assertEquals(AvatarCorner.Category, corner(category = "Pets"))
    }

    @Test
    fun `without a logo the category is the main glyph, so there is no corner`() {
        assertNull(corner(hasLogo = false))
        assertNull(corner(hasLogo = false, unsorted = true, category = "Others"))
        assertNull(corner(hasLogo = false, split = true))
    }

    @Test
    fun `a status the logo would hide wins over the category`() {
        assertEquals(AvatarCorner.NeedsCategory, corner(category = "Others", unsorted = true))
        assertEquals(AvatarCorner.NeedsCategory, corner(category = "Others", unsorted = true, transfer = true))
        assertEquals(AvatarCorner.Split, corner(split = true))
        assertEquals(AvatarCorner.Split, corner(category = "Others", split = true))
    }

    @Test
    fun `no corner for a transfer or a category that is no choice of the user's`() {
        assertNull(corner(transfer = true))
        assertNull(corner(category = ""))
        assertNull(corner(category = "Uncategorized"))
        assertNull(corner(category = "Others"))
    }
}
