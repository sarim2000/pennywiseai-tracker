package com.pennywiseai.tracker.categorization

import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * First-guess category quality (#678).
 *
 * The keyword lists are brand-heavy, which left everyday Indian eateries
 * uncategorised while a handful of single common words quietly claimed
 * unrelated merchants. Both directions are pinned here: a keyword that is
 * too narrow costs a guess, one that is too broad costs a *wrong* guess,
 * and the wrong guess is the one users complain about.
 *
 * Rule order matters — the first matching rule wins — so anything added to
 * FOOD is also being taken away from every category below it.
 */
class SharedCategoryMappingTest {

    private fun assertCategory(expected: String, merchant: String) =
        assertEquals("merchant: $merchant", expected, SharedCategoryMapping.getCategory(merchant))

    // --- everyday eateries that used to fall through to "Others" ---

    @Test
    fun `generic Indian food vocabulary is recognised`() {
        // Canteens and bakeries were named in Play review feedback.
        assertCategory("Food & Dining", "IIT CANTEEN")
        assertCategory("Food & Dining", "MONGINIS BAKERY")
        assertCategory("Food & Dining", "SHARMA DHABA")
        assertCategory("Food & Dining", "SRI SAI SWEETS")
        assertCategory("Food & Dining", "PARAGON BIRYANI")
        assertCategory("Food & Dining", "SARAVANA IDLI DOSA")
        assertCategory("Food & Dining", "CHAI POINT")
        assertCategory("Food & Dining", "SHREE TIFFIN SERVICE")
        assertCategory("Food & Dining", "GUPTA JUICE CENTRE")
        assertCategory("Food & Dining", "NATURALS ICE CREAM")
        assertCategory("Food & Dining", "WOW MOMOS")
    }

    @Test
    fun `established brands still match`() {
        assertCategory("Food & Dining", "SWIGGY")
        assertCategory("Food & Dining", "ZOMATO ONLINE")
        assertCategory("Food & Dining", "DOMINOS PIZZA")
        assertCategory("Groceries", "BIGBASKET")
        assertCategory("Groceries", "BLINKIT")
        assertCategory("Groceries", "DMART")
    }

    // --- words that were claiming merchants they had no business claiming ---

    @Test
    fun `a locality named Salt Lake is not a restaurant`() {
        // "salt" matched any merchant in Kolkata's Salt Lake.
        assertCategory("Healthcare", "SALT LAKE MEDICAL STORE")
    }

    @Test
    fun `a chemist or lab pulled out of Shopping lands in Healthcare`() {
        // Every word in SHOPPING_EXCLUDE must be a Healthcare keyword too,
        // or excluding it just drops the merchant into Others.
        assertCategory("Healthcare", "SHARMA CHEMIST MART")
        assertCategory("Healthcare", "GUPTA CHEMISTS")
        assertCategory("Healthcare", "THYROCARE DIAGNOSTIC CENTRE")
        assertCategory("Healthcare", "LAL PATH DIAGNOSTICS")
    }

    @Test
    fun `Zoom is not a grocery store`() {
        // "zoom" is a UAE convenience brand, but the bare word took the
        // video-conferencing subscription with it.
        assertEquals(
            "the multi-word brand should still match",
            "Groceries",
            SharedCategoryMapping.getCategory("ZOOM SITE")
        )
        val zoomVideo = SharedCategoryMapping.getCategory("Zoom Video Communications")
        assertEquals("Others", zoomVideo)
    }

    @Test
    fun `the word more does not make everything a grocery run`() {
        assertCategory("Groceries", "MORE MEGASTORE")
        assertCategory("Others", "buy more save more")
    }

    @Test
    fun `ordinary words are not food`() {
        assertCategory("Shopping", "NALA TEXTILES")
        assertCategory("Personal Care", "CRAVINGS SALON")
    }

    // --- income routing is unchanged ---

    @Test
    fun `income keeps its own routing`() {
        assertEquals("Salary", SharedCategoryMapping.determineCategory("ACME SALARY", "INCOME"))
        assertEquals("Refunds", SharedCategoryMapping.determineCategory("AMAZON REFUND", "INCOME"))
        assertEquals("Income", SharedCategoryMapping.determineCategory("IIT CANTEEN", "INCOME"))
    }

    @Test
    fun `an unknown merchant still falls back to Others`() {
        assertCategory("Others", "QWERTYUIOP PRIVATE LIMITED")
    }

    // --- Jordan: 71% of one real ledger fell through to "Others" ---

    @Test
    fun `Jordanian shops and services are recognised`() {
        assertCategory("Groceries", "HYPERMAX - SWEIFIEH")
        assertCategory("Groceries", "AL NOOR SUPERMARKET")
        assertCategory("Groceries", "SUPER MARKET AL AMAL")
        assertCategory("Groceries", "MILITARY CONSUMER EST MARKA")
        assertCategory("Food & Dining", "AL SAFA BAKERIES")
        assertCategory("Food & Dining", "THE CAKE SHOP")
        assertCategory("Shopping", "www.shein.com")
        assertCategory("Shopping", "AL RAWDA HOME CENTER")
        assertCategory("Transportation", "AMMAN VISION TRANSPORT")
        assertCategory("Mobile", "ZAIN WEBSITE AND SELFC")
        assertCategory("Mobile", "ORANGE MOBILE")
        assertCategory("Mobile", "UMNIAH E-PAY")
        assertCategory("Entertainment", "PRIME CINEMAS AL ABDALI")
        assertCategory("Entertainment", "TELEGRAM PREMIUM")
    }

    @Test
    fun `Jordanian card merchants cut at 25 characters still find their category`() {
        assertCategory("Groceries", "EXAMPLE FAMILY SUPERM")
        assertCategory("Food & Dining", "EXAMPLE HOUSE REST")
        assertCategory("Food & Dining", "EXAMPLE COFFE AMMAN")
        assertCategory("Healthcare", "EXAMPLE CURE PHARMA")
        // "university" used to win: this is a hospital, not tuition.
        assertCategory("Healthcare", "JORDAN UNIVERSITY HOSPITA")
    }

    @Test
    fun `more Jordanian shops and services are recognised`() {
        assertCategory("Food & Dining", "PLANET DONUTS - AMMAN")
        assertCategory("Food & Dining", "EXAMPLE ROASTERY - AMMAN")
        assertCategory("Food & Dining", "Example Roasters - Amman")
        assertCategory("Food & Dining", "QAHWA EXAMPLE")
        assertCategory("Food & Dining", "EXAMPLE SNACK")
        assertCategory("Food & Dining", "EXAMPLE SHAWERMA")
        assertCategory("Food & Dining", "CRISPY CHICKEN EXAMPLE")
        assertCategory("Food & Dining", "GOLDEN MEAL - AMMAN")
        assertCategory("Food & Dining", "AL HANAYEN - AMMAN")
        assertCategory("Groceries", "C.TOWN AMMAN")
        assertCategory("Groceries", "ASWAQ EXAMPLE")
        assertCategory("Groceries", "ALBAN AND AJBAN EXAMPLE")
        assertCategory("Shopping", "EXAMPLE ELECTRONICS")
        assertCategory("Shopping", "EBAY O*00-00000-00000")
        assertCategory("Healthcare", "iHerb EXAMPLE")
        assertCategory("Healthcare", "MEDLABS")
        assertCategory("Personal Care", "EXAMPLE DRYCLEAN AMMAN")
        assertCategory("Bills & Utilities", "JEPCO")
        assertCategory("Bills & Utilities", "MIYAHUNA")
        assertCategory("Entertainment", "ANGHAMI")
    }

    @Test
    fun `the cut-off keywords only match as whole words`() {
        // A transfer to a person must not become a meal or a grocery run.
        assertCategory("Others", "ERNEST SUPERMAN")
        assertCategory("Others", "SAMI KHALIL")
        assertCategory("Others", "FOREST HOLDINGS")
    }

    @Test
    fun `a person called Zain is not a phone bill`() {
        assertCategory("Others", "ZAIN AHMAD")
        // "marketing" is not a market, and Al-Manaseer is a family before it's a fuel chain.
        assertCategory("Others", "DIGITAL MARKETING CO")
        assertCategory("Others", "MOHAMMAD AL MANASEER")
    }

    @Test
    fun `an Indian market locality never steals a merchant another rule knows`() {
        // No bare "market" keyword: in India it is a locality, not a shop.
        assertCategory("Transportation", "HP PETROL PUMP NEW MARKET")
        assertCategory("Personal Care", "LAKME SALON SAROJINI MARKET")
        assertCategory("Fitness", "CULT FIT KHAN MARKET")
        assertCategory("Investments", "ANGEL ONE SHARE MARKET")
        assertCategory("Shopping", "MEESHO MARKET")
        assertCategory("Groceries", "DMART HOSPITAL ROAD")
    }

    @Test
    fun `bare market and stores keep their categories from before the Jordan keywords`() {
        // A confident wrong category stops the alert from asking, so these stay as on main.
        assertCategory("Others", "STOCK MARKET ACADEMY")
        assertCategory("Others", "RAJ TAILORS SAROJINI MARKET")
        assertCategory("Others", "NEW MARKET KOLKATA")
        assertCategory("Others", "MARKET YARD PUNE")
        assertCategory("Others", "SHREE GANESH GENERAL STORES")
        assertCategory("Mobile", "SHARMA MOBILE STORES")
    }

    // --- a subscription billed through PayPal is not shopping ---

    @Test
    fun `a Vuclip subscription billed through PayPal is Entertainment`() {
        // Shopping is checked before Entertainment and lists "paypal", so the
        // processor name used to win and hide the charge from bill suggestions.
        assertCategory("Entertainment", "PAYPAL *VUCLIPM")
        assertCategory("Entertainment", "Paypal Vuclipm")
        assertCategory("Entertainment", "VUCLIP")
    }

    @Test
    fun `other PayPal merchants are still Shopping`() {
        assertCategory("Shopping", "PAYPAL *EXAMPLESHOP")
        assertCategory("Shopping", "PAYPAL")
    }
}
