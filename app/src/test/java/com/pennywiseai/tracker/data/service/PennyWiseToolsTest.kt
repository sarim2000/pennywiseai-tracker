package com.pennywiseai.tracker.data.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class PennyWiseToolsTest {
    private val schemas = (listOf(AddTransactionsTool()) + PennyWiseTools.others)
        .map { Json.parseToJsonElement(it.getToolDescriptionJsonString()).jsonObject }

    @Test
    fun `the model is offered every tool the app answers`() {
        assertEquals(
            setOf(
                PennyWiseTools.ADD_TRANSACTIONS, PennyWiseTools.COMPARE_SPENDING, PennyWiseTools.DELETE_TRANSACTION,
                PennyWiseTools.PLANNING_STATUS, PennyWiseTools.QUERY_SPENDING, PennyWiseTools.UPDATE_TRANSACTION
            ),
            schemas.map { it.getValue("name").jsonPrimitive.content }.toSet()
        )
    }

    @Test
    fun `every parameter is required, so the model never leaves one out`() {
        schemas.forEach { schema ->
            val parameters = schema.getValue("parameters").jsonObject
            assertEquals(
                parameters.getValue("properties").jsonObject.keys.toList(),
                parameters.getValue("required").jsonArray.map { it.jsonPrimitive.content }
            )
        }
    }
}
