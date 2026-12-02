package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.dao.InvalidTransferException
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedAccountRepository
import com.pennywiseai.shared.data.repository.RoomSharedCategoryRepository
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.domain.chat.ChatAssistant
import com.pennywiseai.shared.domain.chat.PendingChatAction
import com.pennywiseai.shared.domain.usecase.ManualTransactionInput
import com.pennywiseai.shared.domain.usecase.TransactionMutationResult
import com.pennywiseai.shared.domain.usecase.TransferAccount
import com.pennywiseai.shared.domain.usecase.TransferInput
import com.pennywiseai.shared.domain.usecase.TransferUseCase
import com.pennywiseai.shared.domain.usecase.UpdateManualTransactionUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Transfers between the user's accounts on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class TransferLedgerTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = db.ledgerDao()
    private val balances = db.accountBalanceDao()
    private val transactions = RoomSharedTransactionRepository(db.transactionDao(), ledger)
    private val transfers = TransferUseCase(transactions)

    @AfterTest
    fun close() = db.close()

    private val wallet = TransferAccount("Test Wallet", "0001")
    private val savings = TransferAccount("Test Savings", "0002")
    private val spare = TransferAccount("Test Spare", "")

    private suspend fun openAccount(account: TransferAccount, balanceMinor: Long, currency: String = "JOD", type: String = "SAVINGS") =
        ledger.saveAccount(
            SharedAccountBalanceEntity(
                bankName = account.bankName, accountLast4 = account.accountLast4, timestampEpochMillis = 1L, balanceMinor = balanceMinor,
                accountType = type, isCreditCard = type == "CREDIT", currency = currency, createdAtEpochMillis = 1L
            )
        )

    private fun move(amountMinor: Long, from: TransferAccount = wallet, to: TransferAccount = savings, currency: String = "JOD") =
        TransferInput(amountMinor, currency, occurredAtEpochMillis = 1_000L, note = null, from = from, to = to)

    private suspend fun balance(account: TransferAccount) = balances.getLatest(account.bankName, account.accountLast4)?.balanceMinor

    private suspend fun live() = transactions.observeTransactions().first()

    @Test
    fun aTransferMovesBothAccountsOnceThroughEditAndDelete() = runTest {
        openAccount(wallet, 100_000) // 100.000 JOD
        openAccount(savings, 0)
        openAccount(spare, 5_000)

        assertIs<TransactionMutationResult.Success>(transfers.add("pair-1", move(10_000)))
        assertEquals(90_000L, balance(wallet))
        assertEquals(10_000L, balance(savings))
        assertEquals(2, live().size)

        // Edit from either leg: a new amount and a new destination move all three accounts.
        val inLeg = live().single { it.isTransferIn }
        assertIs<TransactionMutationResult.Success>(transfers.update(inLeg.id, move(7_500, to = spare)))
        assertEquals(92_500L, balance(wallet))
        assertEquals(0L, balance(savings))
        assertEquals(12_500L, balance(spare))
        assertEquals(listOf("Transfer to Test Spare", "Transfer from Test Wallet ••0001"), live().sortedBy { it.isTransferIn }.map { it.merchantName })

        // Deleting one leg deletes both; a second delete changes nothing.
        transactions.softDelete(inLeg.id, 2_000L)
        transactions.softDelete(inLeg.id, 3_000L)
        assertTrue(live().isEmpty())
        assertEquals(100_000L, balance(wallet))
        assertEquals(5_000L, balance(spare))
    }

    @Test
    fun aRepeatedSaveOfTheSameTransferAddsNothing() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0)

        transfers.add("pair-1", move(10_000))
        assertIs<TransactionMutationResult.Success>(transfers.add("pair-1", move(10_000)))
        assertEquals(2, live().size)
        assertEquals(90_000L, balance(wallet))

        // Not even after it was deleted: the retry doesn't bring it back.
        transactions.softDelete(live().first().id, 2_000L)
        transfers.add("pair-1", move(10_000))
        assertTrue(live().isEmpty())
    }

    @Test
    fun aTransferThatCantBeStoredWritesNeitherLeg() = runTest {
        openAccount(wallet, 100_000)
        // The destination's balance would wrap: the second leg's write fails after the first is in.
        openAccount(savings, Long.MAX_VALUE - 1_000)

        assertFailsWith<ArithmeticException> { transfers.add("pair-1", move(10_000)) }

        assertTrue(live().isEmpty())
        assertEquals(100_000L, balance(wallet))
        assertEquals(Long.MAX_VALUE - 1_000, balance(savings))
    }

    @Test
    fun onlyTwoOfTheUsersOwnAccountsInTheTransfersCurrencyCanBeUsed() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0, currency = "USD")
        openAccount(spare, 0, type = "CREDIT")

        suspend fun refused(input: TransferInput) =
            assertIs<TransactionMutationResult.ValidationError>(transfers.add("pair-x", input)).message

        assertEquals("Both accounts need to be in the same currency", refused(move(10_000)))
        assertEquals("A transfer moves money between accounts, not cards", refused(move(10_000, to = spare)))
        assertEquals("Pick two of your accounts", refused(move(10_000, to = TransferAccount("Test Unknown", "9999"))))
        assertEquals("Pick two different accounts", refused(move(10_000, to = wallet)))
        assertTrue(live().isEmpty())
        assertEquals(100_000L, balance(wallet))
    }

    @Test
    fun anSmsAccountKeepsItsReportedBalance() = runTest {
        openAccount(wallet, 100_000)
        // A reported balance (no opening): what the SMS import stores.
        balances.insert(
            SharedAccountBalanceEntity(
                bankName = savings.bankName, accountLast4 = savings.accountLast4, timestampEpochMillis = 1L,
                balanceMinor = 50_000, currency = "JOD", createdAtEpochMillis = 1L
            )
        )

        transfers.add("pair-1", move(10_000))

        assertEquals(90_000L, balance(wallet))
        assertEquals(50_000L, balance(savings))
    }

    @Test
    fun aLoneTransferFromBeforeStillMovesNoBalance() = runTest {
        openAccount(wallet, 100_000)
        transactions.insert(
            SharedTransaction(
                amountMinor = 7_000, merchantName = "Own Account", category = "Others", transactionType = SharedTransactionType.TRANSFER,
                occurredAtEpochMillis = 500L, currency = "JOD", bankName = wallet.bankName, accountLast4 = wallet.accountLast4
            ),
            opensAccount = true
        )
        assertEquals(100_000L, balance(wallet))
    }

    @Test
    fun oneLegCanBeRelabelledButNotGivenOtherMoney() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0)
        transfers.add("pair-1", move(10_000))
        val out = live().single { !it.isTransferIn }
        val update = UpdateManualTransactionUseCase(transactions)
        fun edit(amountMinor: Long, merchant: String, type: SharedTransactionType = SharedTransactionType.TRANSFER) = ManualTransactionInput(
            amountMinor = amountMinor, merchantName = merchant, category = out.category, currency = "JOD", transactionType = type,
            occurredAtEpochMillis = out.occurredAtEpochMillis, bankName = out.bankName, accountLast4 = out.accountLast4
        )

        assertIs<TransactionMutationResult.ValidationError>(update.execute(out.id, edit(20_000, out.merchantName)))
        assertIs<TransactionMutationResult.ValidationError>(update.execute(out.id, edit(10_000, out.merchantName, SharedTransactionType.EXPENSE)))
        assertEquals(90_000L, balance(wallet))

        assertIs<TransactionMutationResult.Success>(update.execute(out.id, edit(10_000, "Rent pot")))
        assertEquals("Rent pot", transactions.getById(out.id)?.merchantName)
        assertEquals("pair-1", transactions.getById(out.id)?.transferPairId)
        assertEquals(90_000L, balance(wallet))
    }

    @Test
    fun aStaleEditCantBringBackADeletedLeg() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0)
        transfers.add("pair-1", move(10_000))
        val stale = live().single { it.isTransferIn }
        transactions.softDelete(stale.id, 2_000L)

        // Read before the delete, written after it (a Chat rename racing the delete).
        assertFailsWith<TransactionGoneException> { transactions.update(stale.copy(merchantName = "Rent pot")) }
        val update = UpdateManualTransactionUseCase(transactions)
        val rename = ManualTransactionInput(
            amountMinor = stale.amountMinor, merchantName = "Rent pot", category = stale.category, currency = "JOD",
            transactionType = SharedTransactionType.TRANSFER, occurredAtEpochMillis = stale.occurredAtEpochMillis,
            bankName = stale.bankName, accountLast4 = stale.accountLast4
        )
        assertIs<TransactionMutationResult.NotFound>(update.execute(stale.id, rename))

        assertTrue(live().isEmpty())
        assertEquals(100_000L, balance(wallet))
        assertEquals(0L, balance(savings))
    }

    @Test
    fun aSplitLegKeepsItsAmountUntilTheSplitIsRemoved() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0)
        transfers.add("pair-1", move(10_000))
        val leg = live().single { it.isTransferIn }
        transactions.replaceSplits(leg.id, listOf(SharedTransactionSplit("Savings", 4_000), SharedTransactionSplit("Rent", 6_000)))

        assertIs<TransactionMutationResult.ValidationError>(transfers.update(leg.id, move(20_000)))
        assertEquals(90_000L, balance(wallet))
        assertEquals(10_000L, balance(savings))
        // The same money with a new note still saves.
        assertIs<TransactionMutationResult.Success>(transfers.update(leg.id, move(10_000).copy(note = "Test note")))
    }

    @Test
    fun chatDeletesBothLegs() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0)
        transfers.add("pair-1", move(10_000))
        val accounts = RoomSharedAccountRepository(balances, db.cardDao(), db.transactionDao())
        val chat = ChatAssistant(transactions, accounts, RoomSharedCategoryRepository(db.categoryDao()))

        assertNull(chat.confirm(PendingChatAction.Delete(live().first())))

        assertTrue(live().isEmpty())
        assertEquals(100_000L, balance(wallet))
        assertEquals(0L, balance(savings))
    }

    @Test
    fun aBackupKeepsThePairAndRefusesHalfOfOne() = runTest {
        openAccount(wallet, 100_000)
        openAccount(savings, 0)
        transfers.add("pair-1", move(10_000))

        val backup = db.backupDao().read().toSnapshot()
        db.backupDao().replace(backup.toTables(nowEpochMillis = 5_000L))
        assertEquals(90_000L, balance(wallet))
        assertEquals(10_000L, balance(savings))
        assertEquals(listOf("pair-1", "pair-1"), live().map { it.transferPairId })

        // Still a pair after the restore: deleting a leg deletes both and puts the money back.
        transactions.softDelete(live().first().id, 6_000L)
        assertEquals(100_000L, balance(wallet))
        assertEquals(0L, balance(savings))

        val half = backup.copy(transactions = backup.transactions.filter { it.isTransferIn })
        assertFailsWith<InvalidTransferException> { db.backupDao().replace(half.toTables(nowEpochMillis = 7_000L)) }
    }
}
