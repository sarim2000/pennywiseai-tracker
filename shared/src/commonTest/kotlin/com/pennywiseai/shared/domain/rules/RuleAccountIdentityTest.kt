package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleAccountIdentityTest {
    @Test
    fun comparesTheWholeBankAndCanonicalSuffix() {
        val subject = SharedRuleEvaluator.Subject("Shop", bank = "Raw sender bank", accountKey = "Fixture Bank||0123")
        assertEquals("Groceries", match("EQUALS", "fixture bank||0123", subject)?.category)
        assertNull(match("EQUALS", "Fixture||0123", subject))
        assertNull(match("EQUALS", "Fixture Bank||4321", subject))
        assertNull(match("NOT_EQUALS", "FIXTURE BANK||0123", subject))
        assertEquals("Groceries", match("NOT_EQUALS", "Other Bank||0123", subject)?.category)
        assertEquals("Groceries", match("NOT_EQUALS", "Fixture Bank||4321", subject)?.category)
    }

    @Test
    fun unknownOrSyntheticIdentitySatisfiesNeitherOperator() {
        for (unknown in listOf(null, "", "Unknown Bank||1234", "UPI (PhonePe)||1234", "Paytm||1234", "Fixture Bank||WALLET", "Fixture Bank||123")) {
            val subject = SharedRuleEvaluator.Subject("Shop", bank = "Fixture Bank", accountKey = unknown)
            assertNull(match("EQUALS", "Fixture Bank||1234", subject))
            assertNull(match("NOT_EQUALS", "Fixture Bank||9999", subject))
        }
        assertNull(RuleAccountIdentity.ledgerKey("Fixture Bank", "1234", "ai_fixture"))
        assertNull(RuleAccountIdentity.ledgerKey("Fixture Bank", null, "parsed-fixture"))
        assertNull(RuleAccountIdentity.ledgerKey(null, "1234", "parsed-fixture"))
        assertEquals("Fixture Bank||0123", RuleAccountIdentity.ledgerKey("Fixture Bank", "0123", "parsed-fixture"))
    }

    @Test
    fun validatesThePortableAccountPredicateWithoutClippingItsValue() {
        val evaluator = SharedRuleEvaluator
        assertTrue(evaluator.isValidAccountCondition("EQUALS", "Fixture Bank||0042"))
        assertTrue(evaluator.isValidAccountCondition("NOT_EQUALS", "Fixture Bank||0042"))
        assertFalse(evaluator.isValidAccountCondition("CONTAINS", "Fixture Bank||0042"))
        for (malformed in listOf(
            "Fixture Bank", "||0042", "Fixture Bank||42", "Fixture Bank||00000042",
            "Fixture Bank||٠٠٤٢", "Fixture Bank||0042||0043", "Fixture Bank ||0042", "Fixture\u202EBank||0042"
        )) {
            assertFalse(evaluator.isValidAccountCondition("EQUALS", malformed))
        }
        assertNull(evaluator.accountConditionValue("Fixture Bank", "00000042"))
    }

    private fun match(operator: String, value: String, subject: SharedRuleEvaluator.Subject) =
        SharedRuleEvaluator.firstMatch(
            listOf(
                SharedRuleEntity(
                    id = "account-rule", name = "Fixture account", priority = 1,
                    conditionsJson = """[{"field":"ACCOUNT","operator":"$operator","value":"$value"}]""",
                    actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"}]""",
                    isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
                )
            ),
            subject
        )
}
