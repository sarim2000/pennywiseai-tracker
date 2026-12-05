package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.repository.mapper.toEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.cards.CardStatementSettings
import com.pennywiseai.shared.domain.usecase.BankSmsImportResult
import com.pennywiseai.shared.domain.usecase.IgnoredSmsAccount
import com.pennywiseai.shared.domain.usecase.ImportBankSmsUseCase
import com.pennywiseai.shared.domain.usecase.dubaiFirstMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

class ReportedCardCreditCaptureTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = db.ledgerDao()
    private val graph = SharedDataGraph.create(db)
    private val import = ImportBankSmsUseCase(
        graph.transactionRepository,
        graph.accountRepository,
        graph.merchantMappingRepository,
        graph.ruleRepository,
        graph.categoryRepository,
        captureAlias = ledger::routeBankAccountCapture,
        write = { row, body, application, credit ->
            ledger.insert(row.toEntity(), false, now, null, body, application, credit, db.tagDao())
        }
    )
    private val now = 2_000_000_000_000L
    private val bank = "Dubai First"
    private val suffix = "1111"

    @AfterTest
    fun close() = db.close()

    @Test
    fun capturesTheRuleTagAndAuditOnlyWhenTheSmsTransactionIsInserted() = runTest {
        val rule = SharedRuleEntity(
            id = "fixture-card-tag", name = "Fixture Tag Rule", priority = 0,
            conditionsJson = """[{"field":"BANK_NAME","operator":"EQUALS","value":"Dubai First"}]""",
            actionsJson = """[{"field":"TAGS","actionType":"ADD_TAG","value":"Fixture SMS Tag"}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L
        )
        db.ruleDao().upsert(rule)
        val message = dubaiFirstMessage("20.00", "10247.04")
        val saved = assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", message, 100)).transaction
        assertEquals(listOf("Fixture SMS Tag"), db.tagDao().tagsOf(saved.id).map { it.name })
        assertEquals("[\"TAGS\"]", db.ruleApplicationDao().getByTransaction(saved.id).single().fieldsModifiedJson)

        db.tagDao().setTags(saved.id, listOf("Fixture Manual Tag"), now)
        assertEquals(BankSmsImportResult.Duplicate, import.execute("DubaiFirst", message, 200))
        assertEquals(listOf("Fixture Manual Tag"), db.tagDao().tagsOf(saved.id).map { it.name })
        assertEquals(1, db.ruleApplicationDao().recent(rule.id).size)
    }

    @Test
    fun capturesAvailableCreditAndKeepsTheManualStatementThroughReplayAndOutOfOrderCapture() = runTest {
        val first = dubaiFirstMessage("20.00", "10247.04")
        val original = assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", first, 100)).transaction
        assertEquals("USD", original.currency)
        assertNull(original.balanceAfterMinor)
        assertTrue(graph.accountRepository.observeBalances().first().isEmpty())
        val observed = assertNotNull(cards().single().reportedCredit)
        assertEquals("AED", observed.currency)
        assertEquals(1_024_704L, observed.availableMinor)
        assertNull(cards().single().statementSettings.creditLimitMinor)

        val settings = CardStatementSettings(creditLimitMinor = 1_500_000, statementDay = 31, dueDay = 7)
        ledger.writeCardStatement(bank, suffix, "AED", settings, now)
        assertEquals(observed, cards().single().reportedCredit)
        val newer = dubaiFirstMessage("25.00", "10222.04")
        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", newer, 200))
        assertEquals(BankSmsImportResult.Duplicate, import.execute("DubaiFirst", first, 300))
        val earlier = dubaiFirstMessage("15.00", "10300.00")
        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", earlier, 150))
        assertEquals(settings, cards().single().statementSettings)
        assertEquals(1_022_204L, cards().single().reportedCredit?.availableMinor)
        assertEquals(200L, cards().single().reportedCredit?.reportedAtEpochMillis)
    }

    @Test
    fun ignoredBlockedDebitAndDifferentlyDenominatedCardsNeverStoreAvailableCredit() = runTest {
        val message = dubaiFirstMessage("20.00", "1000.00")
        assertEquals(
            BankSmsImportResult.IgnoredAccount,
            import.execute("DubaiFirst", message, 100, listOf(IgnoredSmsAccount(bank, suffix)))
        )
        val rule = SharedRuleEntity(
            id = "test-credit-block", name = "Test banking block", priority = 10,
            conditionsJson = """[{"field":"BANK_NAME","operator":"CONTAINS","value":"Dubai","logicalOperator":"AND"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        graph.ruleRepository.upsertRule(rule)
        assertEquals(BankSmsImportResult.BlockedByRule, import.execute("DubaiFirst", message, 100))
        assertTrue(cards().isEmpty())
        assertTrue(graph.transactionRepository.observeTransactions().first().isEmpty())
        graph.ruleRepository.deleteRuleById(rule.id)

        ledger.writeManagedCard(null, suffix, "DEBIT", bank, null, true, now, "AED")
        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", message, 200))
        val debit = cards().single()
        assertEquals("DEBIT", debit.cardType)
        assertNull(debit.reportedCredit)
        ledger.writeManagedCard(debit.id, suffix, "CREDIT", bank, null, true, now, "USD")
        val noCurrencyMatch = dubaiFirstMessage("25.00", "975.00")
        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", noCurrencyMatch, 300))
        assertEquals("USD", cards().single().currency)
        assertNull(cards().single().reportedCredit)
    }

    @Test
    fun firstCardObservationRemovesOnlyItsConflictingCaptureRouteEvenAfterCardDeletion() = runTest {
        val source = SharedAccountBalanceEntity(
            bankName = bank, accountLast4 = suffix, balanceMinor = 5_000, currency = "AED",
            timestampEpochMillis = 1, createdAtEpochMillis = 1
        )
        val otherSource = source.copy(accountLast4 = "2222")
        val target = source.copy(bankName = "Test Destination", accountLast4 = "3333")
        ledger.saveAccount(target)
        for (account in listOf(source, otherSource)) {
            ledger.saveAccount(account)
            ledger.mergeAccounts(bank, account.accountLast4, target.bankName, target.accountLast4, routeFutureMessages = true)
            assertEquals(target.bankName, ledger.routeBankAccountCapture(bank, account.accountLast4, "AED")?.targetBank)
        }

        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", dubaiFirstMessage("20.00", "1000.00"), 100))
        val observed = cards().single()
        assertNotNull(observed.reportedCredit)
        assertNull(ledger.routeBankAccountCapture(bank, suffix, "AED"))
        db.cardDao().deleteById(observed.id)
        assertNull(ledger.routeBankAccountCapture(bank, suffix, "AED"))
        assertEquals(target.bankName, ledger.routeBankAccountCapture(bank, otherSource.accountLast4, "AED")?.targetBank)
    }

    @Test
    fun sharedRestoreOmitsFutureCreditWithoutDiscardingTheCardOrItsSchedule() = runTest {
        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", dubaiFirstMessage("20.00", "1000.00"), 100))
        val manualSettings = CardStatementSettings(creditLimitMinor = 100_000, statementDay = 31, dueDay = 7)
        ledger.writeCardStatement(bank, suffix, "AED", manualSettings, now)
        val snapshot = db.backupDao().read().toSnapshot()
        val extras = assertNotNull(snapshot.extras)
        val saved = assertNotNull(extras.cards).single()
        val future = saved.copy(reportedAvailableCreditAtEpochMillis = Long.MAX_VALUE)
        val untrusted = snapshot.copy(extras = extras.copy(cards = listOf(future)))

        db.backupDao().replace(untrusted.toTables(now))
        val restored = cards().single()
        assertNull(restored.reportedCredit)
        assertEquals(manualSettings, restored.statementSettings)
        assertIs<BankSmsImportResult.Saved>(import.execute("DubaiFirst", dubaiFirstMessage("25.00", "975.00"), 200))
        assertEquals(97_500L, cards().single().reportedCredit?.availableMinor)
    }

    @OptIn(ExperimentalTime::class)
    @Test
    fun capturesBankAvailableCreditReceivedBetweenWholeSeconds() = runTest {
        // Sample both clocks within the same wall-clock second. Crossing a whole
        // second between samples could otherwise hide truncation in the writer clock.
        val receivedAt = withContext(Dispatchers.Default) {
            repeat(10) {
                val before = Clock.System.now().toEpochMilliseconds()
                val writer = currentTimeMillis()
                val after = Clock.System.now().toEpochMilliseconds()
                if (before % 1000 != 0L && before / 1000 == after / 1000) {
                    assertTrue(writer in before..after)
                    return@withContext before
                }
                delay(20)
            }
            error("Could not sample a fractional wall-clock second.")
        }
        val useCase = ImportBankSmsUseCase(
            graph.transactionRepository,
            graph.accountRepository,
            graph.merchantMappingRepository,
            graph.ruleRepository,
            graph.categoryRepository,
            captureAlias = ledger::routeBankAccountCapture,
            write = { row, body, application, credit ->
                ledger.insert(row.toEntity(), false, currentTimeMillis(), null, body, application, credit)
            }
        )
        val message = "Rs.259.00 spent on your SBI Credit Card ending with 7432 on 15Jan26. " +
            "Your available limit is Rs.1,235.00. If not done by you, call SBI."
        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("SBICRD", message, receivedAt)).transaction
        assertEquals(25_900L, saved.amountMinor)
        val observed = assertNotNull(cards().single().reportedCredit)
        assertEquals("INR", observed.currency)
        assertEquals(123_500L, observed.availableMinor)
        assertEquals(receivedAt, observed.reportedAtEpochMillis)
    }

    private suspend fun cards(): List<SharedCardEntity> = graph.accountRepository.observeCards().first()
}
