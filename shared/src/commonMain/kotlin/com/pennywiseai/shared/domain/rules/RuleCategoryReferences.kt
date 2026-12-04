package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Rename whole category values while leaving text predicates and unknown rule data intact. */
internal fun SharedRuleEntity.withCategoryReferencesRenamed(oldName: String, newName: String): SharedRuleEntity {
    if (oldName == newName) return this
    val replacement = JsonPrimitive(newName)
    val updatedConditions = conditionsJson.rewriteRuleJson { expression ->
        if (expression !is JsonArray) return@rewriteRuleJson expression
        expression.replaceCategoryValues(replacement) {
            it.ruleText("operator") == "EQUALS" && it.ruleText("value")?.equals(oldName, ignoreCase = true) == true
        }
    }
    val updatedActions = actionsJson.rewriteRuleJson { expression ->
        when (expression) {
            is JsonArray -> expression.replaceCategoryValues(replacement) {
                it.ruleText("actionType") == "SET" && it.ruleText("value") == oldName
            }
            is JsonObject -> if (expression.ruleText("category") == oldName) {
                JsonObject(expression + ("category" to replacement))
            } else expression
            else -> expression
        }
    }
    return if (updatedConditions == conditionsJson && updatedActions == actionsJson) this
    else copy(conditionsJson = updatedConditions, actionsJson = updatedActions)
}

private inline fun JsonArray.replaceCategoryValues(
    replacement: JsonPrimitive,
    isExactReference: (JsonObject) -> Boolean
): JsonArray = JsonArray(map { element ->
    val row = element as? JsonObject
    if (row != null && row.ruleText("field") == "CATEGORY" && isExactReference(row)) {
        JsonObject(row + ("value" to replacement))
    } else element
})

private inline fun String.rewriteRuleJson(replace: (JsonElement) -> JsonElement): String {
    val before = runCatching { Json.parseToJsonElement(this) }.getOrNull() ?: return this
    val after = replace(before)
    return if (after == before) this else after.toString()
}

private fun JsonObject.ruleText(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
