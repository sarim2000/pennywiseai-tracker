package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharedRuleEvaluatorTest {

    private fun rule(
        id: String = "r1",
        keyword: String = "swiggy",
        category: String? = "Food & Dining",
        type: String? = null,
        active: Boolean = true,
        priority: Int = 0,
        createdAt: Long = 0L,
        conditionsJson: String? = null
    ) = SharedRuleEntity(
        id = id,
        name = "rule-$id",
        priority = priority,
        conditionsJson = conditionsJson
            ?: """{"type":"merchant_contains","value":"$keyword"}""",
        actionsJson = buildString {
            append("{")
            category?.let { append("\"category\":\"$it\"") }
            if (category != null && type != null) append(",")
            type?.let { append("\"transactionType\":\"$it\"") }
            append("}")
        },
        isActive = active,
        isSystemTemplate = false,
        createdAtEpochMillis = createdAt,
        updatedAtEpochMillis = createdAt
    )

    @Test
    fun matches_case_insensitively_and_returns_the_action() {
        val hit = SharedRuleEvaluator.firstMatch(listOf(rule()), "SWIGGY BANGALORE")
        assertEquals("Food & Dining", hit?.category)
        assertNull(hit?.transactionType)
    }

    @Test
    fun inactive_rules_never_match() {
        assertNull(SharedRuleEvaluator.firstMatch(listOf(rule(active = false)), "Swiggy"))
    }

    @Test
    fun lower_priority_value_wins_when_both_match() {
        val hit = SharedRuleEvaluator.firstMatch(
            listOf(
                rule(id = "late", category = "Late", priority = 5),
                rule(id = "early", category = "Early", priority = 1)
            ),
            "swiggy order"
        )
        assertEquals("Early", hit?.category)
    }

    @Test
    fun malformed_or_unknown_condition_shapes_are_non_matches_not_errors() {
        val malformed = rule(conditionsJson = "not json at all")
        val unknownType = rule(conditionsJson = """{"type":"amount_over","value":"100"}""")
        assertNull(SharedRuleEvaluator.firstMatch(listOf(malformed, unknownType), "swiggy"))
    }

    @Test
    fun non_primitive_fields_are_non_matches_not_exceptions() {
        // Valid JSON whose fields aren't primitives must not throw — this runs
        // inside the import pipeline, where an exception aborts the whole
        // statement import over one bad rule.
        val objectValue = rule(conditionsJson = """{"type":"merchant_contains","value":{"nested":true}}""")
        val arrayType = rule(conditionsJson = """{"type":["merchant_contains"],"value":"swiggy"}""")
        assertNull(SharedRuleEvaluator.firstMatch(listOf(objectValue, arrayType), "swiggy"))

        // A matching condition with a non-primitive action field: the broken
        // field is ignored; with no usable action left, the rule is a non-match.
        val badAction = SharedRuleEntity(
            id = "bad-action", name = "bad", priority = 0,
            conditionsJson = """{"type":"merchant_contains","value":"swiggy"}""",
            actionsJson = """{"category":{"x":1}}""",
            isActive = true, isSystemTemplate = false,
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        assertNull(SharedRuleEvaluator.firstMatch(listOf(badAction), "swiggy"))
    }

    @Test
    fun action_can_change_the_transaction_type() {
        val hit = SharedRuleEvaluator.firstMatch(
            listOf(rule(keyword = "salary", category = null, type = "INCOME")),
            "SALARY CREDIT AUG"
        )
        assertEquals("INCOME", hit?.transactionType)
        assertNull(hit?.category)
    }

    @Test
    fun application_records_changed_fields_only() {
        val subject = SharedRuleEvaluator.Subject("Sample Merchant", "Sample Bank", "Others", "EXPENSE")
        val adjustment = SharedRuleEvaluator.Adjustment("Groceries", "INCOME", "rule-1", "Sample Rule")
        val changed = SharedTransaction(
            amountMinor = 500,
            merchantName = subject.merchant,
            bankName = subject.bank,
            category = "Groceries",
            transactionType = SharedTransactionType.INCOME,
            occurredAtEpochMillis = 1
        )
        assertEquals(
            SharedRuleApplicationDraft("rule-1", "Sample Rule", listOf("CATEGORY", "TYPE")),
            adjustment.application(subject, changed)
        )
        assertEquals(listOf("TYPE"), adjustment.application(subject.copy(category = changed.category), changed)?.fields)
        assertNull(adjustment.application(subject.copy(category = changed.category, type = "INCOME"), changed))
    }

    @Test
    fun empty_action_is_a_non_match() {
        assertNull(
            SharedRuleEvaluator.firstMatch(
                listOf(rule(category = null, type = null)),
                "swiggy"
            )
        )
    }

    @Test
    fun android_compound_conditions_are_evaluated_left_to_right() {
        val compound = rule(conditionsJson = """
            [
              {"field":"MERCHANT","operator":"CONTAINS","value":"market"},
              {"field":"BANK_NAME","operator":"EQUALS","value":"Sample Bank","logicalOperator":"OR"},
              {"field":"TYPE","operator":"EQUALS","value":"EXPENSE","logicalOperator":"AND"}
            ]
        """.trimIndent()).copy(actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"}]""")
        val buy = SharedRuleEvaluator.Subject("Sample Market", "Other Bank", "Others", "EXPENSE")
        assertEquals("Groceries", SharedRuleEvaluator.firstMatch(listOf(compound), buy)?.category)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(compound), buy.copy(type = "INCOME")))
        assertEquals("Groceries", SharedRuleEvaluator.firstMatch(listOf(compound), buy.copy(merchant = "Shop", bank = "Sample Bank"))?.category)
    }

    @Test
    fun unsupported_condition_or_action_cannot_apply_a_partial_rule() {
        val compound = rule(conditionsJson = """
            [
              {"field":"MERCHANT","operator":"CONTAINS","value":"market"},
              {"field":"SMS_TEXT","operator":"CONTAINS","value":"sample","logicalOperator":"OR"}
            ]
        """.trimIndent())
        assertNull(SharedRuleEvaluator.firstMatch(listOf(compound), "Sample Market"))
        val unknownAction = rule(keyword = "market").copy(
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"},{"field":"TAGS","actionType":"ADD_TAG","value":"sample"}]"""
        )
        assertNull(SharedRuleEvaluator.firstMatch(listOf(unknownAction), "Sample Market"))
    }
}
