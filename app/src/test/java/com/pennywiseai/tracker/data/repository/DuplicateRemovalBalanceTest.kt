package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.BalanceRowAfter
import com.pennywiseai.tracker.data.database.dao.BalanceRowAt
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.worker.smsscan.SmsScanCleanup
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #1538: removing an automatically found duplicate gives its amount back to the account. */
class DuplicateRemovalBalanceTest {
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
        coEvery { getLatestBalance(any(), any()) } answers { forAccount(secondArg()).maxByOrNull { it.timestamp } }
        coEvery { getLatestBalanceByLast4(any()) } answers { forAccount(firstArg()).maxByOrNull { it.timestamp } }
        coEvery { getBalanceHistoryForAccount(any(), any()) } answers { forAccount(secondArg()).sortedByDescending { it.timestamp } }
        // The DAO's own rule: a TRANSACTION row is derived unless its SMS stated a balance.
        coEvery { getBalanceRowsAfter(any(), any(), any(), any()) } answers {
            forAccount(secondArg()).filter { it.timestamp > thirdArg<LocalDateTime>() }.sortedBy { it.timestamp }.map {
                val derived = it.sourceType == "TRANSACTION" &&
                    (it.smsSource == null || txns[it.transactionId]?.balanceAfter == null)
                BalanceRowAfter(it.id, it.balance, it.creditLimit, derived)
            }
        }
        coEvery { getOwnBalanceRow(any(), any(), any()) } answers {
            forAccount(secondArg()).filter { it.transactionId == thirdArg<Long>() }.minByOrNull { it.timestamp }
        }
        coEvery { getOwnBalanceRowViaDebitCard(any(), any(), any()) } returns null // no cards here
        coEvery { getBalanceRowsAfterPage(any(), any(), any(), any(), any()) } answers {
            forAccount(secondArg()).filter { it.timestamp > thirdArg<LocalDateTime>() }.sortedBy { it.timestamp }.map {
                val derived = it.sourceType == "TRANSACTION" &&
                    (it.smsSource == null || txns[it.transactionId]?.balanceAfter == null)
                BalanceRowAt(it.id, it.balance, it.creditLimit, derived, it.timestamp)
            }
        }
        coEvery { updateBalanceById(any(), any()) } answers {
            val i = rows.indexOfFirst { it.id == firstArg<Long>() }
            rows[i] = rows[i].copy(balance = secondArg())
        }
        coEvery { getOpeningRow(any(), any()) } answers { forAccount().filter { it.sourceType == "OPENING" }.minByOrNull { it.timestamp } }
        coEvery { getManualCurrentRow(any(), any()) } answers { forAccount().filter { it.sourceType == "MANUAL" }.maxByOrNull { it.timestamp } }
        coEvery { getEarliestBalanceTimestamp(any(), any()) } answers { forAccount().minOfOrNull { it.timestamp } }
        coEvery { countSmsSourcedBalances(any(), any()) } returns 0
        coEvery { updateBalanceAndTimestampById(any(), any(), any()) } answers {
            val i = rows.indexOfFirst { it.id == firstArg<Long>() }
            rows[i] = rows[i].copy(balance = secondArg(), timestamp = thirdArg())
        }
        coEvery { deleteBalancesForTransaction(any()) } answers {
            val before = rows.size
            rows.removeAll { it.transactionId == firstArg<Long>() }
            before - rows.size
        }
    }
    private val transactionDao = mockk<TransactionDao>(relaxed = true) {
        coEvery { getTransactionsForAccountStrict(any(), any()) } answers { txns.values.filter { !it.isDeleted } }
        coEvery { getTransactionById(any()) } answers { txns[firstArg()] }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val balances = AccountBalanceRepository(
        balanceDao, transactionDao, database, mockk(relaxed = true),
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
    )
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(any()) } answers { txns[firstArg()] }
        coEvery { deleteDuplicate(any(), any()) } answers {
            txns[firstArg()] = txns.getValue(firstArg()).copy(isDeleted = true)
            true
        }
    }
    private val cleanup = SmsScanCleanup(
        unrecognizedSmsRepository = mockk(relaxed = true),
        transactionRepository = transactions,
        accountBalanceRepository = balances,
        ruleRepository = mockk(relaxed = true),
        llmRepository = mockk(relaxed = true),
        database = database,
    )

    @Before
    fun setUp() {
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
    }

    @After
    fun tearDown() = unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")

    private fun forAccount(acct: String = A) = rows.filter { it.bankName == BANK && it.accountLast4 == acct }

    private fun row(balance: String, minutes: Long, source: String?, txnId: Long? = null, sms: Boolean = txnId != null, acct: String = A) {
        rows.add(
            AccountBalanceEntity(
                id = nextId++, bankName = BANK, accountLast4 = acct, balance = BigDecimal(balance),
                timestamp = t0.plusMinutes(minutes), sourceType = source, transactionId = txnId,
                smsSource = if (sms) "sms" else null
            )
        )
    }

    private fun expense(id: Long, amount: String, statedBalance: String? = null) {
        txns[id] = TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
            transactionType = TransactionType.EXPENSE, dateTime = t0, transactionHash = "h$id",
            bankName = BANK, accountNumber = A, balanceAfter = statedBalance?.let { BigDecimal(it) }
        )
    }

    private fun removeDuplicate() = runBlocking {
        coEvery { transactions.findGPayDuplicatesForCleanup() } returns mapOf(2L to 1L)
        cleanup.run(savedAny = false)
    }

    private fun assertBalance(expected: String, acct: String = A) {
        assertEquals(0, BigDecimal(expected).compareTo(forAccount(acct).maxByOrNull { it.timestamp }!!.balance))
    }

    @Test
    fun `sms account keeps the money after a later transaction`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        expense(3, "100"); row("4300", 3, "TRANSACTION", 3)
        removeDuplicate()
        assertBalance("4600")
    }

    @Test
    fun `sms account with no later transaction is not refunded twice`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        removeDuplicate()
        assertBalance("4700")
    }

    @Test
    fun `manual account shows only the kept expense straight away`() {
        row("100", -1440, "OPENING")
        expense(1, "15"); expense(2, "15"); row("70", 0, "MANUAL")
        removeDuplicate()
        assertBalance("85")
    }

    @Test
    fun `a later bank-stated balance already excludes the duplicate, so no refund`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        expense(3, "100", statedBalance = "4600"); row("4600", 3, "TRANSACTION", 3)
        removeDuplicate()
        assertBalance("4600")
    }

    @Test
    fun `a duplicate whose own row is a bank-stated balance never distorted anything`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300", statedBalance = "4700"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300", statedBalance = "4700"); row("4700", 2, "TRANSACTION", 2)
        removeDuplicate()
        assertBalance("4700")
    }

    @Test
    fun `a duplicate the user already deleted is not refunded again`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        txns[2] = txns.getValue(2).copy(isDeleted = true)
        row("4700", 3, "TRANSACTION") // the user delete's own refund row
        removeDuplicate()
        assertBalance("4700")
    }

    @Test
    fun `a later edit of an older stated transaction is not a bank-stated balance`() {
        expense(9, "50", statedBalance = "5000"); row("5000", 0, "TRANSACTION", 9)
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        row("4390", 3, "TRANSACTION", 9, sms = false) // the edit's delta row: derived, the duplicate is still in it
        removeDuplicate()
        assertBalance("4690")
    }

    @Test
    fun `a stated duplicate removed in the same cleanup keeps anchoring the account`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        expense(3, "100"); row("4300", 3, "TRANSACTION", 3)
        expense(4, "300", statedBalance = "4600"); row("4600", 4, "TRANSACTION", 4)
        coEvery { transactions.findGPayDuplicatesForCleanup() } returns mapOf(2L to 1L, 4L to 1L)
        runBlocking { cleanup.run(savedAny = false) }
        assertBalance("4600")
    }

    @Test
    fun `a stated balance at the duplicate's own timestamp still anchors the account`() {
        row("5000", 0, "SMS_BALANCE")
        expense(1, "300"); row("4700", 1, "TRANSACTION", 1)
        expense(2, "300"); row("4400", 2, "TRANSACTION", 2)
        expense(3, "100", statedBalance = "4600"); row("4600", 2, "TRANSACTION", 3) // same minute, later id
        removeDuplicate()
        assertBalance("4600")
    }

    @Test
    fun `a duplicate SMS transfer gives back only its own account's leg`() {
        // A transfer SMS moves only the account it came from (#1688); the other leg's own SMS moves that one.
        row("2000", 0, "SMS_BALANCE"); row("2000", 0, "SMS_BALANCE", acct = B)
        listOf(1L, 2L).forEach { id ->
            txns[id] = TransactionEntity(
                id = id, amount = BigDecimal("500"), merchantName = "Synthetic", category = "Others",
                transactionType = TransactionType.TRANSFER, dateTime = t0, transactionHash = "h$id",
                bankName = BANK, accountNumber = A, fromAccount = A, toAccount = B
            )
            row((2000 - 500 * id).toString(), id, "TRANSACTION", id)
        }
        row("800", 3, "TRANSACTION", 3) // a later derived row
        expense(3, "200")
        removeDuplicate()
        assertBalance("1300")
        assertBalance("2000", acct = B)
    }

    @Test
    fun `a duplicate SMS transfer naming no leg never moved the balance, so nothing is given back`() {
        row("2000", 0, "SMS_BALANCE")
        listOf(1L, 2L).forEach { id ->
            txns[id] = TransactionEntity(
                id = id, amount = BigDecimal("500"), merchantName = "Synthetic", category = "Others",
                transactionType = TransactionType.TRANSFER, dateTime = t0, transactionHash = "h$id",
                bankName = BANK, accountNumber = A
            )
            row("2000", id, "TRANSACTION", id)
        }
        removeDuplicate()
        assertBalance("2000")
    }

    @Test
    fun `a duplicate SMS transfer booked before #1688 never moved the balance, so nothing is given back`() {
        // Seen on a device: a transfer SMS leaves both accounts as they were; its row is a snapshot.
        row("2000", 0, "SMS_BALANCE"); row("2000", 0, "SMS_BALANCE", acct = B)
        listOf(1L, 2L).forEach { id ->
            txns[id] = TransactionEntity(
                id = id, amount = BigDecimal("500"), merchantName = "Synthetic", category = "Others",
                transactionType = TransactionType.TRANSFER, dateTime = t0, transactionHash = "h$id",
                bankName = BANK, accountNumber = A, fromAccount = A, toAccount = B
            )
            row("2000", id, "TRANSACTION", id)
        }
        removeDuplicate()
        assertBalance("2000")
        assertBalance("2000", acct = B)
    }

    @Test
    fun `a duplicate SMS transfer booked before #1688 leaves a later derived row as it is`() {
        row("2000", 0, "SMS_BALANCE")
        listOf(1L, 2L).forEach { id ->
            txns[id] = TransactionEntity(
                id = id, amount = BigDecimal("500"), merchantName = "Synthetic", category = "Others",
                transactionType = TransactionType.TRANSFER, dateTime = t0, transactionHash = "h$id",
                bankName = BANK, accountNumber = A, fromAccount = A, toAccount = B
            )
            row("2000", id, "TRANSACTION", id)
        }
        expense(3, "200"); row("1800", 3, "TRANSACTION", 3)
        removeDuplicate()
        assertBalance("1800")
    }

    private companion object {
        const val B = "2222"
        const val BANK = "Cash"
        const val A = "1111"
    }
}
