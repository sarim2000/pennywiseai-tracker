package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.mapper.toDomain
import com.pennywiseai.shared.data.statement.SharedParsedStatementTransaction
import com.pennywiseai.shared.data.statement.SharedStatementImportResult
import com.pennywiseai.shared.data.statement.StatementRulesChanged
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import com.pennywiseai.shared.domain.usecase.ImportStatementUseCase
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StatementBlockRulesTest {
    private val database = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val graph = SharedDataGraph.create(database)
    private val ledger = database.ledgerDao()
    private val editor = database.ruleDao()
    private val statements = ImportStatementUseCase(
        graph.transactionRepository, graph.ruleRepository, graph.merchantMappingRepository, graph.categoryRepository,
        references = { reference -> ledger.statementReferenceRows(reference).map { it.toDomain() } },
        write = { candidates, now -> ledger.commitStatement(candidates, now, database.tagDao()) }
    )

    @AfterTest
    fun close() = database.close()

    @Test
    fun rulesAddedAfterPreviewAbortTheEntireSelectionAgainstItsOriginalFields() = runTest {
        editor.upsert(
            rule("fixture-mutation", """[{"field":"MERCHANT","operator":"STARTS_WITH","value":"Fixture"}]""",
                """[{"field":"CATEGORY","actionType":"SET","value":"Fixture adjusted"},{"field":"TYPE","actionType":"SET","value":"INCOME"},
                    {"field":"TAGS","actionType":"ADD_TAG","value":"Fixture Statement Tag"}]""")
        )
        val preview = statements.previewRows(
            listOf(row("Fixture kept", "Fixture original", "0001"), row("Fixture blocked", "Fixture source", "0002")),
            invalidRows = 3
        )
        assertTrue(preview.rows.all { it.category == "Fixture adjusted" && it.transactionType == "INCOME" })
        assertTrue(preview.rows.all { it.addedTags == listOf("Fixture Statement Tag") })

        editor.upsert(blockRule())
        val selected = listOf(0, 1)
        val result = assertIs<SharedStatementImportResult.RulesChanged>(statements.commit(preview, selected))
        assertTrue(graph.transactionRepository.observeTransactions().first().isEmpty())
        assertTrue(graph.accountRepository.getDistinctAccounts().isEmpty())
        assertTrue(database.ruleApplicationDao().recent(null).isEmpty())
        assertTrue(database.tagDao().tagsInUse().isEmpty())

        val blocked = result.preview.rows.last()
        assertTrue(blocked.isBlocked)
        assertTrue(blocked.addedTags.isEmpty())
        assertFalse(result.preview.rows.first().isBlocked)
        assertEquals("Fixture source", blocked.category)
        assertEquals("EXPENSE", blocked.transactionType)
        assertEquals("JOD", blocked.currency)
        assertEquals(1245L, blocked.amountMinor)
        assertEquals(3, result.preview.invalidRows)
        assertEquals(preview.rows.last().candidate.transaction.transactionHash, blocked.candidate.transaction.transactionHash)
        assertFailsWith<StatementRulesChanged> { ledger.commitStatement(listOf(blocked.candidate), 200) }
        assertIs<SharedStatementImportResult.Error>(statements.commit(result.preview, listOf(1)))

        val committed = assertIs<SharedStatementImportResult.Success>(statements.commit(result.preview, selected))
        assertEquals(1, committed.imported)
        val saved = graph.transactionRepository.observeTransactions().first().single()
        assertEquals("Fixture kept", saved.merchantName)
        assertEquals(listOf("0001"), graph.accountRepository.getDistinctAccounts().map { it.accountLast4 })
        assertEquals(listOf("Fixture Statement Tag"), database.tagDao().tagsOf(saved.id).map { it.name })
        assertEquals("[\"CATEGORY\",\"TYPE\",\"TAGS\"]", database.ruleApplicationDao().recent(null).single().fieldsModifiedJson)
        database.tagDao().setTags(saved.id, emptyList(), 201)
        assertEquals(0, assertIs<SharedStatementImportResult.Success>(statements.commit(result.preview, listOf(0))).imported)
        assertTrue(database.tagDao().tagsOf(saved.id).isEmpty())
    }

    @Test
    fun aLateRuleRechecksThePinnedStatementClockAcrossTheUtcDateBoundary() = runTest {
        val source = row("Fixture midnight", "Others", "0001").copy(
            // 2026-06-14 19:00 UTC is 2026-06-15 00:30 in the source statement's IST.
            timestampEpochMillis = 1_781_463_600_000L, ruleLocalTimestamp = "2026-06-15T00:30"
        )
        val preview = statements.previewRows(listOf(source), invalidRows = 0)
        editor.upsert(
            rule(
                "fixture-late-time",
                """[{"field":"TRANSACTION_DATE","operator":"EQUALS","value":"2026-06-15"},
                    {"field":"TRANSACTION_TIME","operator":"LESS_THAN_OR_EQUAL","value":"00:30"}]""",
                """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]"""
            )
        )
        val changed = assertIs<SharedStatementImportResult.RulesChanged>(statements.commit(preview, listOf(0)))
        assertTrue(changed.preview.rows.single().isBlocked)
        assertTrue(graph.transactionRepository.observeTransactions().first().isEmpty())
    }

    @Test
    fun aLateAccountRuleRechecksNamedRowsButDoesNotBlockUnknownStatementAccounts() = runTest {
        val named = row("Fixture purchase", "Others", "0001")
        val unknown = row("Fixture wallet", "Others", "0002").copy(bankName = "UPI (PhonePe)")
        val preview = statements.previewRows(listOf(named, unknown), invalidRows = 0)
        editor.upsert(
            rule(
                "fixture-account-block",
                """[{"field":"ACCOUNT","operator":"NOT_EQUALS","value":"Fixture Bank||0003"}]""",
                """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]"""
            )
        )
        val selection = listOf(0, 1)
        val changed = assertIs<SharedStatementImportResult.RulesChanged>(statements.commit(preview, selection))
        assertEquals(listOf(true, false), changed.preview.rows.map { it.isBlocked })
        assertTrue(graph.transactionRepository.observeTransactions().first().isEmpty())
        assertEquals(1, assertIs<SharedStatementImportResult.Success>(statements.commit(changed.preview, selection)).imported)
        assertEquals("Fixture wallet", graph.transactionRepository.observeTransactions().first().single().merchantName)
    }

    @Test
    fun aNewBlockRuleCannotApplyAnAlreadyReviewedClosingBalance() = runTest {
        ledger.saveAccount(
            SharedAccountBalanceEntity(
                bankName = "Fixture Bank", accountLast4 = "0002", balanceMinor = 7000,
                currency = "JOD", timestampEpochMillis = 1, createdAtEpochMillis = 1
            )
        )
        val reported = SharedTransaction(
            merchantName = "Fixture blocked", category = "Fixture adjusted", transactionType = SharedTransactionType.INCOME,
            amountMinor = 1245, occurredAtEpochMillis = 100, currency = "JOD", bankName = "Fixture Bank",
            accountLast4 = "0002", balanceAfterMinor = 8245
        )
        val raw = SharedRuleEvaluator.Subject("Fixture blocked", "Fixture Bank", "Fixture source", "EXPENSE")
        val check = checkNotNull(ledger.checkStatementBalance(reported, raw))
        assertTrue(check.canApply)
        editor.upsert(blockRule())
        assertFalse(ledger.applyStatementBalance(check, 200))
        assertEquals(7000L, graph.accountRepository.getDistinctAccounts().single().balanceMinor)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun facadeOmitsCurrentlyBlockedClosingRowsAndRechecksAnEarlierProof() = runTest {
        val previous = PennyWiseSharedFacade.shared.profileId
        val profile = NSUUID.UUID().UUIDString.lowercase()
        val path = documentsDatabasePath("pennywise_profile_$profile.db")
        try {
            PennyWiseSharedFacade.selectProfile(profile)
            val facade = PennyWiseSharedFacade.facadeForProfile(profile)
            val scopedDatabase = SharedDataGraph.forProfile(profile).database
            scopedDatabase.ledgerDao().saveAccount(
                SharedAccountBalanceEntity(
                    bankName = "Fixture Bank", accountLast4 = "0002", balanceMinor = 7000,
                    currency = "JOD", timestampEpochMillis = 1, createdAtEpochMillis = 1
                )
            )
            val eligible = row("Fixture previous", "Fixture original", "0002").copy(timestampEpochMillis = 80, balanceAfterMinor = 8000)
            val laterBlocked = row("Fixture blocked", "Fixture source", "0002").copy(balanceAfterMinor = 9000)
            val preview = facade.previewStatementRows(listOf(eligible, laterBlocked), invalidRows = 0)
            val firstCheck = facade.statementBalanceChecks(preview).single()
            assertEquals(9000L, firstCheck.statementBalanceMinor)

            scopedDatabase.ruleDao().upsert(blockRule())
            val freshCheck = facade.statementBalanceChecks(preview).single()
            assertEquals(8000L, freshCheck.statementBalanceMinor)
            assertFalse(facade.applyStatementBalance(firstCheck))
            assertEquals(7000L, scopedDatabase.accountBalanceDao().getDistinctAccounts().single().balanceMinor)
        } finally {
            PennyWiseSharedFacade.selectProfile(previous)
            SharedDataGraph.forProfile(profile).database.close()
            for (suffix in listOf("", "-shm", "-wal")) {
                NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
            }
        }
    }

    private fun blockRule() = rule(
        "fixture-block",
        """[{"field":"CATEGORY","operator":"EQUALS","value":"Fixture source"},
           {"field":"TYPE","operator":"EQUALS","value":"EXPENSE"}]""",
        """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]"""
    )

    private fun rule(id: String, conditions: String, actions: String) = SharedRuleEntity(
        id = id, name = id, priority = 100, conditionsJson = conditions, actionsJson = actions,
        isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
    )

    private fun row(merchant: String, category: String, account: String) = SharedParsedStatementTransaction(
        amountMinor = 1245L, transactionType = SharedTransactionType.EXPENSE, merchant = merchant, reference = null,
        accountLast4 = account, bankName = "Fixture Bank", timestampEpochMillis = 100, rawText = "Fixture row",
        currency = "JOD", category = category
    )
}
