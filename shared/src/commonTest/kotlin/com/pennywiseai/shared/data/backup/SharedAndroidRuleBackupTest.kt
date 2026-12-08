package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedAndroidRuleBackupTest {
    @Test
    fun importsCompleteRulesAndBlocksWithAndroidMetadataAndCountsEveryUnsupportedRule() {
        val accepted = rule(
            "fixture-original-id",
            name = "Fixture Store Rule",
            conditions = """[$merchant,{"field":"BANK_NAME","operator":"EQUALS","value":"Fixture Bank","logicalOperator":"OR"},
                            {"field":"TYPE","operator":"NOT_EQUALS","value":"income"}]""",
            actions = """[$categoryAction,{"field":"TYPE","actionType":"SET","value":" investment "}]""",
            active = false
        )
        val captureBlock = rule("fixture-capture-block", name = "Fixture Bank Block", actions = """[$block]""")
        val unsupported = listOf(
            rule("fixture-template", system = true),
            rule("fixture-private-comparison", conditions = """[$merchant,{"field":"SMS_TEXT","operator":"NOT_EQUALS","value":"fixture"}]"""),
            rule("fixture-time-condition", conditions = """[{"field":"TRANSACTION_DATE","operator":"EQUALS","value":"2026-02-29"}]"""),
            rule("fixture-comparison", conditions = """[{"field":"MERCHANT","operator":"NOT_EQUALS","value":"Fixture Store"}]"""),
            rule("fixture-unknown-join", conditions = """[{"field":"MERCHANT","operator":"CONTAINS","value":"Fixture","logicalOperator":"XOR"}]"""),
            rule("fixture-tag-action", actions = """[$categoryAction,{"field":"TAGS","actionType":"ADD_TAG","value":" "}]"""),
            rule("fixture-mixed-block", actions = """[$block,$categoryAction]"""),
            rule("fixture-duplicate-action", actions = """[$categoryAction,$categoryAction]"""),
            rule("fixture-unknown-field", actions = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture","futureScope":true}]"""),
            rule("fixture-unsupported-type", actions = """[{"field":"TYPE","actionType":"SET","value":"UNKNOWN"}]"""),
            rule("fixture-ambiguous-id"),
            rule("fixture-ambiguous-id", name = "Fixture Ambiguous")
        )
        val preview = SharedAndroidBackupReader.parse(archive(listOf(accepted, captureBlock) + unsupported), "Asia/Amman")
        val rules = assertNotNull(preview.snapshot?.extras?.rules)
        assertEquals(unsupported.size, preview.unsupportedSections["unsupported_smart_rules"])
        assertEquals(0, preview.skippedRows)
        assertEquals(listOf("fixture-original-id", "fixture-capture-block"), rules.map { it.id })
        val row = rules.first()
        assertEquals("Fixture Store Rule", row.name)
        assertEquals("Fixture local description", row.description)
        assertEquals(-12, row.priority)
        assertFalse(row.isActive)
        assertFalse(row.isSystemTemplate)
        assertEquals(1_781_481_600_000L, row.createdAtEpochMillis)
        assertEquals(1_781_481_620_125L, row.updatedAtEpochMillis)
        val subject = SharedRuleEvaluator.Subject("Sample Shop", "Fixture Bank", "Others", "EXPENSE")
        val active = row.copy(isActive = true)
        val adjustment = SharedRuleEvaluator.firstMatch(listOf(active), subject)
        assertEquals("Fixture Transport", adjustment?.category)
        assertEquals("INVESTMENT", adjustment?.transactionType)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(active), subject.copy(type = "INCOME")))
        assertNull(SharedRuleEvaluator.firstMatch(listOf(row), subject))
        assertTrue(SharedRuleEvaluator.blocksBankCapture(rules, subject.copy(merchant = "Fixture Store Shop")))
        assertFalse(SharedRuleEvaluator.blocksBankCapture(rules, subject))
    }

    @Test
    fun portableTagActionsKeepAndroidNamesAndOrder() {
        val actions = """[$categoryAction,{"field":"TAGS","actionType":"ADD_TAG","value":"Fixture Tag"},{"field":"TAGS","actionType":"REMOVE_TAG","value":"fixture tag"}]"""
        val restored = assertNotNull(SharedAndroidBackupReader.parse(archive(listOf(rule("fixture-tags", actions = actions))), "UTC")
            .snapshot?.extras?.rules).single()
        assertEquals(Json.parseToJsonElement(actions), Json.parseToJsonElement(restored.actionsJson))
        val exported = exportRules(listOf(restored, restored.copy(id = "invalid", actionsJson = actions.replace("REMOVE_TAG", "CLEAR"))))
        assertEquals(1, exported.omittedSections["rules without Android-compatible conditions and actions"])
        val again = SharedAndroidBackupReader.parse(assertNotNull(exported.json), "Asia/Amman")
        assertTrue(again.unsupportedSections.isEmpty())
        assertEquals(listOf(restored), again.snapshot?.extras?.rules)
    }

    @Test
    fun importsCalendarConditionsAndNormalizesLocalizedTimeDigits() {
        val conditions = """
            [{"field":"TRANSACTION_DATE","operator":"EQUALS","value":"2026-06-15"},
             {"field":"TRANSACTION_TIME","operator":"GREATER_THAN_OR_EQUAL","value":"٠٩:٣٠"},
             {"field":"TRANSACTION_TIME","operator":"LESS_THAN_OR_EQUAL","value":"09:30"},
             {"field":"TRANSACTION_HOUR","operator":"EQUALS","value":"9"},
             {"field":"TRANSACTION_DAY_OF_WEEK","operator":"IN","value":"1,7"},
             {"field":"TRANSACTION_DAY_OF_MONTH","operator":"IN","value":"1,15"}]
        """.trimIndent()
        val preview = SharedAndroidBackupReader.parse(archive(listOf(rule("fixture-calendar", conditions = conditions))), "UTC")
        assertTrue(preview.unsupportedSections.isEmpty())
        val restored = assertNotNull(preview.snapshot?.extras?.rules).single()
        assertTrue(restored.conditionsJson.contains("09:30"))
        val subject = SharedRuleEvaluator.Subject("Fixture Shop", ruleLocalTimestamp = "2026-06-15T09:30")
        assertEquals("Fixture Transport", SharedRuleEvaluator.firstMatch(listOf(restored), subject)?.category)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(restored), subject.copy(ruleLocalTimestamp = "2026-06-15")))
    }

    @Test
    fun namedAccountPredicatesRoundTripInTheirAndroidWireFormat() {
        val conditions = """[{"field":"ACCOUNT","operator":"NOT_EQUALS","value":"Fixture Bank||0123"}]"""
        val safe = rule("fixture-account-rule", conditions = conditions)
        val malformed = listOf(
            rule("fixture-wallet-rule", conditions = conditions.replace("0123", "WALLET")),
            rule("fixture-short-rule", conditions = conditions.replace("0123", "123")),
            rule("fixture-condition-rule", conditions = conditions.replace("NOT_EQUALS", "CONTAINS"))
        )
        val preview = SharedAndroidBackupReader.parse(archive(listOf(safe) + malformed), "Asia/Amman")
        assertEquals(3, preview.unsupportedSections["unsupported_smart_rules"])
        val snapshot = assertNotNull(preview.snapshot)
        val restored = assertNotNull(snapshot.extras?.rules).single()
        assertEquals(conditions, restored.conditionsJson)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(restored), SharedRuleEvaluator.Subject("Fixture Shop", bank = "Fixture Bank")))
        val otherAccount = SharedRuleEvaluator.Subject("Fixture Shop", accountKey = "Fixture Bank||0124")
        assertEquals("Fixture Transport", SharedRuleEvaluator.firstMatch(listOf(restored), otherAccount)?.category)
        val result = exportRules(listOf(restored))
        assertTrue(result.omittedSections.isEmpty())
        val again = SharedAndroidBackupReader.parse(assertNotNull(result.json), "Asia/Amman")
        assertEquals(listOf(restored), again.snapshot?.extras?.rules)
    }

    @Test
    fun privateLocalRuleCriteriaRoundTripInUserControlledPortableFiles() {
        val conditions = """[{"field":"SMS_TEXT","operator":"STARTS_WITH","value":"Fixture message"},{"field":"NARRATION","operator":"EQUALS","value":"Fixture description","logicalOperator":"OR"}]"""
        val original = rule("fixture-private-rule", conditions = conditions)
        val preview = SharedAndroidBackupReader.parse(archive(listOf(original)), "Asia/Amman")
        assertTrue(preview.unsupportedSections.isEmpty())
        val restored = assertNotNull(preview.snapshot?.extras?.rules).single()
        assertEquals(Json.parseToJsonElement(conditions), Json.parseToJsonElement(restored.conditionsJson))
        val result = exportRules(listOf(restored))
        assertTrue(result.omittedSections.isEmpty())
        val again = SharedAndroidBackupReader.parse(assertNotNull(result.json), "Asia/Amman")
        assertEquals(listOf(restored), again.snapshot?.extras?.rules)
    }

    @Test
    fun portableIPhoneRuleDatesRoundTripWithTheExportZone() {
        val original = SharedRuleEntity(
            id = "rule-from-iphone", name = "Fixture Portable Rule", priority = 17,
            conditionsJson = """[$merchant]""", actionsJson = """[$categoryAction]""",
            isActive = true, isSystemTemplate = false,
            createdAtEpochMillis = 1_781_481_600_000L, updatedAtEpochMillis = 1_781_481_620_125L
        )
        val source = SharedBackupSnapshot(
            categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = emptyList(),
            extras = SharedBackupExtras(rules = listOf(original))
        )
        val export = SharedAndroidBackupWriter.encode(
            SharedBackupExport(source, emptyList()), "ad27a740-267f-4d80-b440-8481e354037d", "Asia/Amman", original.updatedAtEpochMillis
        )
        val preview = SharedAndroidBackupReader.parse(assertNotNull(export.json), "Asia/Amman")
        assertEquals(listOf(original), preview.snapshot?.extras?.rules)
    }

    @Test
    fun portableExportCanonicalizesLegacyRuleIdsAndTermsWithoutChangingTheirEffect() {
        val original = portableRule(
            id = "rule_1470000000123",
            conditions = """{"type":"merchant_contains","value":"  Fixture & Store  "}""",
            actions = """{"category":"Fixture Transport","transactionType":"INVESTMENT"}"""
        )
        val categoryOnly = original.copy(
            id = "rule_1470000000124", name = "Fixture other", isActive = false,
            actionsJson = """{"category":"Fixture Transport","transactionType":""}"""
        )
        val mixed = original.copy(
            id = "rule_1470000000125", name = "Fixture hybrid",
            conditionsJson = """[$merchant]"""
        )
        val result = exportRules(listOf(original, categoryOnly, mixed))
        assertTrue(result.omittedSections.isEmpty())
        val wire = assertNotNull(result.json)
        val decoded = assertNotNull(SharedAndroidBackupReader.parse(wire, "Asia/Amman").snapshot?.extras?.rules)
        assertEquals(listOf(original.id, categoryOnly.id, mixed.id), decoded.map { it.id })
        assertEquals(
            Json.parseToJsonElement("""[{"field":"MERCHANT","operator":"CONTAINS","value":"Fixture & Store"}]"""),
            Json.parseToJsonElement(decoded.first().conditionsJson)
        )
        assertEquals(
            Json.parseToJsonElement("""[$categoryAction,{"field":"TYPE","actionType":"SET","value":"INVESTMENT"}]"""),
            Json.parseToJsonElement(decoded.first().actionsJson)
        )
        assertEquals(Json.parseToJsonElement("""[$categoryAction]"""), Json.parseToJsonElement(decoded[1].actionsJson))
        for ((before, after) in listOf(original, categoryOnly, mixed).zip(decoded)) {
            assertEquals(before, after.copy(conditionsJson = before.conditionsJson, actionsJson = before.actionsJson))
            for (name in listOf("  the fixture & store shop ", "Fixture Store", "Another Store")) {
                assertEquals(
                    SharedRuleEvaluator.firstMatch(listOf(before), name),
                    SharedRuleEvaluator.firstMatch(listOf(after), name)
                )
            }
        }
    }

    @Test
    fun refusesUnsupportedLegacyConversionsAndPreservesExistingCompoundWire() {
        val androidOnly = portableRule(
            id = "fixture-android-only",
            conditions = """[ { "field":"AMOUNT", "operator":"LESS_THAN", "value":"55" } ]""",
            actions = """[ { "field":"TAGS", "actionType":"ADD_TAG", "value":"Fixture Tag" } ]"""
        )
        val malformed = listOf(
            portableRule("legacy-pattern", """{"type":"unknown","value":"Fixture Store"}"""),
            portableRule("legacy-empty-term", """{"type":"merchant_contains","value":"  "}"""),
            portableRule("legacy-term-type", """{"type":"merchant_contains","value":1}"""),
            portableRule("legacy-extra-condition", """{"type":"merchant_contains","value":"Fixture Store","future":true}"""),
            portableRule("legacy-extra-action", actions = """{"category":"Fixture Transport","future":true}"""),
            portableRule("legacy-empty-action", actions = """{"category":"  ","transactionType":""}"""),
            portableRule("legacy-action-type", actions = """{"category":null,"transactionType":"EXPENSE"}"""),
            portableRule("legacy-bad-type", actions = """{"category":"Fixture Transport","transactionType":"expense"}"""),
            portableRule("legacy-padded-type", actions = """{"category":"Fixture Transport","transactionType":" EXPENSE "}"""),
            portableRule("hybrid-bad-type", actions = """[{"field":"TYPE","actionType":"SET","value":"expense"}]"""),
            portableRule("legacy-unreadable", actions = """{""")
        )
        val result = exportRules(listOf(androidOnly) + malformed)
        assertEquals(malformed.size, result.omittedSections["rules without Android-compatible conditions and actions"])
        val rules = Json.parseToJsonElement(assertNotNull(result.json)).jsonObject.getValue("database").jsonObject.getValue("rules").jsonArray
        val wire = rules.single().jsonObject
        assertEquals(androidOnly.id, wire.getValue("id").jsonPrimitive.content)
        assertEquals(androidOnly.conditionsJson, wire.getValue("conditions").jsonPrimitive.content)
        assertEquals(androidOnly.actionsJson, wire.getValue("actions").jsonPrimitive.content)
    }

    @Test
    fun sharedRulesOnlyFollowExplicitProfileOptIn() {
        val backup = ANDROID_MULTI_PROFILE_BACKUP.replace(
            """"account_balances": [""",
            """"rules": [${rule("fixture-shared-rule")}], "account_balances": ["""
        )
        val source = assertNotNull(SharedAndroidBackupReader.inspect(backup).source)
        val scoped = source.preview(42, includeShared = false, timeZoneId = "UTC")
        assertNull(scoped.snapshot?.extras?.rules)
        assertEquals(1, scoped.excludedSections["rules"])
        val shared = source.preview(42, includeShared = true, timeZoneId = "UTC")
        assertEquals("fixture-shared-rule", shared.snapshot?.extras?.rules?.single()?.id)
        assertNull(shared.excludedSections["rules"])
    }

    private fun archive(rules: List<JsonObject>): String = buildJsonObject {
        put("_format", "PennyWise Backup v1.3")
        put("database", buildJsonObject { put("rules", JsonArray(rules)) })
    }.toString()

    private fun portableRule(
        id: String,
        conditions: String = """{"type":"merchant_contains","value":"Fixture & Store"}""",
        actions: String = """{"category":"Fixture Transport"}"""
    ) = SharedRuleEntity(
        id = id, name = "Fixture portable $id", priority = 17, description = "Fixture local description",
        conditionsJson = conditions, actionsJson = actions, isActive = true, isSystemTemplate = false,
        createdAtEpochMillis = 1_781_481_600_000L, updatedAtEpochMillis = 1_781_481_620_125L
    )

    private fun exportRules(rules: List<SharedRuleEntity>): SharedAndroidBackupWriteResult {
        val snapshot = SharedBackupSnapshot(
            categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = emptyList(),
            extras = SharedBackupExtras(rules = rules)
        )
        return SharedAndroidBackupWriter.encode(
            SharedBackupExport(snapshot, emptyList()), "ad27a740-267f-4d80-b440-8481e354037d", "Asia/Amman", 1_781_481_620_125L
        )
    }

    private fun rule(
        id: String,
        name: String = "Fixture Rule",
        conditions: String = """[$merchant]""",
        actions: String = """[$categoryAction]""",
        active: Boolean = true,
        system: Boolean = false
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("description", "Fixture local description")
        put("priority", -12)
        put("conditions", conditions)
        put("actions", actions)
        put("isActive", active)
        put("isSystemTemplate", system)
        put("createdAt", "2026-06-15T00:00:00")
        put("updatedAt", "2026-06-15T00:00:20.125")
    }

    private companion object {
        const val merchant = """{"field":"MERCHANT","operator":"STARTS_WITH","value":"Fixture Store"}"""
        const val categoryAction = """{"field":"CATEGORY","actionType":"SET","value":"Fixture Transport"}"""
        const val block = """{"field":"CATEGORY","actionType":"BLOCK","value":""}"""
    }
}
