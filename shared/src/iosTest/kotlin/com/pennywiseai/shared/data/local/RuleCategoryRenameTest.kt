package com.pennywiseai.shared.data.local

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class RuleCategoryRenameTest {
    @Test
    fun normalCategoryEditWritesCompatibleRulesAtomicallyAndKeepsHistory() = runTest {
        val previous = PennyWiseSharedFacade.shared.profileId
        val profile = NSUUID.UUID().UUIDString.lowercase()
        val path = documentsDatabasePath("pennywise_profile_$profile.db")
        try {
            PennyWiseSharedFacade.selectProfile(profile)
            val facade = PennyWiseSharedFacade.facadeForProfile(profile)
            val database = SharedDataGraph.forProfile(profile).database
            val id = database.categoryDao().appendCustom(
                SharedCategoryEntity(name = "Fixture Category", colorHex = "#223344", createdAtEpochMillis = 1, updatedAtEpochMillis = 1)
            )
            val ruleDao = database.ruleDao()
            val compound = rule(
                "fixture-compound", 10,
                """[{"field":"CATEGORY","operator":"EQUALS","value":"fixture category"}]""",
                """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Category"}]"""
            )
            val legacy = rule(
                "rule_1234", 20,
                """{"type":"merchant_contains","value":"Fixture Category"}""",
                """{"category":"Fixture Category","transactionType":"EXPENSE"}"""
            )
            val other = rule(
                "fixture-unrelated", 30,
                """[{"field":"CATEGORY","operator":"CONTAINS","value":"Fixture Category"}]""",
                """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Category Extension"}]"""
            )
            for (entry in listOf(compound, legacy, other)) ruleDao.upsert(entry)
            val transactionId = database.ledgerDao().insert(
                row = SharedTransactionEntity(
                    amountMinor = 1250, merchantName = "Fixture purchase", category = "Fixture Category",
                    transactionType = "EXPENSE", occurredAtEpochMillis = 11
                ),
                opensAccount = false, now = 11, resolvesUnrecognizedSmsId = null, sourceSmsBody = null,
                application = SharedRuleApplicationDraft(legacy.id, legacy.name, listOf("CATEGORY"))
            )
            val history = database.ruleApplicationDao().getByTransaction(transactionId)

            runFixtureSql(path, """
                CREATE TRIGGER deny_fixture_rule_update BEFORE UPDATE ON shared_transaction_rules
                WHEN OLD.id = 'rule_1234' BEGIN SELECT RAISE(ABORT, 'Fixture write failure'); END
            """.trimIndent())
            assertFalse(facade.updateCategory(id, "Fixture Renamed", "#334455", false))
            assertEquals("Fixture Category", database.categoryDao().getById(id)?.name)
            assertEquals(listOf(compound, legacy, other), ruleDao.listForReview())
            runFixtureSql(path, "DROP TRIGGER deny_fixture_rule_update")

            assertTrue(facade.updateCategoryWithParent(id, "Fixture Renamed", "#334455", false, null))
            assertEquals("Fixture Renamed", database.categoryDao().getById(id)?.name)
            assertEquals(
                listOf(
                    compound.copy(
                        conditionsJson = """[{"field":"CATEGORY","operator":"EQUALS","value":"Fixture Renamed"}]""",
                        actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Renamed"}]"""
                    ),
                    legacy.copy(actionsJson = """{"category":"Fixture Renamed","transactionType":"EXPENSE"}"""),
                    other
                ),
                ruleDao.listForReview()
            )
            assertEquals(history, database.ruleApplicationDao().getByTransaction(transactionId))
            assertEquals(1, history.size)
        } finally {
            PennyWiseSharedFacade.selectProfile(previous)
            SharedDataGraph.forProfile(profile).database.close()
            for (suffix in listOf("", "-shm", "-wal")) {
                NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
            }
        }
    }

    private fun runFixtureSql(path: String, sql: String) {
        val connection = BundledSQLiteDriver().open(path)
        try {
            connection.execSQL(sql)
        } finally {
            connection.close()
        }
    }

    private fun rule(id: String, priority: Int, conditions: String, actions: String) = SharedRuleEntity(
        id = id, name = "Fixture rule $priority", description = "Fixture", priority = priority,
        conditionsJson = conditions, actionsJson = actions, isActive = true, isSystemTemplate = false,
        createdAtEpochMillis = 1, updatedAtEpochMillis = 2
    )
}
