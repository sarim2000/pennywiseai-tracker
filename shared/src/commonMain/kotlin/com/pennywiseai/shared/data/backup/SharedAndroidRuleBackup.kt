package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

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
            if (action.keys != actionKeys || action.ruleString("actionType") != "SET") return null
            val field = action.ruleString("field") ?: return null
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

private fun supportedCondition(condition: JsonObject): JsonObject? {
    if (!condition.keys.all { it in conditionKeys }) return null
    if ("logicalOperator" in condition && condition.ruleString("logicalOperator") !in logicalOperators) return null
    val value = condition.ruleString("value")?.takeIf { it.isNotBlank() } ?: return null
    val comparison = condition.ruleString("operator")
    return when (condition.ruleString("field")) {
        "CATEGORY", "MERCHANT", "BANK_NAME" -> condition.takeIf { comparison in textOperators }
        "TYPE" -> if (comparison in typeOperators) condition.normalizedType(value) else null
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

private fun JsonObject.normalizedType(value: String): JsonObject? {
    val type = SharedTransactionType.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: return null
    return JsonObject(this + ("value" to JsonPrimitive(type.name)))
}

private fun JsonObject.ruleString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.ruleDate(key: String, zone: TimeZone): Long? =
    ruleString(key)?.let { value -> runCatching { LocalDateTime.parse(value).toInstant(zone).toEpochMilliseconds() }.getOrNull() }

private fun ruleArray(text: String): JsonArray? =
    runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()?.takeIf { it.isNotEmpty() }
