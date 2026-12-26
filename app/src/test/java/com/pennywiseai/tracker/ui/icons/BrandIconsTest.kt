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

    @Test fun `Egyptian card descriptors get their brand's logo`() {
        mapOf(
            "InstaPay Transfer" to R.drawable.ic_brand_instapay,
            "Orange - Home I" to R.drawable.ic_brand_orange,
            "WE-Mobile-Post" to R.drawable.ic_brand_we,
            "We-fv-pre" to R.drawable.ic_brand_we,
            "WE-FBB-Pre" to R.drawable.ic_brand_we,
            "Top Up ETISALAT" to R.drawable.ic_brand_etisalat,
            "Mbc Fz-llc" to R.drawable.ic_brand_mbc_shahid,
            "Shahid" to R.drawable.ic_brand_mbc_shahid,
            "Starzplay.com" to R.drawable.ic_brand_starzplay,
            "Paypal Vuclipm" to R.drawable.ic_brand_viu,
            "Paypal Perplex" to R.drawable.ic_brand_perplexity,
            "Google Yango Pl" to R.drawable.ic_brand_yango_play,
            "Yango Play" to R.drawable.ic_brand_yango_play,
            "Carrefour-alex" to R.drawable.ic_brand_carrefour,
            "Noon" to R.drawable.ic_brand_noon,
            "Axa Life Insura" to R.drawable.ic_brand_axa,
            "Google One" to R.drawable.ic_brand_google_one,
            "Google GOOGLE O" to R.drawable.ic_brand_google_one,
            "Microsoft Store" to R.drawable.ic_brand_microsoft_store,
            "Google Claude b" to R.drawable.ic_brand_claude,
        ).forEach { (name, logo) -> assertEquals(name, logo, BrandIcons.getIconResource(name)) }
    }

    @Test fun `a brand that is also a word or a first name matches only as the whole name`() {
        listOf("Orange", "Noon", "Shahid", "Claude")
            .forEach { assertEquals(it, it.lowercase(), BrandIcons.brandKey(it)) }
        listOf("Orange County Pharmacy", "High Noon Cafe", "Shahid Example", "Claude Example")
            .forEach { assertEquals(it, null, BrandIcons.brandKey(it)) }
    }

    @Test fun `short new keys stay whole words`() {
        listOf("We Care Pharmacy", "Afternoon Cafe", "Taxation Office", "Review Center", "Embcare")
            .forEach { assertEquals(it, null, BrandIcons.brandKey(it)) }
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
