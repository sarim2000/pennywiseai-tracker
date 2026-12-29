package com.pennywiseai.tracker.data.rules

import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.model.rule.supportedOperators
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules are shared between people (#741), so the file has to survive the round
 * trip and has to refuse anything that isn't one.
 */
class RuleSharingCodecTest {

    private fun rule(
        name: String,
        isSystemTemplate: Boolean = false
    ) = TransactionRule(
        name = name,
        description = "Categorise $name",
        priority = 50,
        conditions = listOf(
            RuleCondition(
                field = TransactionField.MERCHANT,
                operator = ConditionOperator.CONTAINS,
                value = name
            )
        ),
        actions = listOf(
            RuleAction(
                field = TransactionField.CATEGORY,
                actionType = ActionType.SET,
                value = "Food & Dining"
            )
        ),
        isSystemTemplate = isSystemTemplate
    )

    @Test
    fun `round trips a rule's matching and its effect`() {
        val original = rule("Zomato")

        val decoded = RuleSharingCodec.decode(RuleSharingCodec.encode(listOf(original)))

        assertEquals(1, decoded.rules.size)
        val imported = decoded.rules.single()
        assertEquals(original.name, imported.name)
        assertEquals(original.description, imported.description)
        assertEquals(original.priority, imported.priority)
        assertEquals(original.conditions, imported.conditions)
        assertEquals(original.actions, imported.actions)
        assertEquals(original.isActive, imported.isActive)
    }

    @Test
    fun `imported rules get fresh ids so a file can be applied twice`() {
        val original = rule("Zomato")

        val imported = RuleSharingCodec.decode(RuleSharingCodec.encode(listOf(original))).rules.single()

        assertNotEquals(original.id, imported.id)
        assertEquals(false, imported.isSystemTemplate)
    }

    @Test
    fun `an export and import keeps which rule was created later`() {
        val older = rule("Zeta").copy(createdAt = 1_000L)
        val newer = rule("Alpha").copy(createdAt = 2_000L)

        // Handed over in the list's order (by name), as the Rules screen holds them.
        val back = RuleSharingCodec.decode(RuleSharingCodec.encode(listOf(newer, older))).rules

        assertEquals(listOf("Zeta", "Alpha"), back.map { it.name })
        assertTrue(back[0].createdAt < back[1].createdAt)
    }

    @Test
    fun `built-in templates are not exported`() {
        val rules = listOf(rule("Zomato"), rule("Salary", isSystemTemplate = true))

        assertEquals(listOf("Zomato"), RuleSharingCodec.exportable(rules).map { it.name })
        assertEquals(listOf("Zomato"), RuleSharingCodec.decode(RuleSharingCodec.encode(rules)).rules.map { it.name })
    }

    @Test
    fun `a file that is not a rule set is rejected`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            RuleSharingCodec.decode("""{"transactions":[]}""")
        }
        assertTrue(error.message!!.isNotBlank())
    }

    @Test
    fun `a newer format version is refused rather than half-read`() {
        val text = """{"version":99,"rules":[]}"""

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `rules missing conditions or actions are dropped`() {
        val text = """
            {"version":1,"rules":[
              {"name":"No conditions","conditions":[],"actions":[
                {"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `unknown keys from a future build are ignored`() {
        val text = """
            {"version":1,"somethingNew":true,"rules":[
              {"name":"Zomato","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertEquals(listOf("Zomato"), RuleSharingCodec.decode(text).rules.map { it.name })
    }

    @Test
    fun `one unusable entry fails the whole file, importing nothing`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Zomato","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]},
              {"name":"No actions","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Swiggy"}],"actions":[]}
            ]}
        """.trimIndent()

        // The usable "Zomato" rule must NOT slip through on its own — a
        // half-applied rule set is worse than a refused one.
        val error = assertThrows(IllegalArgumentException::class.java) {
            RuleSharingCodec.decode(text)
        }
        assertTrue(error.message!!.contains("nothing was imported"))
    }

    @Test
    fun `a name repeated inside one file lands as a single rule`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Zomato","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]},
              {"name":"zomato","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Others"}]}
            ]}
        """.trimIndent()

        val decoded = RuleSharingCodec.decode(text)

        assertEquals(1, decoded.rules.size)
        assertEquals("Zomato", decoded.rules.single().name)
        assertEquals(1, decoded.duplicatedInFile)
    }

    @Test
    fun `an oversized file is refused before it is parsed`() {
        val oversized = "x".repeat((RuleSharingCodec.MAX_FILE_BYTES + 1).toInt())

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(oversized) }
    }

    @Test
    fun `a condition whose value is malformed for its field fails the file`() {
        // Shape-valid (name, one condition, one action) but the AMOUNT comparison
        // is against text, so the rule could never match anything.
        val text = """
            {"version":1,"rules":[
              {"name":"Bad amount","conditions":[
                {"field":"AMOUNT","operator":"LESS_THAN","value":"abc"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `an action with no value where one is required fails the file`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Empty set","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"  "}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `an operator that field never offers fails the file`() {
        // MERCHANT is a text field; the editor never offers a comparison for
        // it, so GREATER_THAN could only come from a hand-written file and
        // would never fire.
        val text = """
            {"version":1,"rules":[
              {"name":"Nonsense","conditions":[
                {"field":"MERCHANT","operator":"GREATER_THAN","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `rules using the negative, list and inclusive operators round-trip (#1481)`() {
        fun one(field: TransactionField, op: ConditionOperator, value: String) = TransactionRule(
            name = "$field $op",
            conditions = listOf(RuleCondition(field, op, value)),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Food & Dining"))
        )
        val originals = listOf(TransactionField.MERCHANT, TransactionField.CATEGORY, TransactionField.NARRATION, TransactionField.BANK_NAME)
            .flatMap { field ->
                listOf(
                    one(field, ConditionOperator.NOT_EQUALS, "Zomato"),
                    one(field, ConditionOperator.NOT_CONTAINS, "Zomato"),
                    one(field, ConditionOperator.IN, "Zomato, Swiggy"),
                    one(field, ConditionOperator.NOT_IN, "Zomato,Swiggy")
                )
            } + listOf(
            one(TransactionField.TRANSACTION_DAY_OF_WEEK, ConditionOperator.NOT_IN, "6,7"),
            one(TransactionField.TRANSACTION_DATE, ConditionOperator.GREATER_THAN_OR_EQUAL, "2026-04-01"),
            one(TransactionField.TRANSACTION_DATE, ConditionOperator.LESS_THAN_OR_EQUAL, "2026-04-30")
        )

        val back = RuleSharingCodec.decode(RuleSharingCodec.encode(originals)).rules

        assertEquals(originals.associate { it.name to it.conditions }, back.associate { it.name to it.conditions })
    }

    @Test
    fun `every field's default operator is one it supports`() {
        // Guards the picker/importer contract: the editor's first offered
        // operator per field must be one the importer would also accept.
        for (field in TransactionField.entries) {
            val operators = supportedOperators(field)
            val actionOnly = setOf(
                TransactionField.TAGS,
                TransactionField.TRANSFER_FROM_ACCOUNT,
                TransactionField.TRANSFER_TO_ACCOUNT,
                TransactionField.EXCLUDE_FROM_ANALYTICS
            )
            if (field in actionOnly) {
                // Action-only fields must not be offered as a condition.
                assertTrue("$field must not be offered as a condition", operators.isEmpty())
            } else {
                assertTrue("$field offers no operators", operators.isNotEmpty())
            }
        }
    }

    @Test
    fun `a tag action round-trips and imports`() {
        val original = TransactionRule(
            name = "Tag Swiggy",
            conditions = listOf(
                RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Swiggy")
            ),
            actions = listOf(
                RuleAction(TransactionField.TAGS, ActionType.ADD_TAG, "Swiggy"),
                RuleAction(TransactionField.TAGS, ActionType.REMOVE_TAG, "Untagged")
            )
        )

        val imported = RuleSharingCodec.decode(RuleSharingCodec.encode(listOf(original))).rules.single()

        assertEquals(original.actions, imported.actions)
    }

    @Test
    fun `a TAGS condition fails the file`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Tag condition","conditions":[
                {"field":"TAGS","operator":"CONTAINS","value":"Swiggy"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `ADD_TAG on a non-TAGS field fails the file`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Dead tag action","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Swiggy"}],
               "actions":[{"field":"CATEGORY","actionType":"ADD_TAG","value":"Swiggy"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `a non-numeric amount equality fails the file`() {
        // "=" is an operator the editor offers for AMOUNT, and it used to skip
        // the numeric check entirely.
        val text = """
            {"version":1,"rules":[
              {"name":"Bad equals","conditions":[
                {"field":"AMOUNT","operator":"EQUALS","value":"abc"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `a date that is not an ISO date fails the file`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Bad date","conditions":[
                {"field":"TRANSACTION_DATE","operator":"EQUALS","value":"21-03-2026"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `a well-formed amount equality and ISO date import fine`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Exact amount","conditions":[
                {"field":"AMOUNT","operator":"EQUALS","value":"499.50"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Food & Dining"}]},
              {"name":"On a date","conditions":[
                {"field":"TRANSACTION_DATE","operator":"EQUALS","value":"2026-03-21"}],
               "actions":[{"field":"CATEGORY","actionType":"SET","value":"Travel"}]}
            ]}
        """.trimIndent()

        assertEquals(
            listOf("Exact amount", "On a date"),
            RuleSharingCodec.decode(text).rules.map { it.name }
        )
    }

    @Test
    fun `an action the engine cannot carry out fails the file`() {
        // APPEND is meaningless for CATEGORY — the engine's applyAction falls to
        // its else branch and the rule silently does nothing.
        val text = """
            {"version":1,"rules":[
              {"name":"Dead action","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Zomato"}],
               "actions":[{"field":"CATEGORY","actionType":"APPEND","value":"x"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `a BLOCK action imports on any field`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Block OTPs","conditions":[
                {"field":"SMS_TEXT","operator":"CONTAINS","value":"OTP"}],
               "actions":[{"field":"AMOUNT","actionType":"BLOCK","value":""}]}
            ]}
        """.trimIndent()

        assertEquals(listOf("Block OTPs"), RuleSharingCodec.decode(text).rules.map { it.name })
    }

    @Test
    fun `a TYPE action whose value is not a transaction type fails the file`() {
        // applyAction falls back to the transaction's existing type when the
        // value won't parse, so the rule would silently do nothing.
        val text = """
            {"version":1,"rules":[
              {"name":"Bad type","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Salary"}],
               "actions":[{"field":"TYPE","actionType":"SET","value":"banana"}]}
            ]}
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) { RuleSharingCodec.decode(text) }
    }

    @Test
    fun `a valid TYPE action imports fine`() {
        val text = """
            {"version":1,"rules":[
              {"name":"Mark as income","conditions":[
                {"field":"MERCHANT","operator":"CONTAINS","value":"Salary"}],
               "actions":[{"field":"TYPE","actionType":"SET","value":"INCOME"}]}
            ]}
        """.trimIndent()

        assertEquals(listOf("Mark as income"), RuleSharingCodec.decode(text).rules.map { it.name })
    }
}
