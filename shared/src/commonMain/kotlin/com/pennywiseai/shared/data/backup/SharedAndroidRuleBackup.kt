package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.rules.RuleAccountIdentity
import com.pennywiseai.shared.domain.rules.RuleCalendarCondition
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal fun readAndroidBackupRule(row: JsonObject, timeZone: TimeZone): SharedRuleEntity? {
    val template = row["isSystemTemplate"]?.let {
        (it as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
    } ?: false
    if (template) return null
    val entity = SharedRuleEntity(
        id = row.ruleString("id") ?: return null,
        name = row.ruleString("name") ?: return null,
        description = row["description"]?.takeUnless { it == JsonNull }?.let { row.ruleString("description") ?: return null },
        priority = (row["priority"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null,
        conditionsJson = row.ruleString("conditions") ?: return null,
        actionsJson = row.ruleString("actions") ?: return null,
        isActive = (row["isActive"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null,
        isSystemTemplate = false,
        createdAtEpochMillis = row.ruleDate("createdAt", timeZone) ?: return null,
        updatedAtEpochMillis = row.ruleDate("updatedAt", timeZone) ?: return null
    )
    return entity.supportedAndroidBackupRule()
}

/** Preserve the existing array wire, and translate complete legacy iPhone rules to it. */
internal fun SharedRuleEntity.forPortableAndroidExport(): SharedRuleEntity? {
    val conditions = ruleElement(conditionsJson)
    val actions = ruleElement(actionsJson)
    if (conditions is JsonArray && actions is JsonArray) {
        return takeIf {
            conditions.isNotEmpty() && actions.isNotEmpty() && actions.all { raw ->
                val action = raw as? JsonObject
                action?.ruleString("field") != "TAGS" || action.isSupportedTagAction()
            }
        }
    }
    val portableConditions = when (conditions) {
        is JsonArray -> conditions
        is JsonObject -> conditions.legacyMerchantCondition()
        else -> null
    } ?: return null
    val portableActions = when (actions) {
        is JsonArray -> actions
        is JsonObject -> actions.legacySetActions()
        else -> null
    } ?: return null
    val converted = copy(conditionsJson = portableConditions.toString(), actionsJson = portableActions.toString())
    val validated = converted.supportedAndroidBackupRule() ?: return null
    // A hybrid can carry array values that Android normalizes but iOS would never match.
    return converted.takeIf { it == validated }
}

/** Keeps only complete expressions the shared evaluator and iPhone rule editor both support. */
internal fun SharedRuleEntity.supportedAndroidBackupRule(): SharedRuleEntity? {
    if (isSystemTemplate || id.isBlank() || name.isBlank()) return null
    val conditions = ruleArray(conditionsJson)?.map { value ->
        val condition = value as? JsonObject ?: return null
        supportedCondition(condition) ?: return null
    } ?: return null
    val rawActions = ruleArray(actionsJson) ?: return null
    val actions = if (rawActions.singleOrNull() == nativeCaptureBlock) {
        rawActions
    } else {
        val fields = mutableSetOf<String>()
        rawActions.map { value ->
            val action = value as? JsonObject ?: return null
            val field = action.ruleString("field") ?: return null
            if (field == "TAGS") {
                if (!action.isSupportedTagAction()) return null
                return@map action
            }
            if (action.keys != actionKeys || action.ruleString("actionType") != "SET") return null
            if (!fields.add(field)) return null
            val text = action.ruleString("value")?.takeIf { it.isNotBlank() } ?: return null
            when (field) {
                "CATEGORY" -> action
                // Android accepts a case-insensitive TYPE action and trims its value.
                "TYPE" -> action.normalizedType(text.trim()) ?: return null
                else -> return null
            }
        }
    }
    return copy(conditionsJson = JsonArray(conditions).toString(), actionsJson = JsonArray(actions).toString())
}

private fun JsonObject.legacyMerchantCondition(): JsonArray? {
    if (keys != setOf("type", "value") || ruleString("type") != "merchant_contains") return null
    val keyword = ruleString("value")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return JsonArray(listOf(buildJsonObject {
        put("field", "MERCHANT")
        put("operator", "CONTAINS")
        put("value", keyword)
    }))
}

private fun JsonObject.legacySetActions(): JsonArray? {
    if (keys.any { it != "category" && it != "transactionType" } || values.any { it !is JsonPrimitive || !it.isString }) return null
    val category = ruleString("category")?.takeIf { it.isNotBlank() }
    val type = ruleString("transactionType")?.takeIf { it.isNotBlank() }
    if (type != null && SharedTransactionType.entries.none { it.name == type }) return null
    val actions = listOfNotNull(
        category?.let { setAction("CATEGORY", it) },
        type?.let { setAction("TYPE", it) }
    )
    return actions.takeIf { it.isNotEmpty() }?.let(::JsonArray)
}

private fun setAction(field: String, value: String): JsonObject = buildJsonObject {
    put("field", field)
    put("actionType", "SET")
    put("value", value)
}

private fun supportedCondition(condition: JsonObject): JsonObject? {
    if (!condition.keys.all { it in conditionKeys }) return null
    if ("logicalOperator" in condition && condition.ruleString("logicalOperator") !in logicalOperators) return null
    val value = condition.ruleString("value")?.takeIf { it.isNotBlank() } ?: return null
    val comparison = condition.ruleString("operator")
    return when (val field = condition.ruleString("field")) {
        "CATEGORY", "MERCHANT", "BANK_NAME", "NARRATION", "SMS_TEXT" -> condition.takeIf { comparison in textOperators }
        "TYPE" -> if (comparison in typeOperators) condition.normalizedType(value) else null
        "AMOUNT" -> condition.takeIf { SharedRuleEvaluator.supportsAmountCondition(comparison, value) }
        "ACCOUNT" -> condition.takeIf { RuleAccountIdentity.supports(comparison, value) }
        "TRANSACTION_DATE", "TRANSACTION_TIME", "TRANSACTION_HOUR", "TRANSACTION_DAY_OF_WEEK", "TRANSACTION_DAY_OF_MONTH" ->
            if (RuleCalendarCondition.supports(field, comparison, value)) {
                JsonObject(condition + ("value" to JsonPrimitive(RuleCalendarCondition.normalize(value))))
            } else null
        else -> null
    }
}

private val conditionKeys = setOf("field", "operator", "value", "logicalOperator")
private val actionKeys = setOf("field", "actionType", "value")
private val logicalOperators = setOf("AND", "OR")
private val textOperators = setOf("CONTAINS", "EQUALS", "STARTS_WITH")
private val typeOperators = setOf("EQUALS", "NOT_EQUALS")
private val nativeCaptureBlock = JsonObject(
    mapOf("field" to JsonPrimitive("CATEGORY"), "actionType" to JsonPrimitive("BLOCK"), "value" to JsonPrimitive(""))
)

private fun JsonObject.isSupportedTagAction(): Boolean = keys == actionKeys &&
    SharedRuleEvaluator.isValidTagAction(ruleString("actionType").orEmpty(), ruleString("value").orEmpty())

private fun JsonObject.normalizedType(value: String): JsonObject? {
    val type = SharedTransactionType.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: return null
    return JsonObject(this + ("value" to JsonPrimitive(type.name)))
}

private fun JsonObject.ruleString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.ruleDate(key: String, zone: TimeZone): Long? =
    ruleString(key)?.let { value -> runCatching { LocalDateTime.parse(value).toInstant(zone).toEpochMilliseconds() }.getOrNull() }

private fun ruleArray(text: String): JsonArray? =
    (ruleElement(text) as? JsonArray)?.takeIf { it.isNotEmpty() }

private fun ruleElement(text: String): JsonElement? =
    runCatching { Json.parseToJsonElement(text) }.getOrNull()
