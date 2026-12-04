package com.pennywiseai.shared.data.backup

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SharedAndroidRuleAmountBackupTest {
    @Test
    fun fullAndroidBackupKeepsExactAmountConditionsAndCountsUnsupportedOnes() {
        val exact = """[{"field":"AMOUNT","operator":"EQUALS","value":"-1.25001e-8"}]"""
        val invalid = """[{"field":"AMOUNT","operator":"EQUALS","value":"NaN"}]"""
        val unsupported = """[{"field":"AMOUNT","operator":"LESS_THAN_OR_EQUAL","value":"18.5000"}]"""
        val rows = listOf(exact, invalid, unsupported).mapIndexed { index, conditions ->
            buildJsonObject {
                put("id", "fixture-amount-rule-$index")
                put("name", "Fixture Amount Rule $index")
                put("priority", index)
                put("conditions", conditions)
                put("actions", """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Category"}]""")
                put("createdAt", "2026-06-15T00:00:00")
                put("updatedAt", "2026-06-15T00:00:10")
                put("isActive", true)
            }
        }
        val archive = buildJsonObject {
            put("_format", "PennyWise Backup v1.3")
            put("database", buildJsonObject { put("rules", JsonArray(rows)) })
        }
        val preview = SharedAndroidBackupReader.parse(archive.toString(), "UTC")
        val rule = assertNotNull(preview.snapshot?.extras?.rules).single()
        assertEquals("fixture-amount-rule-0", rule.id)
        assertEquals(exact, rule.conditionsJson)
        assertEquals(2, preview.unsupportedSections["unsupported_smart_rules"])
    }
}
