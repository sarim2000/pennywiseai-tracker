import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.ui.icons.CategoryIconLibrary
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.IconProvider
import com.pennywiseai.tracker.ui.icons.IconResource
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CategoryMappingTest {

    @Test
    fun testCategoryMapping() {
        // Test some key merchants from each category
        assertEquals("Food & Dining", getCategory("Piri Piri Flaming Grill"))
        assertEquals("Food & Dining", getCategory("Naixue"))
        assertEquals("Food & Dining", getCategory("BN-Icon Siam"))
        assertEquals("Food & Dining", getCategory("Amici"))

        assertEquals("Food & Dining", getCategory("PF Changs"))
        assertEquals("Food & Dining", getCategory("Bombay Bungalow"))
        assertEquals("Food & Dining", getCategory("Heytea"))
        assertEquals("Food & Dining", getCategory("Google Nomadtable"))
        assertEquals("Food & Dining", getCategory("GHL*JHAROKA BY INDUS BANGKOK  11 TH"))
        assertEquals("Food & Dining", getCategory("GHLJHAROKA BY INDUS BANGKOK  11 TH"))
        assertEquals("Food & Dining", getCategory("Ksher  *AKARASKYROOFTOBangkok TH"))

        assertEquals("Groceries", getCategory("7-11"))

        assertEquals("Transportation", getCategory("Airports of Thailand"))
        assertEquals("Transportation", getCategory("Expressway"))
        assertEquals("Transportation", getCategory("Grab A-123"))
        assertEquals("Transportation", getCategory("SATS T1"))
        assertEquals("Transportation", getCategory("Pyxbolt Services"))

        assertEquals("Shopping", getCategory("Uniqlo TRX"))
        assertEquals("Shopping", getCategory("Lyn"))
        assertEquals("Shopping", getCategory("Apple Central World"))
        assertEquals("Shopping", getCategory("OpenAI ChatGPT"))
        assertEquals("Shopping", getCategory("Sukhumvit City Mall"))
        assertEquals("Shopping", getCategory("The Emsphere"))
        assertEquals("Shopping", getCategory("Central World"))
        assertEquals("Shopping", getCategory("The Empire Tower"))

        assertEquals("Entertainment", getCategory("Major Cineplex"))
        assertEquals("Entertainment", getCategory("Ticketmelon"))
        assertEquals("Entertainment", getCategory("2C2P Major Cineplex"))

        assertEquals("Travel", getCategory("Four Points by Sheraton"))
        assertEquals("Travel", getCategory("Crowne Plaza KLCC"))
        assertEquals("Travel", getCategory("Dusit Thani Bangkok"))
        assertEquals("Travel", getCategory("Marina Bay Sands"))
        assertEquals("Travel", getCategory("Hilton Garden Inn"))
        assertEquals("Travel", getCategory("WESTIN KL-FRONT OFFICE KUALA LUMPUR MY MY"))
        assertEquals("Travel", getCategory("WWW.MAGNOLIASSERVICEDRBANGKOK TH"))
        assertEquals("Travel", getCategory("FOUR POINTS BY SHERATOBANGKOK 11 TH"))

        assertEquals("Healthcare", getCategory("Life Pharm"))
        assertEquals("Healthcare", getCategory("Bumrungrad"))
        assertEquals("Healthcare", getCategory("Medex"))
        assertEquals("Healthcare", getCategory("BOOTS_4287 C.WORLD 3 FBANGKOK TH"))

        assertEquals("Personal Care", getCategory("Sultans of Shave"))
        assertEquals("Personal Care", getCategory("Mandarin Oriental Spa"))
        assertEquals("Personal Care", getCategory("Truefitt and Hill"))
        assertEquals("Personal Care", getCategory("Phetsathorn Co.,Ltd."))

        assertEquals("Tax", getCategory("Abu Dhabi Judicial Dep"))
        assertEquals("Tax", getCategory("Sharjah Finance Depart"))

        assertEquals("Bills & Utilities", getCategory("Tamdeed Projects"))
        assertEquals("Bills & Utilities", getCategory("WWW.PAYSOLUT*WWW.PAYSOBANGKOK  TH"))

        assertEquals("Banking", getCategory("My Fatoorah"))
        assertEquals("Banking", getCategory("Transfer: 002 → 001"))
        assertEquals("Banking", getCategory("Transfer from 001 to 002"))
        assertEquals("Banking", getCategory("Transfer to 0001"))

        // Test some should remain as Others (too generic)
        assertEquals("Others", getCategory("Twin Made"))
    }

    // ---------------------------------------------------------------------------
    // IconProvider.getTransactionIcon
    // ---------------------------------------------------------------------------

    @Test
    fun testGetTransactionIcon_noCategory_derivesFromMerchant() {
        // null category → derive from merchant name (Food & Dining)
        val result = IconProvider.getTransactionIcon("Piri Piri Flaming Grill", null)
        val iconResult: IconResource.VectorIcon = result as? IconResource.VectorIcon
            ?: throw AssertionError("Expected VectorIcon but got $result")
        val foodInfo = CategoryMapping.categories["Food & Dining"]!!
        assertEquals(foodInfo.icon, iconResult.icon)
        assertEquals(foodInfo.color, iconResult.tint)
    }

    @Test
    fun testGetTransactionIcon_withCategory_usesGivenCategory() {
        // "7-11" derives as "Groceries", but override forces "Transportation"
        val result = IconProvider.getTransactionIcon("7-11", "Transportation")
        val iconResult: IconResource.VectorIcon = result as? IconResource.VectorIcon
            ?: throw AssertionError("Expected VectorIcon but got $result")
        val transportInfo = CategoryMapping.categories["Transportation"]!!
        assertEquals(transportInfo.icon, iconResult.icon)
        assertEquals(transportInfo.color, iconResult.tint)
    }

    @Test
    fun testGetTransactionIcon_emptyCategory_fallsBackToDerived() {
        // Empty string → derive from merchant name
        val result = IconProvider.getTransactionIcon("Piri Piri Flaming Grill", "")
        val iconResult: IconResource.VectorIcon = result as? IconResource.VectorIcon
            ?: throw AssertionError("Expected VectorIcon but got $result")
        val foodInfo = CategoryMapping.categories["Food & Dining"]!!
        assertEquals(foodInfo.icon, iconResult.icon)
    }

    @Test
    fun testGetTransactionIcon_uncategorized_fallsBackToDerived() {
        // "Uncategorized" → derive from merchant name
        val result = IconProvider.getTransactionIcon("Piri Piri Flaming Grill", "Uncategorized")
        val iconResult: IconResource.VectorIcon = result as? IconResource.VectorIcon
            ?: throw AssertionError("Expected VectorIcon but got $result")
        val foodInfo = CategoryMapping.categories["Food & Dining"]!!
        assertEquals(foodInfo.icon, iconResult.icon)
    }

    @Test
    fun testGetTransactionIcon_brandIconTakesPriority() {
        // "Starbucks" has a brand drawable → returns DrawableResource even with override
        val result = IconProvider.getTransactionIcon("Starbucks", "Transportation")
        assertTrue(result is IconResource.DrawableResource, "Expected DrawableResource for a known brand")
    }

    // The category resolver skips the logo, and keeps the merchant-derived fallback.
    @Test
    fun testGetCategoryIcon_ignoresBrand() {
        val food = CategoryMapping.categories["Food & Dining"]!!
        val transport = CategoryMapping.categories["Transportation"]!!
        assertEquals(transport.icon, (IconProvider.getCategoryIcon("Starbucks", "Transportation") as IconResource.VectorIcon).icon)
        assertEquals(food.icon, (IconProvider.getCategoryIcon("Piri Piri Flaming Grill", null) as IconResource.VectorIcon).icon)
        assertEquals(food.icon, (IconProvider.getCategoryIcon("Piri Piri Flaming Grill", "Uncategorized") as IconResource.VectorIcon).icon)
        val others = CategoryMapping.categories["Others"]!!
        assertEquals(others.icon, (IconProvider.getCategoryIcon("Starbucks", "NonExistentCategory") as IconResource.VectorIcon).icon)
    }

    @Test
    fun testGetTransactionIcon_nonExistentCategory_fallsBackToOthers() {
        // Non-existent category name → fallback to "Others"
        val result = IconProvider.getTransactionIcon("7-11", "NonExistentCategory")
        val iconResult: IconResource.VectorIcon = result as? IconResource.VectorIcon
            ?: throw AssertionError("Expected VectorIcon but got $result")
        val othersInfo = CategoryMapping.categories["Others"]!!
        assertEquals(othersInfo.icon, iconResult.icon)
        assertEquals(othersInfo.color, iconResult.tint)
    }

    @Test
    fun testGetTransactionIcon_overrideToOthers_usesOthers() {
        val result = IconProvider.getTransactionIcon("Piri Piri Flaming Grill", "Others")
        val iconResult: IconResource.VectorIcon = result as? IconResource.VectorIcon
            ?: throw AssertionError("Expected VectorIcon but got $result")
        val othersInfo = CategoryMapping.categories["Others"]!!
        assertEquals(othersInfo.icon, iconResult.icon)
        assertEquals(othersInfo.color, iconResult.tint)
    }

    // #760: a user category with an emoji renders that emoji; without one it
    // keeps the default vector icon but in the user's color.
    @Test
    fun testGetTransactionIcon_userEmojiCategory() {
        try {
            CategoryMapping.userStyles["Pets"] = CategoryMapping.UserStyle("#E53935", "\uD83D\uDC36")
            CategoryMapping.userStyles["Plants"] = CategoryMapping.UserStyle("#43A047", null)

            val emoji = IconProvider.getTransactionIcon("Unknown Shop", "Pets")
            assertTrue(emoji is IconResource.Emoji, "Expected Emoji but got $emoji")
            assertEquals("\uD83D\uDC36", (emoji as IconResource.Emoji).emoji)

            // A recognised brand logo leads; the emoji stays the category's own glyph for its badge.
            val branded = IconProvider.getTransactionIcon("Starbucks", "Pets")
            assertTrue(branded is IconResource.DrawableResource, "Expected the brand logo but got $branded")
            assertEquals("\uD83D\uDC36", (IconProvider.getCategoryIcon("Starbucks", "Pets") as IconResource.Emoji).emoji)
            assertTrue(IconProvider.getTransactionIcon("Starbucks", null) is IconResource.DrawableResource)

            val vector = IconProvider.getTransactionIcon("Unknown Shop", "Plants") as IconResource.VectorIcon
            assertEquals(CategoryMapping.categories["Others"]!!.icon, vector.icon)
            assertEquals(CategoryMapping.colorFor("Plants", "#43A047"), vector.tint)
        } finally {
            CategoryMapping.userStyles.clear()
        }
    }

    // A category given an icon from the picker shows it; a brand logo still leads, with the
    // picked icon as the category's own glyph. A key this build doesn't know falls back to
    // the default icon, never to text.
    @Test
    fun testGetTransactionIcon_pickedIcon() {
        try {
            val pizza = CategoryIconLibrary.sections.flatMap { it.icons }.first { it.key == "pizza" }
            CategoryMapping.userStyles["Treats"] = CategoryMapping.UserStyle("#E53935", pizza.stored)
            CategoryMapping.userStyles["Future"] = CategoryMapping.UserStyle("#43A047", "icon:not_in_this_build")

            val picked = IconProvider.getTransactionIcon("Unknown Shop", "Treats") as IconResource.VectorIcon
            assertEquals(pizza.vector, picked.icon)
            assertEquals(CategoryMapping.colorFor("Treats"), picked.tint)
            assertEquals(null, CategoryMapping.emojiFor("Treats"))

            val branded = IconProvider.getTransactionIcon("Starbucks", "Treats")
            assertTrue(branded is IconResource.DrawableResource, "Expected the brand logo but got $branded")
            val badge = IconProvider.getCategoryIcon("Starbucks", "Treats") as IconResource.VectorIcon
            assertEquals(pizza.vector, badge.icon)
            assertEquals(CategoryMapping.colorFor("Treats"), badge.tint)

            val unknown = IconProvider.getTransactionIcon("Unknown Shop", "Future") as IconResource.VectorIcon
            assertEquals(CategoryMapping.categories["Others"]!!.icon, unknown.icon)
            assertEquals(null, CategoryMapping.emojiFor("Future"))
        } finally {
            CategoryMapping.userStyles.clear()
        }
    }

    // Only an un-renamed built-in is translated; a name the user typed shows as typed.
    @Test
    fun testLabelRes_translatesOnlyBuiltins() {
        try {
            assertEquals(com.pennywiseai.tracker.R.string.category_food_dining, CategoryMapping.labelRes("Food & Dining"))
            assertEquals(com.pennywiseai.tracker.R.string.category_tax, CategoryMapping.labelRes("Tax")) // not seeded, still auto-assigned
            assertEquals(null, CategoryMapping.labelRes("Pets"))
            assertEquals(com.pennywiseai.tracker.R.string.category_subscriptions, CategoryMapping.labelRes("Subscriptions")) // add-subscription default

            CategoryMapping.userStyles["Travel"] = CategoryMapping.UserStyle("#00BCD4", null, isBuiltin = true)
            assertEquals(com.pennywiseai.tracker.R.string.category_travel, CategoryMapping.labelRes("Travel"))

            // Shopping renamed to "Groceries" after the real Groceries was renamed away.
            CategoryMapping.userStyles["Groceries"] = CategoryMapping.UserStyle("#FF9900", null, builtinKey = "Shopping")
            assertEquals(null, CategoryMapping.labelRes("Groceries"))
            // A user's own category that took a freed built-in name.
            CategoryMapping.userStyles["Salary"] = CategoryMapping.UserStyle("#4CAF50", null)
            assertEquals(null, CategoryMapping.labelRes("Salary"))
        } finally {
            CategoryMapping.userStyles.clear()
        }
    }

    // Background callers decide from loaded rows, so an unmirrored userStyles can't mistranslate.
    @Test
    fun testLabelRes_fromRows() {
        val rows = listOf(
            CategoryEntity(name = "Travel", color = "#00BCD4", isSystem = true, systemName = "Travel"),
            CategoryEntity(name = "Groceries", color = "#FF9900"), // user's own, on a freed built-in name
            CategoryEntity(name = "Salary", color = "#4CAF50", isSystem = true, systemName = "Shopping") // renamed built-in
        )
        assertEquals(com.pennywiseai.tracker.R.string.category_travel, CategoryMapping.labelRes("Travel", rows))
        assertEquals(null, CategoryMapping.labelRes("Groceries", rows))
        assertEquals(null, CategoryMapping.labelRes("Salary", rows))
        assertEquals(com.pennywiseai.tracker.R.string.category_tax, CategoryMapping.labelRes("Tax", rows)) // no row, still auto-assigned
        assertEquals(null, CategoryMapping.labelRes("Pets", rows))
    }
}

// Helper function to test categorization
private fun getCategory(merchantName: String): String {
    return com.pennywiseai.tracker.ui.icons.CategoryMapping.getCategory(merchantName)
}
