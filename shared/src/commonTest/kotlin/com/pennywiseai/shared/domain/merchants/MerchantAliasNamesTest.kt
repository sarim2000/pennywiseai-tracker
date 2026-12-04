package com.pennywiseai.shared.domain.merchants

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class MerchantAliasNamesTest {
    @Test
    fun keyMatchesWholeNamesIgnoringCaseAndOuterSpacing() {
        assertEquals(MerchantAliasNames.key("Test Merchant"), MerchantAliasNames.key(" TEST MERCHANT "))
        assertNotEquals(MerchantAliasNames.key("Test Merchant"), MerchantAliasNames.key("Test Merchant Square"))
        assertNotEquals(MerchantAliasNames.key("Test Merchant"), MerchantAliasNames.key("Test  Merchant"))
        assertEquals("", MerchantAliasNames.key(" \t "))
    }

    @Test
    fun trimsTheDisplayNameAndBoundsLongOrBlankValues() {
        assertEquals("Test Display", MerchantAliasNames.validatedAlias(" Test Display "))
        assertNull(MerchantAliasNames.validatedAlias("  "))
        val max = "N".repeat(MerchantAliasNames.MAX_ALIAS_LENGTH)
        assertEquals(max, MerchantAliasNames.validatedAlias(max))
        assertNull(MerchantAliasNames.validatedAlias(max + "N"))
    }
}
