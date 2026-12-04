package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.dao.SharedBulkTransactionAction
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedAccountRepository
import com.pennywiseai.shared.data.repository.RoomSharedCategoryRepository
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.data.statement.SharedStatementCandidate
import com.pennywiseai.shared.domain.chat.ChatAssistant
import com.pennywiseai.shared.domain.chat.ChatDraft
import com.pennywiseai.shared.domain.chat.PendingChatAction
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft
import com.pennywiseai.shared.domain.usecase.CreateManualTransactionUseCase
import com.pennywiseai.shared.domain.usecase.ManualTransactionInput
import com.pennywiseai.shared.domain.usecase.TransactionMutationResult
import com.pennywiseai.shared.domain.usecase.UpdateManualTransactionUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Manual account balances on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class ManualAccountBalanceTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = db.ledgerDao()
    private val balances = db.accountBalanceDao()
    private val transactions = RoomSharedTransactionRepository(db.transactionDao(), ledger)
    private val accounts = RoomSharedAccountRepository(balances, db.cardDao(), db.transactionDao())
    private val create = CreateManualTransactionUseCase(transactions)
    private val update = UpdateManualTransactionUseCase(transactions)

    @AfterTest
    fun close() = db.close()

    private suspend fun openAccount(bank: String, last4: String, balanceMinor: Long, currency: String = "JOD", type: String = "SAVINGS", at: Long = 1L) =
        ledger.saveAccount(
            SharedAccountBalanceEntity(
                bankName = bank, accountLast4 = last4, timestampEpochMillis = at, balanceMinor = balanceMinor,
                accountType = type, isCreditCard = type == "CREDIT", currency = currency, createdAtEpochMillis = 1L
            )
        )

    private fun input(
        amountMinor: Long,
        bank: String? = "Test Wallet",
        last4: String? = "0001",
        type: SharedTransactionType = SharedTransactionType.EXPENSE,
        currency: String = "JOD"
    ) = ManualTransactionInput(
        amountMinor = amountMinor, merchantName = "Test Shop", category = "Food", currency = currency,
        transactionType = type, occurredAtEpochMillis = 1_000L, bankName = bank, accountLast4 = last4
    )

    private suspend fun add(input: ManualTransactionInput): Long =
        assertIs<TransactionMutationResult.Success>(create.execute(input)).transactionId

    private suspend fun balance(bank: String = "Test Wallet", last4: String = "0001") = balances.getLatest(bank, last4)?.balanceMinor

    @Test
    fun mergePreservesDestinationBalanceAndMovesLedgerOwnership() = runTest {
        openAccount("Test Source", "0001", 50_000)
        openAccount("Test Target", "0002", 100_000)
        val id = add(input(5_000, bank = "Test Source"))
        assertFails { ledger.mergeAccounts("Test Source", "0001", "Test Target", "9999") }
        assertEquals(45_000L, balance("Test Source", "0001"))

        ledger.mergeAccounts("Test Source", "0001", "Test Target", "0002")

        assertNull(balance("Test Source", "0001"))
        assertEquals(100_000L, balance("Test Target", "0002"))
        assertEquals("Test Target", transactions.getById(id)?.bankName)
        assertEquals("0002", transactions.getById(id)?.accountLast4)
        add(input(1_000, bank = "Test Target", last4 = "0002"))
        assertEquals(99_000L, balance("Test Target", "0002"))
    }

    @Test
    fun historicalRuleAppliesOnlySelectedRowsThatStillMatch() = runTest {
        val ids = List(3) { add(input(100, bank = null, last4 = null).copy(merchantName = "Test Restaurant $it")) }
        val rule = SharedRuleItem(
            id = "rule-demo", name = "Test Rule", priority = 100, isEnabled = true,
            conditionsJson = """[{"field":"MERCHANT","operator":"STARTS_WITH","value":"Test Restaurant"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Travel"}]"""
        )
        db.categoryDao().insert(
            SharedCategoryEntity(name = "Travel", colorHex = "#234567", createdAtEpochMillis = 1, updatedAtEpochMillis = 1)
        )
        assertEquals(1, ledger.mergeImportedRules(listOf(rule), 1))
        assertEquals(0, ledger.mergeImportedRules(listOf(rule.copy(id = "same-name-other-id")), 2))
        assertIs<TransactionMutationResult.Success>(update.execute(ids[1], input(100, bank = null, last4 = null)))

        assertEquals(1, ledger.applyHistoricalCategoryRule(rule, ids.take(2), 3))
        assertEquals(listOf("Travel", "Food", "Food"), ids.map { transactions.getById(it)?.category })
        assertEquals(0, ledger.applyHistoricalCategoryRule(rule, ids.take(2), 4))
    }

    @Test
    fun statementRollsBackAllSelectedRowsIfOneBalanceCannotBeStored() = runTest {
        openAccount("Test Wallet", "0001", Long.MAX_VALUE - 100)
        val rule = SharedRuleItem(
            id = "test-statement-tag", name = "Test Statement Tag Rule",
            conditionsJson = """[{"field":"MERCHANT","operator":"EQUALS","value":"Test Merchant"}]""",
            actionsJson = """[{"field":"TAGS","actionType":"ADD_TAG","value":"Test Statement Tag"}]""",
            isEnabled = true, priority = 0
        )
        assertEquals(1, ledger.mergeImportedRules(listOf(rule), 1))
        val application = SharedRuleApplicationDraft(rule.id, rule.name, listOf("TAGS"), listOf("Test Statement Tag"))
        val income = SharedTransaction(
            merchantName = "Test Merchant", category = "Others", amountMinor = 200,
            transactionType = SharedTransactionType.INCOME, occurredAtEpochMillis = 1_000,
            currency = "JOD", bankName = "Test Wallet", accountLast4 = "0001", transactionHash = "test-statement-linked"
        )
        val unlinked = income.copy(bankName = null, accountLast4 = null, transactionHash = "test-statement-unlinked")
        val candidates = listOf(unlinked, income).map { SharedStatementCandidate(it, null, "INCOME", null, application) }

        assertFailsWith<ArithmeticException> { ledger.commitStatement(candidates, 1_000, db.tagDao()) }

        assertTrue(transactions.observeTransactions().first().isEmpty())
        assertTrue(db.tagDao().tagsInUse().isEmpty())
        assertTrue(db.ruleApplicationDao().recent(rule.id).isEmpty())
        assertEquals(Long.MAX_VALUE - 100, balance())
    }

    @Test
    fun statementBalanceWillNotOverwriteAnAccountThatChangedAfterReview() = runTest {
        openAccount("Test Wallet", "0001", 1_000)
        val reported = SharedTransaction(
            merchantName = "Test Merchant", category = "Others", amountMinor = 200,
            transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1_000,
            currency = "JOD", bankName = "Test Wallet", accountLast4 = "0001", balanceAfterMinor = 800
        )
        val check = checkNotNull(ledger.checkStatementBalance(reported))
        assertTrue(check.canApply)
        openAccount("Test Wallet", "0001", 900, at = 1_100)
        assertEquals(false, ledger.applyStatementBalance(check, 1_200))
        assertEquals(900L, balance())
    }

    @Test
    fun aNewManualAccountFollowsAddEditMoveAndDelete() = runTest {
        openAccount("Test Wallet", "0001", 100_000) // 100.000 JOD

        val spend = add(input(10_005))
        assertEquals(89_995L, balance())

        update.execute(spend, input(20_000))
        assertEquals(80_000L, balance())

        val income = add(input(5_000, type = SharedTransactionType.INCOME))
        assertEquals(85_000L, balance())

        // Moving the spend to an account with no balance yet opens it at zero and moves both.
        update.execute(spend, input(20_000, bank = "Test Spare", last4 = "0002"))
        assertEquals(105_000L, balance())
        assertEquals(-20_000L, balance("Test Spare", "0002"))

        transactions.softDelete(spend, 2_000L)
        transactions.softDelete(spend, 3_000L) // a repeated delete changes nothing
        assertEquals(0L, balance("Test Spare", "0002"))
        assertEquals(105_000L, balance())

        transactions.softDelete(income, 2_000L)
        assertEquals(100_000L, balance())
        assertEquals(1, balances.getDistinctAccounts().count { it.bankName == "Test Wallet" })
    }

    @Test
    fun bulkCategoryAndAnalyticsEditsKeepSplitAmountsAndBalances() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val regular = add(input(10_000))
        val split = add(input(12_005))
        ledger.replaceSplits(split, listOf(SharedTransactionSplit("Food", 5_001), SharedTransactionSplit("Travel", 7_004)), 1_001)
        db.categoryDao().insert(SharedCategoryEntity(name = "Test Group", colorHex = "#446688", createdAtEpochMillis = 1, updatedAtEpochMillis = 1))

        val recategorized = ledger.bulkEdit(listOf(regular, split, regular, Long.MAX_VALUE), SharedBulkTransactionAction.CATEGORY, "Test Group", 2_000)
        val excluded = ledger.bulkEdit(listOf(regular, split), SharedBulkTransactionAction.EXCLUDE_ANALYTICS, null, 3_000)

        assertEquals(1, recategorized.affected)
        assertEquals(2, recategorized.skipped)
        assertEquals("Test Group", transactions.getById(regular)?.category)
        assertEquals("Food", transactions.getById(split)?.category)
        assertEquals(2, excluded.affected)
        assertEquals(listOf(5_001L, 7_004L), transactions.getById(split)?.splits?.map { it.amountMinor })
        assertEquals(77_995L, balance())
    }

    @Test
    fun selectingEitherTransferLegDeletesBothAndReportsBothReceiptIds() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        openAccount("Test Savings", "0002", 50_000)
        val from = SharedTransactionEntity(
            amountMinor = 20_000, merchantName = "Test Transfer", category = "Transfer", transactionType = "TRANSFER",
            occurredAtEpochMillis = 1_000, currency = "JOD", bankName = "Test Wallet", accountLast4 = "0001", transferPairId = "test-bulk-pair"
        )
        val to = from.copy(bankName = "Test Savings", accountLast4 = "0002", isTransferIn = true)
        assertTrue(ledger.insertTransfer(from, to, 1_000))
        val ids = db.transactionDao().getLiveTransferLegs("test-bulk-pair").map { it.id }
        val result = ledger.bulkEdit(listOf(ids.first()), SharedBulkTransactionAction.DELETE, null, 2_000)

        assertEquals(2, result.affected)
        assertEquals(ids.toSet(), result.deletedTransactionIds.toSet())
        assertTrue(db.transactionDao().getLiveTransferLegs("test-bulk-pair").isEmpty())
        assertEquals(100_000L, balance())
        assertEquals(50_000L, balance("Test Savings", "0002"))
    }

    @Test
    fun anAccountFirstNamedOnATransactionOpensAtZeroAndFollowsIt() = runTest {
        val id = add(input(2_500, bank = "Test Cash", last4 = null))
        assertEquals(-2_500L, balance("Test Cash", ""))

        transactions.softDelete(id, 2_000L)
        assertEquals(0L, balance("Test Cash", ""))
    }

    @Test
    fun anAccountFirstNamedOnATransactionLeavesOutRowsAlreadyOnIt() = runTest {
        // An SMS row on an account with no balance: what an import without a reported balance leaves.
        transactions.insert(
            SharedTransaction(
                amountMinor = 50_000, merchantName = "Test Shop", category = "Food", transactionType = SharedTransactionType.EXPENSE,
                occurredAtEpochMillis = 500L, currency = "JOD", transactionHash = "test-sms-1", bankName = "Test Cash", accountLast4 = "0003"
            )
        )
        val id = add(input(1_000, bank = "Test Cash", last4 = "0003"))
        assertEquals(-1_000L, balance("Test Cash", "0003"))

        transactions.softDelete(id, 2_000L)
        assertEquals(0L, balance("Test Cash", "0003"))
    }

    @Test
    fun anEditOfADeletedRowIsRefusedAndLeavesItDeleted() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val id = add(input(10_000))
        transactions.softDelete(id, 2_000L)

        assertIs<TransactionMutationResult.NotFound>(update.execute(id, input(20_000)))
        assertEquals(true, transactions.getById(id)?.isDeleted)
        assertEquals(100_000L, balance())
    }

    @Test
    fun savingTheSameBalanceKeepsItsTimeAndANewOneStaysLatest() = runTest {
        openAccount("Test Wallet", "0001", 100_000, at = 1_000L)
        openAccount("Test Wallet", "0001", 100_000, at = 5_000L) // saved as it opened
        assertEquals(1_000L, balances.getLatest("Test Wallet", "0001")?.timestampEpochMillis)

        // A clock that reads earlier than the stored time still makes the new figure the latest.
        openAccount("Test Wallet", "0001", 90_000, at = 500L)
        assertEquals(1_000L, balances.getLatest("Test Wallet", "0001")?.timestampEpochMillis)
        assertEquals(90_000L, balance())
    }

    @Test
    fun anSmsOrOlderBalanceIsNeverRewritten() = runTest {
        // A reported balance: what the SMS import (and every row from before v4) stores.
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = "Test Bank", accountLast4 = "1234", timestampEpochMillis = 1L, balanceMinor = 50_000,
                currency = "INR", createdAtEpochMillis = 1L
            )
        )
        val id = add(input(1_000, bank = "Test Bank", last4 = "1234", currency = "INR"))
        update.execute(id, input(3_000, bank = "Test Bank", last4 = "1234", currency = "INR"))
        transactions.softDelete(id, 2_000L)
        // Still the one reported row: no zero account was opened beside it, and its figure is as given.
        assertEquals(listOf(50_000L), balances.observeAll().first().map { it.balanceMinor })

        // Editing that account keeps it a reported one: a new plain snapshot, no opening.
        openAccount("Test Bank", "1234", 60_000, currency = "INR")
        assertNull(balances.getLatest("Test Bank", "1234")?.openingBalanceMinor)
        add(input(1_000, bank = "Test Bank", last4 = "1234", currency = "INR"))
        assertEquals(60_000L, balance("Test Bank", "1234"))
    }

    @Test
    fun anSmsBalanceOnAManualAccountEndsTheDerivation() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val id = add(input(10_000))
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = Long.MAX_VALUE / 2,
                balanceMinor = 77_000, transactionId = 99, currency = "JOD", createdAtEpochMillis = 1L
            )
        )

        transactions.softDelete(id, 2_000L)

        assertEquals(77_000L, balance())
    }

    @Test
    fun anSmsBalanceStampedBeforeTheImportStillTakesOver() = runTest {
        openAccount("Test Wallet", "0001", 100_000) // set at t=1
        // What the SMS import does: the transaction first, then the balance at the message's time,
        // which is after the user set theirs but before the import ran.
        transactions.insert(
            SharedTransaction(
                amountMinor = 1_000, merchantName = "Test Shop", category = "Food", transactionType = SharedTransactionType.EXPENSE,
                occurredAtEpochMillis = 500L, currency = "JOD", transactionHash = "test-sms-1", bankName = "Test Wallet", accountLast4 = "0001"
            )
        )
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = 500L,
                balanceMinor = 77_000, currency = "JOD", createdAtEpochMillis = 1L
            )
        )
        assertEquals(77_000L, balance())

        add(input(1_000))
        assertEquals(77_000L, balance())
    }

    @Test
    fun anOlderSmsBalanceDoesNotStopAManualAccount() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val id = add(input(10_000))
        // An SMS from before the user set the balance: the user's figure is newer.
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = 0L,
                balanceMinor = 77_000, currency = "JOD", createdAtEpochMillis = 1L
            )
        )
        transactions.softDelete(id, 2_000L)
        assertEquals(100_000L, balance())
    }

    @Test
    fun anEditThatKeepsTheAmountLeavesLastUpdatedAlone() = runTest {
        openAccount("Test Wallet", "0001", 100_000) // set at t=1
        add(input(1_000))
        val stamped = balances.getLatest("Test Wallet", "0001")!!.timestampEpochMillis
        val id = transactions.getById(1L)!!.id
        update.execute(id, input(1_000).copy(merchantName = "Test Shop 2"))
        assertEquals(stamped, balances.getLatest("Test Wallet", "0001")!!.timestampEpochMillis)
    }

    @Test
    fun switchingToCreditAndBackResumesFollowing() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        add(input(10_000))
        openAccount("Test Wallet", "0001", 90_000, type = "CREDIT")
        add(input(1_000))
        assertEquals(90_000L, balance())

        openAccount("Test Wallet", "0001", 90_000)
        add(input(1_000))
        assertEquals(89_000L, balance())
    }

    @Test
    fun aBalanceThatWouldWrapFailsTheWrite() = runTest {
        openAccount("Test Wallet", "0001", Long.MAX_VALUE - 1_000)
        assertFails { create.execute(input(2_000, type = SharedTransactionType.INCOME)) }
        assertEquals(0, db.backupDao().read().transactions.size)
        assertEquals(Long.MAX_VALUE - 1_000, balance())
    }

    @Test
    fun anotherCurrencyATransferOrACardDoesNotMoveIt() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        // A manual add in another currency is refused (it could never count); one stored by the
        // SMS import is kept but left out.
        assertIs<TransactionMutationResult.ValidationError>(create.execute(input(1_000, currency = "USD")))
        transactions.insert(
            SharedTransaction(
                amountMinor = 1_000, merchantName = "Test Shop", category = "Food", transactionType = SharedTransactionType.EXPENSE,
                occurredAtEpochMillis = 1_000L, currency = "USD", bankName = "Test Wallet", accountLast4 = "0001"
            ),
            opensAccount = false
        )
        add(input(1_000, type = SharedTransactionType.TRANSFER))
        assertEquals(100_000L, balance())

        // A card's balance is owed, so the income-positive derivation would run it backwards.
        openAccount("Test Card", "4321", 30_000, type = "CREDIT")
        add(input(1_000, bank = "Test Card", last4 = "4321"))
        // Nor does a purchase abroad: a card doesn't follow its rows, so it isn't refused.
        add(input(1_000, bank = "Test Card", last4 = "4321", currency = "USD"))
        assertEquals(30_000L, balance("Test Card", "4321"))
    }

    @Test
    fun editingTheBalanceKeepsItAndLaterChangesMoveFromThere() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val id = add(input(10_000))

        openAccount("Test Wallet", "0001", 90_000) // the edit form, saved as it opened
        assertEquals(90_000L, balance())
        openAccount("Test Wallet", "0001", 50_000) // the user typed what they hold now
        assertEquals(50_000L, balance())
        assertEquals(1, balances.observeAll().first().size) // edited in place, not a row per save

        transactions.softDelete(id, 2_000L)
        assertEquals(60_000L, balance())
    }

    @Test
    fun chatAddAndDeleteGoThroughTheSameWrite() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val chat = ChatAssistant(transactions, accounts, RoomSharedCategoryRepository(db.categoryDao()))
        val draft = ChatDraft(
            amountMinor = 4_000, currency = "JOD", merchant = "Test Cafe", category = "Food", type = SharedTransactionType.EXPENSE,
            bankName = "Test Wallet", accountLast4 = "0001", accountLabel = "Test Wallet 0001", sourceText = "coffee 4"
        )

        assertNull(chat.confirm(PendingChatAction.Add(draft)))
        assertEquals(96_000L, balance())

        val row = transactions.getById(1L)!!
        assertNull(chat.confirm(PendingChatAction.Delete(row)))
        assertNull(chat.confirm(PendingChatAction.Delete(row)))
        assertEquals(100_000L, balance())
    }

    @Test
    fun aWriteThatFailsLeavesTheTransactionAndTheBalanceAsTheyWere() = runTest {
        openAccount("Test Wallet", "0001", 0)
        add(input(Long.MAX_VALUE))
        // The account's SUM overflows inside the write, so the row it was adding goes too.
        assertFails { create.execute(input(Long.MAX_VALUE)) }
        assertEquals(1, db.backupDao().read().transactions.size)
        assertEquals(-Long.MAX_VALUE, balance())
    }

    @Test
    fun aBackupKeepsAManualAccountFollowingItsTransactions() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        add(input(10_000))
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = "Test Bank", accountLast4 = "1234", timestampEpochMillis = 1L, balanceMinor = 50_000,
                currency = "INR", createdAtEpochMillis = 1L
            )
        )

        val backup = db.backupDao().read().toSnapshot()
        assertEquals(mapOf("Test Wallet" to 100_000L, "Test Bank" to null), backup.accounts.associate { it.bankName to it.openingBalanceMinor })

        db.backupDao().replace(backup.toTables(nowEpochMillis = 5_000L))
        assertEquals(90_000L, balance())
        transactions.softDelete(db.backupDao().read().transactions.single { it.bankName == "Test Wallet" }.id, 6_000L)
        assertEquals(100_000L, balance())
    }

    @Test
    fun aManualAccountRefusesARowInAnotherCurrency() = runTest {
        openAccount("Test Wallet", "0001", 100_000) // JOD

        assertIs<TransactionMutationResult.ValidationError>(create.execute(input(1_000, currency = "USD")))
        val id = add(input(10_005))
        // Switching the row to USD would drop it out of the balance: refused, nothing moves.
        assertIs<TransactionMutationResult.ValidationError>(update.execute(id, input(10_005, currency = "USD")))

        assertEquals(1, db.backupDao().read().transactions.size)
        assertEquals("JOD", db.backupDao().read().transactions.single().currency)
        assertEquals(89_995L, balance())
    }

    @Test
    fun aCopyReadBeforeADeleteCantBringTheRowBack() = runTest {
        openAccount("Test Wallet", "0001", 100_000)
        val id = add(input(10_000))
        val stale = transactions.getById(id)!!
        transactions.softDelete(id, 2_000L)

        assertFailsWith<TransactionGoneException> { transactions.update(stale.copy(merchantName = "Test Shop 2"), opensAccount = true) }
        assertEquals(true, transactions.getById(id)?.isDeleted)
        assertEquals(100_000L, balance())
    }

    @Test
    fun anSmsRowInAForeignCurrencyKeepsItsAccountThroughAnEdit() = runTest {
        // A reported JOD balance and a USD purchase on the same card, as the SMS import stores them.
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = "Test Bank", accountLast4 = "1234", timestampEpochMillis = 1L, balanceMinor = 50_000,
                currency = "JOD", createdAtEpochMillis = 1L
            )
        )
        val id = transactions.insert(
            SharedTransaction(
                amountMinor = 1_250, merchantName = "Test Shop", category = "Food", transactionType = SharedTransactionType.EXPENSE,
                occurredAtEpochMillis = 1_000L, currency = "USD", bankName = "Test Bank", accountLast4 = "1234",
                createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L
            ),
            opensAccount = false
        )

        val edited = input(1_250, bank = "Test Bank", last4 = "1234", currency = "USD").copy(category = "Travel")
        assertIs<TransactionMutationResult.Success>(update.execute(id, edited))

        val row = db.backupDao().read().transactions.single()
        assertEquals(listOf("Test Bank", "1234", "USD", "Travel"), listOf(row.bankName, row.accountLast4, row.currency, row.category))
        assertEquals(listOf(50_000L), balances.observeAll().first().map { it.balanceMinor })
    }

    @Test
    fun theAccountListKeepsOneRowPerAccountEvenOnATie() = runTest {
        listOf(10_000L, 20_000L).forEach { minor ->
            balances.insert(
                SharedAccountBalanceEntity(
                    bankName = "Test Bank", accountLast4 = "1234", timestampEpochMillis = 5L, balanceMinor = minor,
                    currency = "JOD", createdAtEpochMillis = 1L
                )
            )
        }
        openAccount("Test Wallet", "0001", 100_000)

        val listed = accounts.getDistinctAccounts()
        // The newer row wins the tie, as it does for the ledger.
        assertEquals(listOf("Test Bank" to 20_000L, "Test Wallet" to 100_000L), listed.map { it.bankName to it.balanceMinor })
        assertEquals(20_000L, balance("Test Bank", "1234"))
    }
}
