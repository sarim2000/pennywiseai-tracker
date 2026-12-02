package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.toItem
import com.pennywiseai.shared.domain.reimbursements.Reimbursements
import com.pennywiseai.shared.domain.usecase.CreateManualTransactionUseCase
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
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Reimbursable expenses on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class ReimbursementStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val ledger = db.ledgerDao()
    private val dao = db.transactionDao()
    private val transactions = RoomSharedTransactionRepository(dao, ledger)
    private val create = CreateManualTransactionUseCase(transactions)
    private val update = UpdateManualTransactionUseCase(transactions)
    private val trips = db.tripDao()

    @AfterTest
    fun close() = db.close()

    private suspend fun openAccount(last4: String, balanceMinor: Long) =
        ledger.saveAccount(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = last4, timestampEpochMillis = 1L, balanceMinor = balanceMinor,
                accountType = "SAVINGS", isCreditCard = false, currency = "JOD", createdAtEpochMillis = 1L
            )
        )

    private fun input(amountMinor: Long, type: SharedTransactionType = SharedTransactionType.EXPENSE, merchant: String = "Test Shop") =
        ManualTransactionInput(
            amountMinor = amountMinor, merchantName = merchant, category = "Travel", currency = "JOD",
            transactionType = type, occurredAtEpochMillis = 1_000L, bankName = "Test Wallet", accountLast4 = "0001"
        )

    private suspend fun add(amountMinor: Long, type: SharedTransactionType = SharedTransactionType.EXPENSE, merchant: String = "Test Shop"): Long =
        assertIs<TransactionMutationResult.Success>(create.execute(input(amountMinor, type, merchant))).transactionId

    private suspend fun balance(last4: String = "0001") = db.accountBalanceDao().getLatest("Test Wallet", last4)?.balanceMinor

    private suspend fun status(id: Long): String? = dao.getById(id)?.reimbursementStatus

    private suspend fun rows() = transactions.observeTransactions().first().map { it.toItem() }

    @Test
    fun markingPaidBackMovesNoBalanceAddsNoIncomeAndLeavesSpendingAlone() = runTest {
        openAccount("0001", 100_000) // 100.000 JOD
        val hotel = add(10_005)
        val before = PeriodSpending.totals(rows())
        assertEquals(89_995L, balance())

        assertEquals(1, dao.setReimbursement(hotel, Reimbursements.PENDING, 2L))
        assertEquals(1, dao.setReimbursement(hotel, Reimbursements.REIMBURSED, 3L))
        assertEquals(1, dao.setReimbursement(hotel, Reimbursements.REIMBURSED, 4L)) // again: same state

        assertEquals(Reimbursements.REIMBURSED, status(hotel))
        assertEquals(89_995L, balance())
        assertEquals(1, rows().size)
        val after = PeriodSpending.totals(rows())
        assertEquals(listOf(CurrencyTotal("JOD", 10_005)), after.spent)
        assertEquals(before.spent, after.spent)
        assertEquals(before.income, after.income)
    }

    @Test
    fun onlyLiveMoneyOutTakesAStatus() = runTest {
        openAccount("0001", 100_000)
        openAccount("0002", 0)
        val salary = add(50_000, SharedTransactionType.INCOME)
        val gone = add(1_000)
        transactions.softDelete(gone, 2L)
        val transfer = TransferUseCase(transactions).add(
            "pair-1",
            TransferInput(
                amountMinor = 5_000, currency = "JOD", occurredAtEpochMillis = 1_000L, note = null,
                from = TransferAccount("Test Wallet", "0001"), to = TransferAccount("Test Wallet", "0002")
            )
        )
        assertIs<TransactionMutationResult.Success>(transfer)

        assertEquals(0, dao.setReimbursement(salary, Reimbursements.PENDING, 3L))
        assertEquals(0, dao.setReimbursement(gone, Reimbursements.PENDING, 3L))
        rows().filter { it.transferPairId != null }.forEach { leg ->
            assertEquals(0, dao.setReimbursement(leg.transactionId, Reimbursements.PENDING, 3L))
        }
        assertEquals(emptyList(), rows().mapNotNull { it.reimbursementStatus })
    }

    @Test
    fun anEditKeepsTheStatusUnlessTheRowStopsBeingMoneyOut() = runTest {
        openAccount("0001", 100_000)
        val hotel = add(10_005)
        dao.setReimbursement(hotel, Reimbursements.REIMBURSED, 2L)

        // A copy read before it was marked paid back can't undo that.
        val stale = transactions.getById(hotel)!!.copy(reimbursementStatus = null)
        transactions.update(stale.copy(merchantName = "Test Inn"))
        assertEquals(Reimbursements.REIMBURSED, status(hotel))

        assertIs<TransactionMutationResult.Success>(update.execute(hotel, input(12_000)))
        assertEquals(Reimbursements.REIMBURSED, status(hotel))

        assertIs<TransactionMutationResult.Success>(update.execute(hotel, input(12_000, SharedTransactionType.INCOME)))
        assertNull(status(hotel))
    }

    @Test
    fun markingATripSkipsTransfersIncomeAndRowsAlreadyMarkedAndCanRunTwice() = runTest {
        openAccount("0001", 100_000)
        openAccount("0002", 0)
        val hotel = add(10_005, merchant = "Test Hotel")
        val card = add(2_500, SharedTransactionType.CREDIT, merchant = "Test Taxi")
        val refund = add(1_000, SharedTransactionType.INCOME, merchant = "Test Refund")
        val paid = add(3_000, merchant = "Test Museum")
        val lone = add(4_000, SharedTransactionType.TRANSFER, merchant = "Test Move")
        val outside = add(9_000, merchant = "Test Elsewhere")
        dao.setReimbursement(paid, Reimbursements.REIMBURSED, 2L)
        val trip = trips.create(SharedTripEntity(uid = "trip-1", name = "Test Trip", createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L))
        trips.addAll(trip, listOf(hotel, card, refund, paid, lone))
        val balanceBefore = balance()

        assertEquals(2, trips.markReimbursable(trip, 3L))
        assertEquals(0, trips.markReimbursable(trip, 4L)) // a retried tap

        assertEquals(Reimbursements.PENDING, status(hotel))
        assertEquals(Reimbursements.PENDING, status(card))
        assertNull(status(refund))
        assertEquals(Reimbursements.REIMBURSED, status(paid))
        assertNull(status(lone))
        assertNull(status(outside))
        assertEquals(balanceBefore, balance())
    }

    @Test
    fun theReimbursementsReadHasOnlyLiveRowsWithAStatus() = runTest {
        openAccount("0001", 100_000)
        val hotel = add(10_005, merchant = "Test Hotel")
        val taxi = add(2_500, merchant = "Test Taxi")
        val gone = add(1_000, merchant = "Test Gone")
        add(9_000, merchant = "Test Elsewhere")
        dao.setReimbursement(hotel, Reimbursements.PENDING, 2L)
        dao.setReimbursement(taxi, Reimbursements.REIMBURSED, 2L)
        dao.setReimbursement(gone, Reimbursements.PENDING, 2L)
        transactions.softDelete(gone, 3L)

        val read = dao.getReimbursable().map { it.transaction.id to it.transaction.reimbursementStatus }.toSet()
        assertEquals(setOf(hotel to Reimbursements.PENDING, taxi to Reimbursements.REIMBURSED), read)
    }

    @Test
    fun statusesRoundTripThroughABackupAndAFileCantMarkIncome() = runTest {
        openAccount("0001", 100_000)
        val hotel = add(10_005, merchant = "Test Hotel")
        val taxi = add(2_500, merchant = "Test Taxi")
        add(5_000, SharedTransactionType.INCOME, merchant = "Test Salary")
        dao.setReimbursement(hotel, Reimbursements.PENDING, 2L)
        dao.setReimbursement(taxi, Reimbursements.REIMBURSED, 2L)
        val exported = db.backupDao().read().toSnapshot()

        val edited = exported.copy(
            transactions = exported.transactions.map {
                when (it.merchantName) {
                    "Test Salary" -> it.copy(reimbursementStatus = Reimbursements.PENDING)
                    else -> it
                }
            }
        )
        db.backupDao().replace(edited.toTables(nowEpochMillis = 5L))
        db.backupDao().replace(edited.toTables(nowEpochMillis = 6L))

        val byMerchant = db.backupDao().read().toSnapshot().transactions.associate { it.merchantName to it.reimbursementStatus }
        assertEquals(
            mapOf("Test Hotel" to Reimbursements.PENDING, "Test Taxi" to Reimbursements.REIMBURSED, "Test Salary" to null),
            byMerchant
        )
    }

    @Test
    fun aBackupMadeBeforeReimbursementsRestoresRowsAsNotReimbursable() = runTest {
        openAccount("0001", 100_000)
        val hotel = add(10_005)
        dao.setReimbursement(hotel, Reimbursements.PENDING, 2L)
        val old = db.backupDao().read().toSnapshot().let { snapshot ->
            snapshot.copy(transactions = snapshot.transactions.map { it.copy(reimbursementStatus = null) })
        }

        db.backupDao().replace(old.toTables(nowEpochMillis = 5L))

        assertEquals(listOf<String?>(null), rows().map { it.reimbursementStatus })
    }

    @Test
    fun theMigrationAddsTheColumnRoomExpects() = runTest {
        // Room's column for a fresh install, as SQLite reports it: type, not-null and default.
        val fresh = db.useReaderConnection { connection ->
            connection.usePrepared("SELECT type, \"notnull\", dflt_value FROM pragma_table_info('shared_transactions') WHERE name = 'reimbursement_status'") { statement ->
                buildList { while (statement.step()) add(Triple(statement.getText(0), statement.getLong(1), if (statement.isNull(2)) null else statement.getText(2))) }
            }
        }
        assertEquals(listOf(Triple("TEXT", 0L, null as String?)), fresh)
    }
}
