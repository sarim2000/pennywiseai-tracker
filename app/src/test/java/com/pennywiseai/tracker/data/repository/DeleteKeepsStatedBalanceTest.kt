package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.BalanceRowAfter
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * #1606 / #1629 item 3: deleting or editing an SMS transaction moves its own balance
 * row and the derived rows after it, up to the next row whose SMS stated the balance.
 * A bank-stated balance wins, so the shown balance moves only when none follows.
 */
class DeleteKeepsStatedBalanceTest {

    private val rows = mutableListOf<AccountBalanceEntity>()
    private val stated = mutableMapOf<Long, Boolean>() // transaction id -> SMS stated a balance
    private var nextId = 1L

    private val dao = Proxy.newProxyInstance(
        AccountBalanceDao::class.java.classLoader, arrayOf(AccountBalanceDao::class.java)
    ) { _, method, args ->
        fun account(r: AccountBalanceEntity) = r.bankName == args[0] && r.accountLast4 == args[1]
        when (method.name) {
            "insertBalance" -> {
                val row = args[0] as AccountBalanceEntity
                rows.removeAll { it.bankName == row.bankName && it.accountLast4 == row.accountLast4 && it.timestamp == row.timestamp }
                rows += row.copy(id = nextId++)
                nextId - 1
            }
            "getLatestBalance" -> rows.filter(::account).maxByOrNull { it.timestamp }
            "getOpeningRow" -> null
            "countSmsSourcedBalances" -> rows.count { account(it) && it.smsSource != null }
            "getBalanceAtOrBefore" -> rows.filter { account(it) && it.timestamp <= args[2] as LocalDateTime }
                .maxByOrNull { it.timestamp }
            "getBalanceRowsAfter" -> rows.filter { account(it) && it.timestamp > args[2] as LocalDateTime }
                .sortedBy { it.timestamp }
                .map {
                    val derived = it.sourceType == "TRANSACTION" &&
                        (it.smsSource == null || stated[it.transactionId] == false)
                    BalanceRowAfter(it.id, it.balance, it.creditLimit, derived)
                }
            "getBalancesForTransaction" -> rows.filter { it.transactionId == args[0] }
            "updateBalanceById" -> {
                val i = rows.indexOfFirst { it.id == args[0] }
                rows[i] = rows[i].copy(balance = args[1] as BigDecimal)
                Unit
            }
            else -> error("unexpected ${method.name}")
        }
    } as AccountBalanceDao

    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(dao, mockk(), database, mockk(relaxed = true), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))

    @Before
    fun setUp() {
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
    }

    @After
    fun tearDown() = unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")

    private fun at(h: Int) = LocalDateTime.of(2026, 1, 1, h, 0)

    private val types = mutableMapOf<Long, Pair<TransactionType, String>>()

    private fun reset() {
        rows.clear(); stated.clear(); nextId = 1
    }

    private fun sms(
        id: Long, h: Int, type: TransactionType, amount: String, statedBalance: String? = null,
        card: Boolean = false, limit: String? = null, bank: String = BANK, acct: String = ACCT
    ) = runBlocking {
        stated[id] = statedBalance != null
        types[id] = type to amount
        repo.insertSmsTransactionBalance(bank, acct, at(h)) { before ->
            AccountBalanceEntity(
                bankName = bank, accountLast4 = acct, timestamp = at(h), transactionId = id,
                smsSource = "test sms $id", sourceType = "TRANSACTION", isCreditCard = card,
                balance = BalanceCalculator.balanceAfter(
                    statedBalance?.let(::BigDecimal), card, type, BigDecimal(amount), "INR", "INR", before
                ),
                creditLimit = limit?.let(::BigDecimal)
            )
        }
    }

    private fun txn(id: Long, amount: String? = null) = TransactionEntity(
        id = id, amount = BigDecimal(amount ?: types.getValue(id).second),
        merchantName = "m", category = "c", transactionType = types.getValue(id).first,
        dateTime = at(0), transactionHash = "h$id", bankName = BANK, accountNumber = ACCT
    )

    private fun delete(id: Long) = runBlocking { repo.applyDeleteBalanceShift(txn(id)) }
    private fun restore(id: Long) = runBlocking { repo.applyRestoreBalanceShift(txn(id)) }
    private fun edit(id: Long, newAmount: String) {
        runBlocking { repo.reflectTransactionEdit(txn(id), txn(id, amount = newAmount)) }
        types[id] = types.getValue(id).first to newAmount
    }

    private fun history(bank: String = BANK, acct: String = ACCT) =
        rows.filter { it.bankName == bank && it.accountLast4 == acct }.sortedBy { it.timestamp }
            .map { it.timestamp.hour to it.balance.toPlainString() }

    private fun snapshot() = rows.sortedBy { it.id }.toList()

    /** 9: bank says 1000. 10: -100, 11: -50 (balance not stated). 12: bank says 700. 13: -20. */
    private fun withLaterAnchor() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 10, TransactionType.EXPENSE, "100.00")
        sms(3, 11, TransactionType.EXPENSE, "50.00")
        sms(4, 12, TransactionType.EXPENSE, "300.00", statedBalance = "700.00")
        sms(5, 13, TransactionType.EXPENSE, "20.00")
    }

    private fun withoutLaterAnchor() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 10, TransactionType.EXPENSE, "100.00")
        sms(3, 11, TransactionType.EXPENSE, "50.00")
    }

    @Test
    fun `deleting an old debit keeps the balance a later SMS stated`() {
        withLaterAnchor()
        delete(2)
        assertEquals(
            listOf(9 to "1000.00", 10 to "1000.00", 11 to "950.00", 12 to "700.00", 13 to "680.00"), history()
        )
        assertEquals(5, rows.size) // no correction row
    }

    @Test
    fun `deleting a debit with no later stated balance moves the latest by its amount`() {
        withoutLaterAnchor()
        delete(2)
        assertEquals(listOf(9 to "1000.00", 10 to "1000.00", 11 to "950.00"), history())
        assertEquals(BigDecimal("950.00"), rows.maxBy { it.timestamp }.balance) // 850 + 100, as before
    }

    @Test
    fun `deleting the most recent transaction`() {
        withoutLaterAnchor()
        delete(3)
        assertEquals(listOf(9 to "1000.00", 10 to "900.00", 11 to "900.00"), history())
        assertEquals(3, rows.size)
    }

    @Test
    fun `editing the amount keeps a later stated balance`() {
        withLaterAnchor()
        edit(2, "130.00") // up by 30
        assertEquals(
            listOf(9 to "1000.00", 10 to "870.00", 11 to "820.00", 12 to "700.00", 13 to "680.00"), history()
        )
        edit(3, "20.00") // down by 30
        assertEquals(
            listOf(9 to "1000.00", 10 to "870.00", 11 to "850.00", 12 to "700.00", 13 to "680.00"), history()
        )
    }

    @Test
    fun `editing the amount with no later stated balance moves the latest`() {
        withoutLaterAnchor()
        edit(2, "130.00")
        assertEquals(listOf(9 to "1000.00", 10 to "870.00", 11 to "820.00"), history())
        edit(2, "70.00")
        assertEquals(listOf(9 to "1000.00", 10 to "930.00", 11 to "880.00"), history())
        assertEquals(3, rows.size)
    }

    @Test
    fun `a card spend deleted keeps the limit and the owed after a later stated owed`() {
        sms(1, 9, TransactionType.CREDIT, "100.00", statedBalance = "100.00", card = true, limit = "10000.00")
        sms(2, 10, TransactionType.CREDIT, "200.00", card = true, limit = "10000.00")
        sms(3, 11, TransactionType.CREDIT, "50.00", card = true, limit = "10000.00")
        sms(4, 12, TransactionType.CREDIT, "10.00", statedBalance = "360.00", card = true, limit = "10000.00")
        sms(5, 13, TransactionType.CREDIT, "40.00", card = true, limit = "10000.00")

        delete(2)

        assertEquals(
            listOf(9 to "100.00", 10 to "100.00", 11 to "150.00", 12 to "360.00", 13 to "400.00"), history()
        )
        assertEquals(setOf(BigDecimal("10000.00")), rows.map { it.creditLimit }.toSet())
    }

    @Test
    fun `a card spend deleted with no later stated owed lowers the owed and raises the available`() {
        sms(1, 9, TransactionType.CREDIT, "100.00", statedBalance = "100.00", card = true, limit = "10000.00")
        sms(2, 10, TransactionType.CREDIT, "200.00", card = true, limit = "10000.00")
        sms(3, 11, TransactionType.CREDIT, "50.00", card = true, limit = "10000.00")

        delete(2)

        assertEquals(listOf(9 to "100.00", 10 to "100.00", 11 to "150.00"), history())
        val latest = rows.maxBy { it.timestamp }
        assertEquals(BigDecimal("9850.00"), latest.creditLimit!! - latest.balance)
        assertEquals(setOf(BigDecimal("10000.00")), rows.map { it.creditLimit }.toSet())
    }

    @Test
    fun `restoring a deleted transaction returns every row to what it was`() {
        withLaterAnchor()
        val before = snapshot()
        delete(2)
        restore(2)
        assertEquals(before, snapshot())

        reset()
        withoutLaterAnchor()
        val before2 = snapshot()
        delete(3)
        restore(3)
        assertEquals(before2, snapshot())
    }

    @Test
    fun `two deletes end the same in either order`() {
        withLaterAnchor()
        delete(2)
        delete(3)
        val oneWay = history()
        reset()
        withLaterAnchor()
        delete(3)
        delete(2)
        assertEquals(oneWay, history())
        assertEquals(listOf(9 to "1000.00", 10 to "1000.00", 11 to "1000.00", 12 to "700.00", 13 to "680.00"), oneWay)
    }

    @Test
    fun `a transfer between two tracked accounts is taken back on each account's own rows`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 9, TransactionType.EXPENSE, "10.00", statedBalance = "500.00", bank = "Other", acct = "7777")
        // A manual transfer of 100 from BANK to Other, as insertTransferWithBalance writes it.
        for ((bank, acct, balance) in listOf(
            Triple(BANK, ACCT, "900.00"), Triple("Other", "7777", "600.00")
        )) {
            rows += AccountBalanceEntity(
                id = nextId++, bankName = bank, accountLast4 = acct, balance = BigDecimal(balance),
                timestamp = at(10), transactionId = 9, sourceType = "TRANSACTION"
            )
        }
        sms(3, 11, TransactionType.EXPENSE, "50.00") // later spend on the source account: 850
        sms(4, 12, TransactionType.EXPENSE, "10.00", statedBalance = "590.00", bank = "Other", acct = "7777")
        val transfer = TransactionEntity(
            id = 9, amount = BigDecimal("100.00"), merchantName = "m", category = "c",
            transactionType = TransactionType.TRANSFER, dateTime = at(10), transactionHash = "h9",
            fromAccount = ACCT, fromBankName = BANK, toAccount = "7777", toBankName = "Other"
        )

        runBlocking { repo.applyDeleteBalanceShift(transfer) }

        assertEquals(listOf(9 to "1000.00", 10 to "1000.00", 11 to "950.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "500.00", 12 to "590.00"), history("Other", "7777")) // stated 590 kept
        runBlocking { repo.applyRestoreBalanceShift(transfer) }
        assertEquals(listOf(9 to "1000.00", 10 to "900.00", 11 to "850.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "600.00", 12 to "590.00"), history("Other", "7777"))
    }

    @Test
    fun `an SMS in another currency than its account moves nothing when deleted`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        runBlocking {
            repo.insertSmsTransactionBalance(BANK, ACCT, at(10)) { before ->
                AccountBalanceEntity(
                    bankName = BANK, accountLast4 = ACCT, timestamp = at(10), transactionId = 2,
                    smsSource = "usd", sourceType = "TRANSACTION", balance = before!!
                )
            }
        }
        stated[2] = false
        types[2] = TransactionType.EXPENSE to "5.00"
        runBlocking { repo.applyDeleteBalanceShift(txn(2).copy(currency = "USD")) }
        assertEquals(listOf(9 to "1000.00", 10 to "1000.00"), history())
    }

    private companion object {
        const val BANK = "Test Bank"
        const val ACCT = "1234"
    }
}
