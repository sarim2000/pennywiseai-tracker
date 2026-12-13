package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.RestoreTransactionUseCase
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * #1530: a manual account with no OPENING row must still give the money back on delete
 * and take it again on restore. The fakes honour `is_deleted = 0` in the sums, which is
 * what makes the pin-before-write ordering matter.
 */
class DeleteRestoreOpeningTest {
    private val t0 = LocalDateTime.of(2026, 1, 1, 12, 0)
    private val rows = mutableListOf<AccountBalanceEntity>()
    private val txns = mutableMapOf<Long, TransactionEntity>()
    private var nextId = 1L

    private val balanceDao = mockk<AccountBalanceDao>(relaxed = true) {
        coEvery { insertBalance(any()) } answers {
            val row = firstArg<AccountBalanceEntity>().copy(id = nextId++)
            rows.add(row)
            row.id
        }
        coEvery { getLatestBalance(any(), any()) } answers { forAccount(firstArg(), secondArg()).maxByOrNull { it.timestamp } }
        coEvery { getLatestBalanceByLast4(any()) } answers { rows.filter { it.accountLast4 == firstArg<String>() }.maxByOrNull { it.timestamp } }
        coEvery { getOpeningRow(any(), any()) } answers {
            forAccount(firstArg(), secondArg()).filter { it.sourceType == "OPENING" }.minByOrNull { it.timestamp }
        }
        coEvery { getManualCurrentRow(any(), any()) } answers {
            forAccount(firstArg(), secondArg()).filter { it.sourceType == "MANUAL" }.maxByOrNull { it.timestamp }
        }
        coEvery { getEarliestBalanceTimestamp(any(), any()) } answers { forAccount(firstArg(), secondArg()).minOfOrNull { it.timestamp } }
        coEvery { countSmsSourcedBalances(any(), any()) } returns 0
        coEvery { getAllLatestBalancesOnce() } answers {
            rows.groupBy { it.bankName to it.accountLast4 }.values.map { r -> r.maxBy { it.timestamp } }
        }
        coEvery { getOwnBalanceRow(any(), any(), any()) } answers {
            forAccount(firstArg(), secondArg()).filter { it.transactionId == thirdArg<Long>() }.minByOrNull { it.timestamp }
        }
        coEvery { updateBalanceAndTimestampById(any(), any(), any()) } answers {
            val i = rows.indexOfFirst { it.id == firstArg<Long>() }
            rows[i] = rows[i].copy(balance = secondArg(), timestamp = thirdArg())
        }
    }
    private val transactionDao = mockk<TransactionDao>(relaxed = true) {
        coEvery { getTransactionsForAccountStrict(any(), any()) } answers {
            txns.values.filter { !it.isDeleted && it.bankName == firstArg<String>() && it.accountNumber == secondArg<String>() }
        }
        coEvery { getTransfersForAccount(any()) } answers {
            txns.values.filter {
                !it.isDeleted && it.transactionType == TransactionType.TRANSFER &&
                    (it.fromAccount == firstArg<String>() || it.toAccount == firstArg<String>())
            }
        }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val balances = AccountBalanceRepository(
        balanceDao, transactionDao, database, mockk(relaxed = true),
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
    )
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(any()) } answers { txns[firstArg()] }
        coEvery { deleteTransaction(any(), any()) } answers { txns[firstArg<TransactionEntity>().id] = firstArg<TransactionEntity>().copy(isDeleted = true) }
        coEvery { undoDeleteTransaction(any()) } answers { txns[firstArg<TransactionEntity>().id] = firstArg<TransactionEntity>().copy(isDeleted = false) }
    }
    private val delete = object : DeleteTransactionUseCase(database, transactions, balances) {
        override suspend fun <R> runInTransaction(block: suspend () -> R): R = block()
    }
    private val restore = object : RestoreTransactionUseCase(database, transactions, balances) {
        override suspend fun <R> runInTransaction(block: suspend () -> R): R = block()
    }

    @Before
    fun setUp() {
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
    }

    @After
    fun tearDown() = unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")

    private fun forAccount(bank: String, last4: String) = rows.filter { it.bankName == bank && it.accountLast4 == last4 }

    private fun manual(account: String, balance: String) {
        rows.add(AccountBalanceEntity(id = nextId++, bankName = BANK, accountLast4 = account, balance = BigDecimal(balance), timestamp = t0, sourceType = "MANUAL"))
    }

    private fun txn(id: Long, type: TransactionType, amount: String, account: String = A) =
        TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
            transactionType = type, dateTime = t0, transactionHash = "h$id", bankName = BANK, accountNumber = account
        ).also { txns[id] = it }

    private fun transfer(id: Long, amount: String, bank: String? = BANK) =
        TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
            transactionType = TransactionType.TRANSFER, dateTime = t0, transactionHash = "h$id",
            fromAccount = A, toAccount = B, fromBankName = bank, toBankName = bank
        ).also { txns[id] = it }

    private fun assertBalance(expected: String, account: String = A) {
        val actual = forAccount(BANK, account).maxByOrNull { it.timestamp }!!.balance
        assertEquals(0, BigDecimal(expected).compareTo(actual))
    }

    @Test
    fun `deleting a same-digits SMS transfer re-derives the manual account it credited when the SMS account is newer`() = runBlocking {
        // Other Bank ••A, kept by hand: 3000 opening plus the transfer's 500.
        rows.add(AccountBalanceEntity(id = nextId++, bankName = OTHER, accountLast4 = A, balance = BigDecimal("3000"), timestamp = t0.minusDays(1), sourceType = "OPENING"))
        rows.add(AccountBalanceEntity(id = nextId++, bankName = OTHER, accountLast4 = A, balance = BigDecimal("3500"), timestamp = t0, sourceType = "MANUAL"))
        // The SMS's own account, tracked by SMS, with a later row: a last-4 lookup finds it first.
        rows.add(AccountBalanceEntity(id = nextId++, bankName = BANK, accountLast4 = A, balance = BigDecimal("4500"), timestamp = t0.plusDays(1), sourceType = "TRANSACTION", smsSource = "sms"))
        // As the mapper saves a Bank ••A "to ••A" SMS (#1742): source stamped, destination another account.
        val t = TransactionEntity(
            id = 1, amount = BigDecimal("500"), merchantName = "Synthetic", category = "Others",
            transactionType = TransactionType.TRANSFER, dateTime = t0, transactionHash = "h1", smsBody = "synthetic",
            bankName = BANK, accountNumber = A, fromAccount = A, fromBankName = BANK, toAccount = A, ownLegStamped = true
        ).also { txns[1] = it }
        delete(t)
        assertEquals(0, BigDecimal("3000").compareTo(forAccount(OTHER, A).maxBy { it.timestamp }.balance))
    }

    @Test
    fun `deleting an expense gives the money back, restoring takes it again`() = runBlocking {
        manual(A, "450")
        delete(txn(1, TransactionType.EXPENSE, "50"))
        assertBalance("500")
        restore(txns.getValue(1))
        assertBalance("450")
    }

    @Test
    fun `restoring first, with no opening row yet, takes the money`() = runBlocking {
        manual(A, "500")
        val deleted = txn(1, TransactionType.EXPENSE, "50").copy(isDeleted = true)
        txns[1] = deleted
        restore(deleted)
        assertBalance("450")
    }

    @Test
    fun `restoring a transfer first, with no opening rows yet, moves both accounts`() = runBlocking {
        manual(A, "500")
        manual(B, "500")
        val deleted = transfer(1, "100").copy(isDeleted = true)
        txns[1] = deleted
        restore(deleted)
        assertBalance("400", A)
        assertBalance("600", B)
    }

    @Test
    fun `deleting an income takes it back`() = runBlocking {
        manual(A, "550")
        delete(txn(1, TransactionType.INCOME, "50"))
        assertBalance("500")
    }

    @Test
    fun `deleting a standalone transfer between manual accounts moves both back, restore moves both again`() = runBlocking {
        manual(A, "400")
        manual(B, "600")
        delete(transfer(1, "100"))
        assertBalance("500", A)
        assertBalance("500", B)
        restore(txns.getValue(1))
        assertBalance("400", A)
        assertBalance("600", B)
    }

    @Test
    fun `bulk delete of two rows on one account returns both`() = runBlocking {
        manual(A, "420")
        delete(listOf(txn(1, TransactionType.EXPENSE, "50"), txn(2, TransactionType.EXPENSE, "30")))
        assertBalance("500")
        restore(txns.values.toList())
        assertBalance("420")
    }

    @Test
    fun `an account that already has an opening row behaves the same`() = runBlocking {
        rows.add(AccountBalanceEntity(id = nextId++, bankName = BANK, accountLast4 = A, balance = BigDecimal("500"), timestamp = t0.minusDays(1), sourceType = "OPENING"))
        manual(A, "450")
        delete(txn(1, TransactionType.EXPENSE, "50"))
        assertBalance("500")
        restore(txns.getValue(1))
        assertBalance("450")
    }

    @Test
    fun `pinning a transfer leg with no recorded bank resolves it by last-4`() = runBlocking {
        manual(A, "400")
        manual(B, "600")
        balances.pinManualOpenings(transfer(1, "100", bank = null))
        assertNotNull(balanceDao.getOpeningRow(BANK, A))
        assertNotNull(balanceDao.getOpeningRow(BANK, B))
    }

    private companion object {
        const val BANK = "Cash"
        const val A = "1111"
        const val B = "2222"
        const val OTHER = "Other Bank"
    }
}
