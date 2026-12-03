package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only field names are recorded. The underlying transaction's values stay in the ledger. */
internal data class SharedRuleApplicationDraft(
    val ruleId: String,
    val ruleName: String,
    val fields: List<String>
)

/**
 * Evaluates stored Smart Rules against transactions entering through the
 * parsing pipeline (statement import). Until this existed, rules were
 * write-only: the screen created and stored them but nothing ever consulted
 * them.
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

    /** What a matched rule wants to change; null fields mean "leave as is". */
    data class Adjustment(
        val category: String?,
        val transactionType: String?,
        val ruleId: String,
        val ruleName: String
    ) {
        internal fun application(before: Subject, after: SharedTransaction): SharedRuleApplicationDraft? {
            val fields = buildList {
                if (after.category != before.category) add("CATEGORY")
                if (after.transactionType.name != before.type) add("TYPE")
            }
            if (fields.isEmpty()) return null
            return SharedRuleApplicationDraft(ruleId, ruleName, fields)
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

    fun accountConditionValue(bankName: String, accountLast4: String): String? =
        RuleAccountIdentity.from(bankName, accountLast4)?.key

    internal fun supportsAmountCondition(operator: String?, value: String): Boolean =
        operator in amountComparisons && isValidAmountThreshold(value)

    /** A historical application is restricted to category edits so ledger balances stay intact. */
    internal fun historicalCategory(rule: SharedRuleItem, subject: Subject): String? {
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
        val action = adjustmentIfMatched(record, subject) ?: return null
        return action.category?.takeIf { action.transactionType == null && it != subject.category }
    }

    /**
     * Returns the adjustment from the first matching active rule, or null.
     * Rules are tried in ascending [SharedRuleEntity.priority] order (then by
     * creation time for stability); the first match wins, matching the
     * priority semantics the rules screen exposes.
     */
    fun firstMatch(rules: List<SharedRuleEntity>, merchantName: String): Adjustment? =
        firstMatch(rules, Subject(merchantName))

    fun firstMatch(rules: List<SharedRuleEntity>, subject: Subject): Adjustment? =
        rules
            .asSequence()
            .filter { it.isActive }
            .sortedWith(compareBy({ it.priority }, { it.createdAtEpochMillis }))
            .mapNotNull { rule -> adjustmentIfMatched(rule, subject) }
            .firstOrNull()

    /** Android checks blocking rules before ordinary mutations, irrespective of the mutation priority. */
    fun blocksBankCapture(rules: List<SharedRuleEntity>, subject: Subject): Boolean = rules.any { rule ->
        if (!rule.isActive) return@any false
        val action = (parse(rule.actionsJson) as? JsonArray)?.singleOrNull() as? JsonObject ?: return@any false
        action.stringOrNull("actionType") == "BLOCK" &&
            action.stringOrNull("field") == "CATEGORY" &&
            action.stringOrNull("value") == "" &&
            matches(rule, subject)
    }

    private fun matches(rule: SharedRuleEntity, subject: Subject): Boolean =
        when (val conditions = parse(rule.conditionsJson)) {
            is JsonObject -> {
                val keyword = conditions.stringOrNull("value")?.trim().orEmpty()
                conditions.stringOrNull("type") == "merchant_contains" && keyword.isNotEmpty() &&
                    subject.merchant.trim().contains(keyword, ignoreCase = true)
            }
            is JsonArray -> matchesCompound(conditions, subject)
            else -> false
        }

    private fun adjustmentIfMatched(rule: SharedRuleEntity, subject: Subject): Adjustment? {
        if (!matches(rule, subject)) return null

        val action = parse(rule.actionsJson)
        val (category, transactionType) = when (action) {
            is JsonObject -> {
                val type = action.stringOrNull("transactionType")?.takeIf { it.isNotBlank() }
                if (type != null && SharedTransactionType.entries.none { it.name == type }) return null
                action.stringOrNull("category")?.takeIf { it.isNotBlank() } to type
            }
            is JsonArray -> parseActions(action) ?: return null
            else -> return null
        }
        if (category == null && transactionType == null) return null
        return Adjustment(
            category = category,
            transactionType = transactionType,
            ruleId = rule.id,
            ruleName = rule.name
        )
    }

    private fun matchesCompound(conditions: JsonArray, subject: Subject): Boolean {
        if (conditions.isEmpty()) return false
        var result = false
        for ((index, raw) in conditions.withIndex()) {
            val condition = raw as? JsonObject ?: return false
            val logical = condition.stringOrNull("logicalOperator") ?: "AND"
            if (logical !in setOf("AND", "OR")) return false
            val value = condition.stringOrNull("value")?.takeIf { it.isNotBlank() } ?: return false
            val field = condition.stringOrNull("field")
            val operator = condition.stringOrNull("operator")
            val matched = matchesCondition(field, operator, value, subject) ?: return false
            result = when {
                index == 0 -> matched
                logical == "OR" -> result || matched
                else -> result && matched
            }
        }
        return result
    }

    private fun matchesCondition(field: String?, operator: String?, value: String, subject: Subject): Boolean? {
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
        return when (operator) {
            "CONTAINS" -> text.contains(value, ignoreCase = true)
            "EQUALS" -> text.equals(value, ignoreCase = true)
            "NOT_EQUALS" -> !text.equals(value, ignoreCase = true)
            "STARTS_WITH" -> text.startsWith(value, ignoreCase = true)
            else -> null
        }
    }

    private fun parseActions(actions: JsonArray): Pair<String?, String?>? {
        var category: String? = null
        var transactionType: String? = null
        for (raw in actions) {
            val action = raw as? JsonObject ?: return null
            if (action.stringOrNull("actionType") != "SET") return null
            val value = action.stringOrNull("value")?.takeIf { it.isNotBlank() } ?: return null
            when (action.stringOrNull("field")) {
                "CATEGORY" -> category = value
                "TYPE" -> transactionType = SharedTransactionType.entries.firstOrNull { it.name == value }?.name ?: return null
                else -> return null
            }
        }
        return category to transactionType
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
