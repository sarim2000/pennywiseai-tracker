package com.pennywiseai.shared.domain.merchants

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RelayMerchantAliasValidationTest {
    @Test
    fun rawFieldsAreBoundedAndExistingAliasStorageLimitStillApplies() {
        val merchant = "Test Merchant"
        val atLimit = "م".repeat(MerchantAliasNames.MAX_ALIAS_LENGTH)
        val padded = " ".repeat(20) + atLimit
        val prepared = validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange(merchant, padded))).single()
        assertEquals(atLimit, prepared.alias)
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange(merchant, atLimit + "م")))
        }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange("😀".repeat(51), "")))
        }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange(merchant, padded + " ")))
        }
    }

    @Test
    fun rejectsEmptyBatchesControlsAndRepeatedCanonicalKeys() {
        assertFailsWith<IllegalArgumentException> { validateRelayMerchantAliasChanges(emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(List(21) { SharedRelayMerchantAliasChange("Fixture Merchant $it", "Alias") })
        }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange("Fixture Merchant", "\t")))
        }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange("Fixture Merchant", " ")))
        }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange("Fixture\nMerchant", "Alias")))
        }
        assertFailsWith<IllegalArgumentException> {
            validateRelayMerchantAliasChanges(listOf(
                SharedRelayMerchantAliasChange(" Fixture Merchant ", "Alias"),
                SharedRelayMerchantAliasChange("fixture merchant", "")
            ))
        }
        val clear = validateRelayMerchantAliasChanges(listOf(SharedRelayMerchantAliasChange(" Test Merchant ", ""))).single()
        assertEquals("test merchant", clear.key)
        assertNull(clear.alias)
    }
}
