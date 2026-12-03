package com.pennywiseai.shared.domain.review

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ReviewedRuleInputTest {
    @Test
    fun conditionsAndActionsKeepEvaluatorOrderAndOnlyUseSupportedEffects() {
        val input = parseReviewedRuleEdit(
            "create_rule",
            """
            {"name":"Fixture Rule","priority":-20,
             "conditions":[{"field":"MERCHANT","operator":"STARTS_WITH","value":"Fixture"},
                {"field":"BANK_NAME","operator":"EQUALS","value":"Test Bank","logicalOperator":"OR"},
                {"field":"TYPE","operator":"NOT_EQUALS","value":"INCOME","logicalOperator":"AND"}],
             "actions":[{"field":"CATEGORY","actionType":"SET","value":"Transport"},
                {"field":"TYPE","actionType":"SET","value":"INVESTMENT"}]}
            """.trimIndent()
        )
        val rule = assertNotNull(input.propose(null, null, 10))
        val state = rule.asReviewedRuleState()
        assertEquals(listOf("AND", "OR", "AND"), state.conditions.map { it.logicalOperator })
        assertEquals(listOf("CATEGORY", "TYPE"), state.actions.map { it.field })
        assertEquals(-20, state.priority)
        val matches = SharedRuleEvaluator.firstMatch(
            listOf(rule), SharedRuleEvaluator.Subject("Sample", "Test Bank", "Others", "EXPENSE")
        )
        assertEquals("Transport", matches?.category)
        assertEquals("INVESTMENT", matches?.transactionType)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(rule), SharedRuleEvaluator.Subject("Fixture", "Test Bank", "Others", "INCOME")))
    }

    @Test
    fun legacyRuleMetadataUpdateDoesNotRewriteItsEncodingOrDescription() {
        val original = SharedRuleEntity(
            id = "fixture-rule", name = "Fixture Rule", priority = 100,
            conditionsJson = """{"type":"merchant_contains","value":"  Fixture  "}""",
            actionsJson = """{"category":"Transport","transactionType":"EXPENSE"}""",
            isActive = false, isSystemTemplate = false, description = "Fixture local note",
            createdAtEpochMillis = 15, updatedAtEpochMillis = 20
        )
        val before = original.asReviewedRuleState()
        assertNull(before.description)
        assertEquals("Fixture", before.conditions.single().value)
        assertEquals(listOf("CATEGORY", "TYPE"), before.actions.map { it.field })
        val update = parseReviewedRuleEdit("update_rule", """{"id":"fixture-rule","priority":-2147483648}""")
        assertEquals(original.copy(priority = Int.MIN_VALUE), update.propose(original, before, 50))
        val unsafe = parseReviewedRuleEdit("update_rule", """{"id":"fixture-rule","apply_to_past":"all"}""")
        assertFailsWith<IllegalArgumentException> { unsafe.propose(original, before, 50) }
        assertFailsWith<IllegalArgumentException> { original.copy(isSystemTemplate = true).asReviewedRuleState() }
    }

    @Test
    fun malformedUnsupportedAndPrivateProposalFieldsFailClosed() {
        val unsafe = listOf(
            """"description":"fixture private text"""",
            """"enabled":false""",
            """"dry_run":true""",
            """"apply_to_past":true""",
            """"apply_to_past":"all_except_transfers"""",
            """"priority":"100"""",
            """"priority":2147483648""",
            """"name":"Fixture\nRule"""",
            """"conditions":[{"field":"SMS_TEXT","operator":"CONTAINS","value":"fixture"}]""",
            """"conditions":[{"field":"AMOUNT","operator":"EQUALS","value":"15"}]""",
            """"conditions":[{"field":"MERCHANT","operator":"NOT_EQUALS","value":"fixture"}]""",
            """"conditions":[{"field":"TYPE","operator":"CONTAINS","value":"INCOME"}]""",
            """"conditions":[{"field":"TYPE","operator":"EQUALS","value":"EXPENSE","logicalOperator":"XOR"}]""",
            """"actions":[{"field":"CATEGORY","actionType":"BLOCK","value":"Fixture"}]""",
            """"actions":[{"field":"TAGS","actionType":"ADD_TAG","value":"Fixture"}]""",
            """"actions":[{"field":"CATEGORY","actionType":"SET","value":"Transport"},
                         {"field":"CATEGORY","actionType":"SET","value":"Salary"}]"""
        )
        for (fields in unsafe) {
            assertFailsWith<IllegalArgumentException>(fields) {
                parseReviewedRuleEdit("update_rule", """{"id":"fixture-rule",$fields}""")
            }
        }
        assertFailsWith<IllegalArgumentException> {
            parseReviewedRuleEdit("delete_rule", """{"id":"fixture-rule","apply_to_past":"all"}""")
        }
        assertFailsWith<IllegalArgumentException> {
            parseReviewedRuleEdit("create_rule", """{"name":"Fixture","conditions":[],"actions":[]}""")
        }
    }
}
