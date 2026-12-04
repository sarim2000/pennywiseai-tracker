package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun tag_actions_fold_in_order_and_audit_only_new_membership() {
        val subject = SharedRuleEvaluator.Subject("Swiggy", category = "Others", type = "EXPENSE")
        val captured = SharedTransaction(
            amountMinor = 500L, merchantName = subject.merchant, category = "Others",
            transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1L
        )
        val add = """{"field":"TAGS","actionType":"ADD_TAG","value":"  Fixture   Travel  "}"""
        val remove = """{"field":"TAGS","actionType":"REMOVE_TAG","value":"fIXTURE travel"}"""
        val reAdd = add.replace("  Fixture   Travel  ", "Fixture TRAVEL")
        val category = """{"field":"CATEGORY","actionType":"SET","value":"Groceries"}"""
        val lower = rule("other", priority = 1)
        val actions = rule().copy(actionsJson = listOf(add, remove, reAdd, add).joinToString(",", "[", "]"))
        val ordered = assertNotNull(SharedRuleEvaluator.firstMatch(listOf(lower, actions), subject))
        val application = assertNotNull(ordered.application(subject, captured))
        assertEquals(listOf("Fixture TRAVEL"), application.newTags)
        assertEquals(listOf("TAGS"), application.fields)
        assertFalse(application.toString().contains("Fixture TRAVEL"))

        for (noOp in listOf("[$remove]", "[$add,$remove]")) {
            val hit = assertNotNull(SharedRuleEvaluator.firstMatch(listOf(lower, rule().copy(actionsJson = noOp)), subject))
            assertNull(hit.application(subject, captured))
            assertEquals(actions.id, hit.ruleId)
        }

        val mixed = actions.copy(actionsJson = "[$category,$remove]")
        val item = SharedRuleItem(mixed.id, mixed.name, mixed.conditionsJson, mixed.actionsJson, true, mixed.priority)
        assertNull(SharedRuleEvaluator.historicalCategory(item, subject))
        val invalid = mixed.copy(actionsJson = "[$category,${add.replace("ADD_TAG", "SET")}]")
        assertNull(SharedRuleEvaluator.firstMatch(listOf(invalid), subject))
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
    fun amountConditionsCompareSignedMajorUnitsAgainstExactUnroundedThresholds() {
        fun matches(amountMinor: Long, currency: String, operator: String, threshold: String): Boolean {
            val condition = """[{"field":"AMOUNT","operator":"$operator","value":"$threshold"}]"""
            return SharedRuleEvaluator.firstMatch(
                listOf(rule(conditionsJson = condition)),
                SharedRuleEvaluator.Subject("Fixture Store", amountMinor = amountMinor, currency = currency)
            ) != null
        }
        assertTrue(matches(1_005, "JOD", "EQUALS", "+1.0050000"))
        assertFalse(matches(1_005, "USD", "EQUALS", "1.005"))
        assertTrue(matches(100, "USD", "LESS_THAN", "1.000000000000000000000000000000001"))
        assertTrue(matches(100, "USD", "GREATER_THAN", ".99999999999999999999999999999999"))
        assertFalse(matches(100, "USD", "EQUALS", "1.00001"))
        assertTrue(matches(-101, "USD", "LESS_THAN", "-1.005"))
        assertTrue(matches(-1_000, "JOD", "GREATER_THAN", "-1.0001"))
        assertTrue(matches(0, "JPY", "EQUALS", "-0.000"))
        assertTrue(matches(100, "JPY", "EQUALS", "1."))
        assertTrue(matches(1_005, "JOD", "EQUALS", "١.٠٠٥"))
        assertTrue(matches(100, "USD", "EQUALS", "1e+00000"))
        assertTrue(matches(1, "USD", "GREATER_THAN", "1e-2147483647"))
        assertTrue(matches(0, "USD", "LESS_THAN", "1e2147483648"))
        assertTrue(matches(Long.MAX_VALUE, "JOD", "EQUALS", "9223372036854775.807"))
        assertTrue(matches(Long.MIN_VALUE, "USD", "EQUALS", "-92233720368547758.08"))
    }

    @Test
    fun malformedAmountConditionsAndMissingMoneyCannotPartiallyApplyViaOr() {
        val previous = """{"field":"MERCHANT","operator":"STARTS_WITH","value":"Fixture"}"""
        val subject = SharedRuleEvaluator.Subject("Fixture Store", amountMinor = 100, currency = "USD")
        for (value in listOf("NaN", ".", "1,000", "1e", "1e2147483649", "0.1e-2147483647", "+-1")) {
            val invalid = rule(conditionsJson = """[$previous,{"field":"AMOUNT","operator":"EQUALS","value":"$value","logicalOperator":"OR"}]""")
            assertNull(SharedRuleEvaluator.firstMatch(listOf(invalid), subject), value)
        }
        val valid = rule(conditionsJson = """[$previous,{"field":"AMOUNT","operator":"EQUALS","value":"1","logicalOperator":"OR"}]""")
        assertNull(SharedRuleEvaluator.firstMatch(listOf(valid), subject.copy(currency = null)))
        assertNull(SharedRuleEvaluator.firstMatch(listOf(valid), subject.copy(amountMinor = null)))
        assertNull(SharedRuleEvaluator.firstMatch(listOf(valid), subject.copy(currency = "XX")))
    }

    @Test
    fun privateTextUsesOnlyTheSuppliedLocalSourceAndAndroidTextComparisons() {
        val subject = SharedRuleEvaluator.Subject("Fixture Market")
        val phrase = "Synthetic note 123"
        for ((operator, typed) in listOf("CONTAINS" to "NOTE", "EQUALS" to phrase.lowercase(), "STARTS_WITH" to "synthetic")) {
            val sms = rule(conditionsJson = """[{"field":"SMS_TEXT","operator":"$operator","value":"$typed"}]""")
            val narration = rule(conditionsJson = """[{"field":"NARRATION","operator":"$operator","value":"$typed"}]""")
            val local = RuleTextEvidence.localNote(phrase)
            val captured = RuleTextEvidence.originalBankMessage(phrase)
            assertNotNull(SharedRuleEvaluator.firstMatch(listOf(sms), subject, captured))
            assertNull(SharedRuleEvaluator.firstMatch(listOf(sms), subject, local))
            assertNotNull(SharedRuleEvaluator.firstMatch(listOf(narration), subject, local))
            assertNull(SharedRuleEvaluator.firstMatch(listOf(narration), subject, captured))
        }
        val generated = RuleTextEvidence.localNote(com.pennywiseai.shared.domain.usecase.AiSmsValidator.AI_NOTE)
        val aiMarker = rule(conditionsJson = """[{"field":"NARRATION","operator":"STARTS_WITH","value":"Read by AI"}]""")
        assertNull(SharedRuleEvaluator.firstMatch(listOf(aiMarker), subject, generated))
        assertFalse(RuleTextEvidence.originalBankMessage(phrase).toString().contains(phrase))
    }

    @Test
    fun unavailableOriginalTextDoesNotMatchEvenNegationAndAllowsAnIndependentOrBranch() {
        val subject = SharedRuleEvaluator.Subject("Fixture Market")
        val sms = """{"field":"SMS_TEXT","operator":"CONTAINS","value":"Fixture"}"""
        val ordinary = """{"field":"MERCHANT","operator":"EQUALS","value":"Fixture Market","logicalOperator":"OR"}"""
        val negative = rule(conditionsJson = """[{"field":"SMS_TEXT","operator":"NOT_EQUALS","value":"Fixture"}]""")
        assertNull(SharedRuleEvaluator.firstMatch(listOf(negative), subject))
        assertNull(SharedRuleEvaluator.firstMatch(listOf(rule(conditionsJson = "[$sms]")), subject))
        assertNotNull(SharedRuleEvaluator.firstMatch(listOf(rule(conditionsJson = "[$sms,$ordinary]")), subject))
    }

    @Test
    fun unsupported_condition_or_action_cannot_apply_a_partial_rule() {
        val compound = rule(conditionsJson = """
            [
              {"field":"MERCHANT","operator":"CONTAINS","value":"market"},
              {"field":"TAGS","operator":"CONTAINS","value":"sample","logicalOperator":"OR"}
            ]
        """.trimIndent())
        assertNull(SharedRuleEvaluator.firstMatch(listOf(compound), "Sample Market"))
        val unknownAction = rule(keyword = "market").copy(
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"},{"field":"MERCHANT","actionType":"APPEND","value":"sample"}]"""
        )
        assertNull(SharedRuleEvaluator.firstMatch(listOf(unknownAction), "Sample Market"))
    }
}
