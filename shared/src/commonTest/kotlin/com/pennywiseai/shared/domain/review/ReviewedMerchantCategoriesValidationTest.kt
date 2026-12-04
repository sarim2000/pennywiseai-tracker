package com.pennywiseai.shared.domain.review

import com.pennywiseai.shared.domain.merchants.MerchantClassifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ReviewedMerchantCategoriesValidationTest {
    @Test
    fun appliesTheSameWholePayeeKeyAndExplicitSourceBoundsAsTheReview() {
        val input = SharedReviewedMerchantCategoryChange(" Fixture Shop ", " Groceries ", " Food & Dining ")
        assertEquals(
            SharedReviewedMerchantCategoryChange("Fixture Shop", "Groceries", "Food & Dining"),
            validatedMerchantCategoryChanges(listOf(input)).single()
        )
        assertEquals(MerchantClassifier.key("Fixture Shop"), MerchantClassifier.key("   fixture SHOP  "))
        assertNotEquals(MerchantClassifier.key("Test CAFÉ"), MerchantClassifier.key("Test Café"))
        assertFailsWith<IllegalArgumentException> {
            validatedMerchantCategoryChanges(listOf(input, input.copy(merchant = "fixture shop", category = "Travel")))
        }
        assertFailsWith<IllegalArgumentException> { validatedMerchantCategoryChanges(emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            validatedMerchantCategoryChanges((1..21).map { input.copy(merchant = "Fixture $it") })
        }
        for (invalid in listOf(" ", "\u200D", "Fixture\u2028Second line", "Fixture\u202Ename", "X".repeat(101))) {
            assertFailsWith<IllegalArgumentException> { validatedMerchantCategoryChanges(listOf(input.copy(category = invalid))) }
            assertFailsWith<IllegalArgumentException> { validatedMerchantCategoryChanges(listOf(input.copy(fromCategory = invalid))) }
        }
    }

    @Test
    fun refusesChannelsAndRestrictsCaptureToKnownCategoryKinds() {
        for (name in listOf("Unknown Merchant", "UPI Payment", "RTGS", "ATM - Project Road", "Transfer via Mobile")) {
            assertTrue(MerchantClassifier.isPlaceholder(name))
            assertFailsWith<IllegalArgumentException> {
                validatedMerchantCategoryChanges(listOf(SharedReviewedMerchantCategoryChange(name, "Groceries", null)))
            }
        }
        val payee = "Fixture Bank Market"
        assertFalse(MerchantClassifier.isPlaceholder(payee))
        assertTrue(MerchantClassifier.canApply(payee, false, "EXPENSE"))
        assertTrue(MerchantClassifier.canApply(payee, false, "CREDIT"))
        assertTrue(MerchantClassifier.canApply(payee, true, "INCOME"))
        assertFalse(MerchantClassifier.canApply(payee, null, "EXPENSE"))
        assertFalse(MerchantClassifier.canApply(payee, false, "INCOME"))
        assertFalse(MerchantClassifier.canApply(payee, true, "CREDIT"))
        assertFalse(MerchantClassifier.canApply(payee, false, "TRANSFER"))
        assertFalse(MerchantClassifier.canApply(payee, false, "INVESTMENT"))
    }
}
