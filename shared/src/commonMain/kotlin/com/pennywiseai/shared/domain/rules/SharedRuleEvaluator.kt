package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.usecase.AiSmsValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only [fields] enter history. [newTags] are saved on the transaction itself. */
internal data class SharedRuleApplicationDraft(
    val ruleId: String,
    val ruleName: String,
    val fields: List<String>,
    val newTags: List<String> = emptyList()
) {
    override fun toString(): String = "SharedRuleApplicationDraft(fields=$fields)"
}

/** A change to the tag set of a newly captured transaction. */
@ConsistentCopyVisibility
internal data class RuleTagAction private constructor(val add: Boolean, val name: String) {
    override fun toString(): String = "RuleTagAction(add=$add)"

    companion object {
        fun parse(type: String?, value: String?): RuleTagAction? {
            if (type != "ADD_TAG" && type != "REMOVE_TAG") return null
            val name = value?.let(Tags::normalize) ?: return null
            if (name.any { it.isISOControl() }) return null
            return RuleTagAction(type == "ADD_TAG", name)
        }
    }
}

/** Private input for a single evaluation. The default debug description contains neither text field. */
internal class RuleTextEvidence private constructor(val narration: String?, val sourceSms: String?) {
    companion object {
        val none = RuleTextEvidence(null, null)

        fun localNote(note: String?): RuleTextEvidence =
            RuleTextEvidence(note?.takeUnless { it == AiSmsValidator.AI_NOTE }, null)

        fun originalBankMessage(body: String): RuleTextEvidence =
            RuleTextEvidence(null, body.takeIf { it.isNotBlank() })
    }
}

/**
 * Evaluates stored Smart Rules against transactions entering through the
 * statement or bank message import pipeline.
 *
 * Rules run on *parsed* data only — a manually added transaction carries the
 * category the user just picked, and a rule silently overriding an explicit
 * choice would be surprising. This mirrors Android, where the RuleEngine sits
 * in the SMS parsing pipeline.
 *
 * Supports the original single-merchant rule and compound rule arrays that
 * use Android's condition and action keys. An unsupported condition or
 * action invalidates the rule so a partial evaluation cannot misclassify a row.
 */
object SharedRuleEvaluator {

    private val json = Json { ignoreUnknownKeys = true }
    private val amountComparisons = setOf("LESS_THAN", "GREATER_THAN", "EQUALS")
    private val privateTextComparisons = setOf("CONTAINS", "EQUALS", "STARTS_WITH")

    /** What a matched rule wants to change; null fields mean "leave as is". */
    @ConsistentCopyVisibility
    data class Adjustment internal constructor(
        val category: String?,
        val transactionType: String?,
        val ruleId: String,
        val ruleName: String,
        private val tagActions: List<RuleTagAction>
    ) {
        constructor(category: String?, transactionType: String?, ruleId: String, ruleName: String) :
            this(category, transactionType, ruleId, ruleName, emptyList())

        internal val editsTags: Boolean get() = tagActions.isNotEmpty()

        internal fun application(before: Subject, after: SharedTransaction): SharedRuleApplicationDraft? {
            val tags = mutableMapOf<String, String>()
            for (action in tagActions) {
                val key = checkNotNull(Tags.key(action.name))
                if (action.add) tags.getOrPut(key) { action.name } else tags.remove(key)
            }
            val fields = buildList {
                if (after.category != before.category) add("CATEGORY")
                if (after.transactionType.name != before.type) add("TYPE")
                if (tags.isNotEmpty()) add("TAGS")
            }
            if (fields.isEmpty()) return null
            return SharedRuleApplicationDraft(ruleId, ruleName, fields, tags.values.toList())
        }
    }

    data class Subject(
        val merchant: String,
        val bank: String? = null,
        val category: String? = null,
        val type: String? = null,
        val amountMinor: Long? = null,
        val currency: String? = null,
        val ruleLocalTimestamp: String? = null,
        val accountKey: String? = null
    ) {
        internal val calendarTime by lazy { ruleLocalTimestamp?.let(RuleCalendarTime::parse) }
        internal val account by lazy { accountKey?.let(RuleAccountIdentity::parse) }
    }

    fun isValidAmountThreshold(value: String): Boolean = RuleAmountThreshold.parse(value) != null

    fun isValidCalendarCondition(field: String, operator: String, value: String): Boolean =
        RuleCalendarCondition.supports(field, operator, value)

    fun normalizeCalendarConditionValue(value: String): String = RuleCalendarCondition.normalize(value)

    fun isValidAccountCondition(operator: String, value: String): Boolean = RuleAccountIdentity.supports(operator, value)

    fun isValidTagAction(actionType: String, value: String): Boolean = RuleTagAction.parse(actionType, value) != null

    fun accountConditionValue(bankName: String, accountLast4: String): String? =
        RuleAccountIdentity.from(bankName, accountLast4)?.key

    internal fun supportsAmountCondition(operator: String?, value: String): Boolean =
        operator in amountComparisons && isValidAmountThreshold(value)

    /** A historical application is restricted to category edits so ledger balances stay intact. */
    internal fun historicalCategory(rule: SharedRuleItem, subject: Subject, localNote: String? = null): String? {
        if (!rule.isEnabled) return null
        val record = SharedRuleEntity(
            id = rule.id,
            name = rule.name,
            priority = rule.priority,
            conditionsJson = rule.conditionsJson,
            actionsJson = rule.actionsJson,
            isActive = true,
            isSystemTemplate = false,
            createdAtEpochMillis = 0,
            updatedAtEpochMillis = 0
        )
        val action = adjustmentIfMatched(record, subject, RuleTextEvidence.localNote(localNote)) ?: return null
        return action.category?.takeIf { action.transactionType == null && !action.editsTags && it != subject.category }
    }

    data class Subject(
        val merchant: String,
        val bank: String? = null,
        val category: String? = null,
        val type: String? = null
    )

    /**
     * Returns the adjustment from the first matching active rule, or null.
     * Rules are tried in ascending [SharedRuleEntity.priority] order (then by
     * creation time for stability); the first match wins, matching the
     * priority semantics the rules screen exposes.
     */
    fun firstMatch(rules: List<SharedRuleEntity>, merchantName: String): Adjustment? =
        firstMatch(rules, Subject(merchantName))

    fun firstMatch(rules: List<SharedRuleEntity>, subject: Subject): Adjustment? =
        firstMatch(rules, subject, RuleTextEvidence.none)

    internal fun firstMatch(rules: List<SharedRuleEntity>, subject: Subject, evidence: RuleTextEvidence): Adjustment? =
        rules
            .asSequence()
            .filter { it.isActive }
            .sortedWith(compareBy({ it.priority }, { it.createdAtEpochMillis }))
            .mapNotNull { rule -> adjustmentIfMatched(rule, subject, evidence) }
            .firstOrNull()

    /** Android checks blocking rules before ordinary mutations, irrespective of the mutation priority. */
    fun blocksBankCapture(rules: List<SharedRuleEntity>, subject: Subject): Boolean =
        blocksBankCapture(rules, subject, RuleTextEvidence.none)

    internal fun blocksBankCapture(rules: List<SharedRuleEntity>, subject: Subject, evidence: RuleTextEvidence): Boolean = rules.any { rule ->
        if (!rule.isActive) return@any false
        val action = (parse(rule.actionsJson) as? JsonArray)?.singleOrNull() as? JsonObject ?: return@any false
        action.stringOrNull("actionType") == "BLOCK" &&
            action.stringOrNull("field") == "CATEGORY" &&
            action.stringOrNull("value") == "" &&
            matches(rule, subject, evidence)
    }

    private fun matches(rule: SharedRuleEntity, subject: Subject, evidence: RuleTextEvidence): Boolean =
        when (val conditions = parse(rule.conditionsJson)) {
            is JsonObject -> {
                val keyword = conditions.stringOrNull("value")?.trim().orEmpty()
                conditions.stringOrNull("type") == "merchant_contains" && keyword.isNotEmpty() &&
                    subject.merchant.trim().contains(keyword, ignoreCase = true)
            }
            is JsonArray -> matchesCompound(conditions, subject, evidence)
            else -> false
        }

    private fun adjustmentIfMatched(rule: SharedRuleEntity, subject: Subject, evidence: RuleTextEvidence): Adjustment? {
        if (!matches(rule, subject, evidence)) return null

        return when (val action = parse(rule.actionsJson)) {
            is JsonObject -> {
                val type = action.stringOrNull("transactionType")?.takeIf { it.isNotBlank() }
                if (type != null && SharedTransactionType.entries.none { it.name == type }) return null
                val category = action.stringOrNull("category")?.takeIf { it.isNotBlank() }
                if (category == null && type == null) return null
                Adjustment(category, type, rule.id, rule.name)
            }
            is JsonArray -> parseActions(rule, action)
            else -> null
        }
    }

    private fun matchesCompound(conditions: JsonArray, subject: Subject, evidence: RuleTextEvidence): Boolean {
        if (conditions.isEmpty()) return false
        var result = false
        for ((index, raw) in conditions.withIndex()) {
            val condition = raw as? JsonObject ?: return false
            val logical = condition.stringOrNull("logicalOperator") ?: "AND"
            if (logical !in setOf("AND", "OR")) return false
            val value = condition.stringOrNull("value")?.takeIf { it.isNotBlank() } ?: return false
            val field = condition.stringOrNull("field")
            val operator = condition.stringOrNull("operator")
            val matched = matchesCondition(field, operator, value, subject, evidence) ?: return false
            result = when {
                index == 0 -> matched
                logical == "OR" -> result || matched
                else -> result && matched
            }
        }
        return result
    }

    private fun matchesCondition(
        field: String?, operator: String?, value: String, subject: Subject, evidence: RuleTextEvidence
    ): Boolean? {
        if (field == "NARRATION" || field == "SMS_TEXT") {
            if (operator !in privateTextComparisons) return null
            val text = (if (field == "NARRATION") evidence.narration else evidence.sourceSms) ?: return false
            return matchesText(text, operator, value)
        }
        if (field == "ACCOUNT") {
            if (operator != "EQUALS" && operator != "NOT_EQUALS") return null
            val expected = RuleAccountIdentity.parse(value) ?: return null
            val actual = subject.account ?: return false
            val sameAccount = actual.matches(expected)
            return if (operator == "EQUALS") sameAccount else !sameAccount
        }
        if (RuleCalendarCondition.hasField(field)) {
            return RuleCalendarCondition.matches(field, operator, value, subject.calendarTime)
        }
        if (field == "AMOUNT") {
            if (operator !in amountComparisons) return null
            val threshold = RuleAmountThreshold.parse(value) ?: return null
            val amount = subject.amountMinor ?: return null
            val currency = subject.currency?.takeIf { code -> code.length == 3 && code.all { it in 'A'..'Z' || it in 'a'..'z' } }
                ?: return null
            val comparison = threshold.compareTransactionAmount(amount, currency)
            return when (operator) {
                "LESS_THAN" -> comparison < 0
                "GREATER_THAN" -> comparison > 0
                "EQUALS" -> comparison == 0
                else -> null
            }
        }
        val text = when (field) {
            "MERCHANT" -> subject.merchant.trim()
            "BANK_NAME" -> subject.bank.orEmpty()
            "CATEGORY" -> subject.category.orEmpty()
            "TYPE" -> subject.type.orEmpty()
            else -> return null
        }
        if (field == "TYPE" &&
            (SharedTransactionType.entries.none { it.name == value } || operator !in setOf("EQUALS", "NOT_EQUALS"))
        ) return null
        return matchesText(text, operator, value)
    }

    private fun matchesText(text: String, operator: String?, value: String): Boolean? =
        when (operator) {
            "CONTAINS" -> text.contains(value, ignoreCase = true)
            "EQUALS" -> text.equals(value, ignoreCase = true)
            "NOT_EQUALS" -> !text.equals(value, ignoreCase = true)
            "STARTS_WITH" -> text.startsWith(value, ignoreCase = true)
            else -> null
        }

    private fun parseActions(rule: SharedRuleEntity, actions: JsonArray): Adjustment? {
        var category: String? = null
        var transactionType: String? = null
        val tagActions = mutableListOf<RuleTagAction>()
        for (raw in actions) {
            val action = raw as? JsonObject ?: return null
            val field = action.stringOrNull("field")
            val type = action.stringOrNull("actionType")
            val value = action.stringOrNull("value")
            if (field == "TAGS") {
                if (action.keys != setOf("field", "actionType", "value")) return null
                tagActions += RuleTagAction.parse(type, value) ?: return null
            } else {
                if (type != "SET" || value.isNullOrBlank()) return null
                when (field) {
                    "CATEGORY" -> category = value
                    "TYPE" -> transactionType = SharedTransactionType.entries.firstOrNull { it.name == value }?.name ?: return null
                    else -> return null
                }
            }
        }
        if (category == null && transactionType == null && tagActions.isEmpty()) return null
        return Adjustment(category, transactionType, rule.id, rule.name, tagActions)
    }

    private fun parse(raw: String) = try {
        json.parseToJsonElement(raw)
    } catch (_: Exception) {
        null
    }

    /**
     * The string at [key], or null when absent or not a primitive — a
     * non-primitive (`"value": {…}`) must make the rule a non-match, never an
     * exception: this runs inside the import pipeline, and a throw here would
     * abort the whole statement import over one bad rule.
     */
    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
