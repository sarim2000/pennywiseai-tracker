package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.local.dao.DuplicateSmsTransactionException
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.mapper.toEntity
import com.pennywiseai.shared.data.statement.SharedStatementCandidate
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RuleHistoryStoreTest {
    private val database = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = database.ledgerDao()
    private val history = database.ruleApplicationDao()
    private val rule = SharedRuleEntity(
        id = "sample-rule", name = "Sample Rule", priority = 0,
        conditionsJson = """{"type":"merchant_contains","value":"Sample"}""",
        actionsJson = """{"category":"Groceries"}""", isActive = true, isSystemTemplate = false,
        createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L
    )
    private val application = SharedRuleApplicationDraft(rule.id, rule.name, listOf("CATEGORY"))

    @AfterTest
    fun close() = database.close()

    @Test
    fun onlyCommittedCaptureAndStatementRowsAreRecordedAndRestoreClearsHistory() = runTest {
        database.ruleDao().upsert(rule)
        val captured = transaction("captured").toEntity()
        val capturedId = ledger.insert(captured, false, 2, null, "Synthetic input", application)
        assertFailsWith<DuplicateSmsTransactionException> {
            ledger.insert(captured, false, 3, null, "Synthetic input", application)
        }
        val stored = history.getByTransaction(capturedId).single()
        assertEquals("[\"CATEGORY\"]", stored.fieldsModifiedJson)
        assertEquals(2L, stored.appliedAtEpochMillis)

        val candidates = listOf(statement("statement"), statement("statement"), statement("manual", application = null))
        assertEquals(2, ledger.commitStatement(candidates, 4))
        assertEquals(0, ledger.commitStatement(candidates, 5))
        assertEquals(2, history.usage().single().count)
        assertEquals(listOf(4L, 2L), history.recent(rule.id).map { it.appliedAtEpochMillis })
        assertTrue(history.recent("missing").isEmpty())

        database.ruleDao().upsert(rule.copy(name = "Renamed Rule", isActive = false))
        assertEquals(2, history.usage().single().count)
        assertEquals(rule.name, history.getByTransaction(capturedId).single().ruleName)

        ledger.softDelete(capturedId, 6)
        assertTrue(history.getByTransaction(capturedId).isEmpty())
        assertEquals(1, history.usage().single().count)
        database.backupDao().replace(SharedBackupTables(emptyList(), emptyList(), emptyList(), emptyList()))
        assertTrue(history.recent(null).isEmpty())
        assertTrue(history.usage().isEmpty())
    }

    @Test
    fun historyLimitsDatesAndCountsAndCascadesADeletedRule() = runTest {
        database.ruleDao().upsert(rule)
        assertEquals(501, ledger.commitStatement(List(501) { statement("statement-$it") }, 2))
        assertEquals(500, history.usage().single().count)
        val recent = history.recent(rule.id)
        assertEquals(50, recent.size)
        assertTrue(recent.zipWithNext().all { (first, second) -> first.transactionId > second.transactionId })
        database.ruleDao().deleteById(rule.id)
        assertTrue(history.recent(null).isEmpty())
    }

    @Test
    fun historicalApplyRecordsOnlyChangedRowsAfterValidation() = runTest {
        database.ruleDao().upsert(rule)
        val item = rule.toItem()
        val first = ledger.insert(transaction("first", "Others").toEntity(), false, 2, null, null)
        val second = ledger.insert(transaction("second").toEntity(), false, 2, null, null)
        assertFailsWith<IllegalArgumentException> { ledger.applyHistoricalCategoryRule(item, listOf(first, second), 3) }
        assertEquals("Others", ledger.byId(first)?.category)
        assertTrue(history.recent(null).isEmpty())

        database.categoryDao().insert(SharedCategoryEntity(name = "Groceries", colorHex = "#ffffff", createdAtEpochMillis = 1, updatedAtEpochMillis = 1))
        assertEquals(1, ledger.applyHistoricalCategoryRule(item, listOf(first, second), 4))
        assertEquals(0, ledger.applyHistoricalCategoryRule(item, listOf(first, second), 5))
        assertEquals("Groceries", ledger.byId(first)?.category)
        assertEquals(first, history.recent(null).single().transactionId)
    }

    @Test
    fun historicalApplyUsesLocalNotesButCannotReevaluateAnOriginalSms() = runTest {
        val notesRule = rule.copy(
            conditionsJson = """[{"field":"NARRATION","operator":"CONTAINS","value":"Fixture note"}]"""
        )
        val smsRule = rule.copy(
            id = "fixture-sms-rule",
            conditionsJson = """[{"field":"SMS_TEXT","operator":"CONTAINS","value":"Fixture original SMS"}]"""
        )
        database.ruleDao().upsert(notesRule)
        database.ruleDao().upsert(smsRule)
        database.categoryDao().insert(SharedCategoryEntity(name = "Groceries", colorHex = "#ffffff", createdAtEpochMillis = 1, updatedAtEpochMillis = 1))
        val note = ledger.insert(transaction("with-note", "Others").copy(note = "Fixture note").toEntity(), false, 2, null, null)
        val sms = ledger.insert(transaction("with-sms", "Others").toEntity(), false, 2, null, "Fixture original SMS")
        val selected = listOf(note, sms)

        assertEquals(0, ledger.applyHistoricalCategoryRule(smsRule.toItem(), selected, 3))
        assertEquals(1, ledger.applyHistoricalCategoryRule(notesRule.toItem(), selected, 4))
        assertEquals("Groceries", ledger.byId(note)?.category)
        assertEquals("Others", ledger.byId(sms)?.category)
        assertEquals(note, history.recent(null).single().transactionId)
    }

    @Test
    fun historicalApplyUsesEachSelectedRowsSignedAmountAndCurrency() = runTest {
        val amountRule = rule.copy(
            conditionsJson = """[{"field":"AMOUNT","operator":"GREATER_THAN","value":"-0.1201"}]"""
        )
        database.ruleDao().upsert(amountRule)
        database.categoryDao().insert(SharedCategoryEntity(name = "Groceries", colorHex = "#ffffff", createdAtEpochMillis = 1, updatedAtEpochMillis = 1))
        val debit = transaction("jod", "Others").copy(amountMinor = -120, currency = "JOD")
        val jod = ledger.insert(debit.toEntity(), false, 2, null, null)
        val usd = ledger.insert(debit.copy(currency = "USD", transactionHash = "usd").toEntity(), false, 2, null, null)

        assertEquals(1, ledger.applyHistoricalCategoryRule(amountRule.toItem(), listOf(jod, usd), 4))
        assertEquals("Groceries", ledger.byId(jod)?.category)
        assertEquals("Others", ledger.byId(usd)?.category)
        assertEquals(-120L, ledger.byId(jod)?.amountMinor)
        assertEquals("JOD", ledger.byId(jod)?.currency)
        assertEquals(jod, history.recent(amountRule.id).single().transactionId)
    }

    @Test
    fun pastRuleUsesTheStoredClockAndLeavesDateOnlyRowsUnmatched() = runTest {
        val clockRule = rule.copy(
            conditionsJson = """[{"field":"TRANSACTION_TIME","operator":"LESS_THAN_OR_EQUAL","value":"00:30"}]"""
        )
        database.ruleDao().upsert(clockRule)
        database.categoryDao().insert(
            SharedCategoryEntity(name = "Groceries", colorHex = "#ffffff", createdAtEpochMillis = 1, updatedAtEpochMillis = 1)
        )
        val precise = ledger.insert(
            transaction("fixture-clock", "Others").copy(ruleLocalTimestamp = "2026-06-15T00:30").toEntity(), false, 2, null, null
        )
        val dateOnly = ledger.insert(
            transaction("fixture-date-only", "Others").copy(ruleLocalTimestamp = "2026-06-15").toEntity(), false, 2, null, null
        )
        assertEquals(1, ledger.applyHistoricalCategoryRule(clockRule.toItem(), listOf(precise, dateOnly), 3))
        assertEquals("Groceries", ledger.byId(precise)?.category)
        assertEquals("Others", ledger.byId(dateOnly)?.category)
    }

    @Test
    fun historicalAccountNegationMatchesOnlyAnEstablishedLedgerPair() = runTest {
        val accountRule = rule.copy(
            conditionsJson = """[{"field":"ACCOUNT","operator":"NOT_EQUALS","value":"Fixture Bank||9999"}]"""
        )
        database.ruleDao().upsert(accountRule)
        database.categoryDao().insert(
            SharedCategoryEntity(name = "Groceries", colorHex = "#ffffff", createdAtEpochMillis = 1, updatedAtEpochMillis = 1)
        )
        val recorded = transaction("fixture-known-account", "Others").copy(bankName = "Fixture Bank", accountLast4 = "0123")
        val rows = listOf(
            recorded,
            recorded.copy(transactionHash = "fixture-no-account", bankName = null),
            recorded.copy(transactionHash = "fixture-generic-bank", bankName = "UPI (PhonePe)"),
            recorded.copy(transactionHash = "ai_fixture"),
            recorded.copy(transactionHash = "fixture-token", accountLast4 = "WALLET")
        )
        val ids = rows.map { ledger.insert(it.toEntity(), false, 2, null, null) }
        assertEquals(1, ledger.applyHistoricalCategoryRule(accountRule.toItem(), ids, 3))
        assertEquals(listOf("Groceries", "Others", "Others", "Others", "Others"), ids.map { ledger.byId(it)?.category })
        assertEquals(listOf(ids.first()), history.recent(rule.id).map { it.transactionId })
    }

    private fun SharedRuleEntity.toItem() = com.pennywiseai.shared.SharedRuleItem(
        id = id, name = name, conditionsJson = conditionsJson, actionsJson = actionsJson, isEnabled = isActive, priority = priority
    )

    private fun transaction(hash: String, category: String = "Groceries") = SharedTransaction(
        amountMinor = 10L, merchantName = "Sample Merchant", category = category,
        transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1L, transactionHash = hash
    )

    private fun statement(hash: String, application: SharedRuleApplicationDraft? = this.application) =
        SharedStatementCandidate(transaction(hash), null, "EXPENSE", null, application)
}
