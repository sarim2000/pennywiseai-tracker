package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RuleCategoryReferencesTest {
    @Test
    fun updatesExactReferencesWithoutRewritingPatternsOrOtherFields() {
        val before = rule(
            conditions = """
                [{"field":"CATEGORY","operator":"EQUALS","value":"fIXTURE expense","logicalOperator":"OR","future":{"enabled":true}},
                 {"field":"CATEGORY","operator":"CONTAINS","value":"Fixture Expense"},
                 {"field":"CATEGORY","operator":"STARTS_WITH","value":"Fixture Expense"},
                 {"field":"CATEGORY","operator":"NOT_EQUALS","value":"Fixture Expense"},
                 {"field":"CATEGORY","operator":"EQUALS","value":"Fixture Expense Extended"},
                 {"field":"MERCHANT","operator":"EQUALS","value":"Fixture Expense"},
                 {"field":"BANK_NAME","operator":"EQUALS","value":"Fixture Expense"}]
            """.trimIndent(),
            actions = """
                [{"field":"CATEGORY","actionType":"SET","value":"Fixture Expense","future":17},
                 {"field":"CATEGORY","actionType":"SET","value":"fixture expense"},
                 {"field":"CATEGORY","actionType":"CLEAR","value":"Fixture Expense"},
                 {"field":"MERCHANT","actionType":"SET","value":"Fixture Expense"},
                 {"field":"TYPE","actionType":"SET","value":"EXPENSE"}]
            """.trimIndent()
        )
        val result = before.withCategoryReferencesRenamed("Fixture Expense", "New \"Fixture\" Category")
        val expectedConditions = before.conditionsJson.replace("\"fIXTURE expense\"", "\"New \\\"Fixture\\\" Category\"")
        val expectedActions = before.actionsJson.replace("\"Fixture Expense\",\"future\"", "\"New \\\"Fixture\\\" Category\",\"future\"")
        assertEquals(Json.parseToJsonElement(expectedConditions), Json.parseToJsonElement(result.conditionsJson))
        assertEquals(Json.parseToJsonElement(expectedActions), Json.parseToJsonElement(result.actionsJson))
        assertEquals(before, result.copy(conditionsJson = before.conditionsJson, actionsJson = before.actionsJson))
    }

    @Test
    fun rewritesLegacyCategoryWhilePreservingLegacyMerchantTermAndRuleId() {
        val conditions = """ { "type":"merchant_contains", "value":"Fixture Expense" } """
        val before = rule(conditions, """{"category":"Fixture Expense","transactionType":"EXPENSE","future":[1,true]}""")
        val renamed = before.withCategoryReferencesRenamed("Fixture Expense", "Fixture expense")
        assertEquals(before.id, renamed.id)
        assertEquals(conditions, renamed.conditionsJson)
        assertEquals(
            Json.parseToJsonElement("""{"category":"Fixture expense","transactionType":"EXPENSE","future":[1,true]}"""),
            Json.parseToJsonElement(renamed.actionsJson)
        )
        val active = renamed.copy(isActive = true)
        assertEquals("Fixture expense", SharedRuleEvaluator.firstMatch(listOf(active), "Fixture Expense test")?.category)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(active), "Fixture refund"))
    }

    @Test
    fun keepsUnreadableAndUnrelatedDocumentsByteForByte() {
        val rule = rule(
            conditions = """[ {"field":"CATEGORY","operator":"EQUALS","value":" Fixture Expense "},true ]""",
            actions = """{"category":false,"transactionType":"EXPENSE"""
        )
        assertSame(rule, rule.withCategoryReferencesRenamed("Fixture Expense", "Other"))
        assertSame(rule, rule.withCategoryReferencesRenamed("Fixture Expense", "Fixture Expense"))

        val mixed = rule.copy(actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Expense"},false]""")
        val renamed = mixed.withCategoryReferencesRenamed("Fixture Expense", "Other")
        assertEquals(mixed.conditionsJson, renamed.conditionsJson)
        assertEquals("""[{"field":"CATEGORY","actionType":"SET","value":"Other"},false]""", renamed.actionsJson)
    }

    private fun rule(conditions: String, actions: String) = SharedRuleEntity(
        id = "rule_12345", name = "Fixture rule", description = "Fixture description", priority = 17,
        conditionsJson = conditions, actionsJson = actions, isActive = false, isSystemTemplate = true,
        createdAtEpochMillis = 1, updatedAtEpochMillis = 2
    )
}
