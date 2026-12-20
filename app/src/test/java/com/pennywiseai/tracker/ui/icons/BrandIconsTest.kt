package com.pennywiseai.tracker.ui.icons

import com.pennywiseai.tracker.R
import org.junit.Assert.assertEquals
import org.junit.Test

class BrandIconsTest {
    @Test fun `banks named "of India" get their own logo, not Bank of India's`() {
        assertEquals(R.drawable.ic_brand_union_bank, BrandIcons.getIconResource("Union Bank of India"))
        assertEquals(R.drawable.ic_brand_sbi, BrandIcons.getIconResource("State Bank of India"))
        assertEquals(R.drawable.ic_brand_central_bank_of_india, BrandIcons.getIconResource("Central Bank of India"))
        assertEquals(R.drawable.ic_brand_bank_of_india, BrandIcons.getIconResource("Bank of India"))
    }

    @Test fun `National Bank of Egypt gets its logo`() {
        assertEquals(R.drawable.ic_brand_nbe, BrandIcons.getIconResource("National Bank of Egypt"))
    }

    @Test fun `Steam matches as a word or as the card descriptor, not inside another word`() {
        assertEquals("steam", BrandIcons.brandKey("Steam Games"))
        assertEquals(R.drawable.ic_brand_steam, BrandIcons.getIconResource("STEAMGAMES.COM 4259522"))
        assertEquals(null, BrandIcons.brandKey("Steamboat Cafe"))
        assertEquals("epic games", BrandIcons.brandKey("EPIC GAMES STORE"))
    }

    @Test fun `LIC is found under the spellings banks use, and still not inside Slice`() {
        for (name in listOf("LIC of India", "LICINDIA", "LICI PREMIUM", "Life Insurance Corporation of India")) {
            assertEquals(name, R.drawable.ic_brand_lic, BrandIcons.getIconResource(name))
        }
        assertEquals("slice", BrandIcons.brandKey("Slice Credit"))
    }
}
