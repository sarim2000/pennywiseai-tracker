package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.BalanceRowAt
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
    private var pages = 0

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
            "getLatestBalanceByLast4" -> rows.filter { it.accountLast4 == args[0] }.maxByOrNull { it.timestamp }
            "getOpeningRow" -> null
            "existsBalanceAt" -> rows.any { account(it) && it.timestamp == args[2] }
            "countSmsSourcedBalances" -> rows.count { account(it) && it.smsSource != null }
            "getBalanceAtOrBefore" -> rows.filter { account(it) && it.timestamp <= args[2] as LocalDateTime }
                .maxByOrNull { it.timestamp }
            "getBalanceRowsAfterPage" -> rows.filter { account(it) && it.timestamp > args[2] as LocalDateTime }
                .sortedBy { it.timestamp }
                .map {
                    val derived = it.sourceType == "TRANSACTION" &&
                        (it.smsSource == null || stated[it.transactionId] == false)
                    BalanceRowAt(it.id, it.balance, it.creditLimit, derived, it.timestamp)
                }.take(args[4] as Int).also { pages++ }
            "getOwnBalanceRow" -> rows.filter { account(it) && it.transactionId == args[2] }.minByOrNull { it.timestamp }
            "updateBalanceAndLimitById" -> {
                val i = rows.indexOfFirst { it.id == args[0] }
                rows[i] = rows[i].copy(balance = args[1] as BigDecimal, creditLimit = args[2] as BigDecimal?)
                Unit
            }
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
    private val currencies = mutableMapOf<Long, String>()

    private fun reset() {
        rows.clear(); stated.clear(); nextId = 1
    }

    private fun sms(
        id: Long, h: Int, type: TransactionType, amount: String, statedBalance: String? = null,
        card: Boolean = false, limit: String? = null, bank: String = BANK, acct: String = ACCT,
        loan: Boolean = false, available: String? = null, currency: String = "INR", time: LocalDateTime = at(h)
    ) = runBlocking {
        stated[id] = statedBalance != null
        types[id] = type to amount
        currencies[id] = currency
        repo.insertSmsTransactionBalance(bank, acct, time) { before ->
            val balance = BalanceCalculator.balanceAfter(
                statedBalance?.let(::BigDecimal), card || loan, type, BigDecimal(amount), currency, "INR", before
            )
            AccountBalanceEntity(
                bankName = bank, accountLast4 = acct, timestamp = time, transactionId = id,
                smsSource = "test sms $id", sourceType = "TRANSACTION", isCreditCard = card, balance = balance,
                accountType = if (loan) AccountBalanceEntity.LOAN_TYPE else "SAVINGS",
                // As both SMS paths do (#486): a stated available + owed, else the limit given.
                creditLimit = available?.let { BigDecimal(it) + balance } ?: limit?.let(::BigDecimal)
            )
        }
    }

    private fun txn(id: Long, amount: String? = null) = TransactionEntity(
        id = id, amount = BigDecimal(amount ?: types.getValue(id).second),
        merchantName = "m", category = "c", transactionType = types.getValue(id).first,
        dateTime = at(0), transactionHash = "h$id", bankName = BANK, accountNumber = ACCT,
        currency = currencies[id] ?: "INR",
        // An SMS that stated the balance saved it with the transaction.
        balanceAfter = if (stated[id] == true) BigDecimal.ONE else null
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

    /** A manual transfer's row on an account, as insertTransferWithBalance writes it. */
    private fun transferRow(bank: String, acct: String, balance: String, id: Long = 9) {
        rows += AccountBalanceEntity(
            id = nextId++, bankName = bank, accountLast4 = acct, balance = BigDecimal(balance),
            timestamp = at(10), transactionId = id, sourceType = "TRANSACTION"
        )
    }

    private fun transfer(
        id: Long = 9, amount: String = "100.00", fromBank: String? = BANK, fromAcct: String = ACCT,
        toBank: String? = "Other", toAcct: String = "7777", body: String? = null
    ) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = "m", category = "c",
        transactionType = TransactionType.TRANSFER, dateTime = at(10), transactionHash = "h$id",
        bankName = BANK, accountNumber = ACCT, fromAccount = fromAcct, fromBankName = fromBank,
        toAccount = toAcct, toBankName = toBank, smsBody = body
    )

    private fun shift(original: TransactionEntity?, updated: TransactionEntity?) =
        runBlocking { repo.applyTransactionBalanceShift(original, updated) }

    @Test
    fun `an amount edit doesn't put the whole transfer on a side it never moved`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 9, TransactionType.EXPENSE, "10.00", statedBalance = "500.00", bank = "Other", acct = "7777")
        transferRow(BANK, ACCT, "900.00") // the "to" side was named (a rule) but never moved

        shift(transfer(), transfer(amount = "150.00"))

        assertEquals(listOf(9 to "1000.00", 10 to "850.00"), history())
        assertEquals(listOf(9 to "500.00"), history("Other", "7777"))
    }

    @Test
    fun `naming the bank of a side the transfer already named isn't a move`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 9, TransactionType.EXPENSE, "10.00", statedBalance = "500.00", bank = "Other", acct = "7777")
        transferRow(BANK, ACCT, "900.00")

        // The editor saves the side it preselected by its last 4 with the account's bank.
        shift(transfer(toBank = null), transfer(amount = "150.00"))

        assertEquals(listOf(9 to "500.00"), history("Other", "7777"))
    }

    @Test
    fun `moving a transfer's destination takes it off the old account and puts it on the new one`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 9, TransactionType.EXPENSE, "10.00", statedBalance = "500.00", bank = "Other", acct = "7777")
        sms(3, 9, TransactionType.EXPENSE, "10.00", statedBalance = "300.00", bank = "Third", acct = "8888")
        transferRow(BANK, ACCT, "900.00")
        transferRow("Other", "7777", "600.00")

        shift(transfer(), transfer(toBank = "Third", toAcct = "8888"))

        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "500.00"), history("Other", "7777"))
        val third = rows.filter { it.bankName == "Third" }.maxBy { it.timestamp }
        assertEquals(BigDecimal("400.00") to 9L, third.balance to third.transactionId)
    }

    @Test
    fun `an old SMS transfer whose sides name no bank moves nothing when deleted, restored or edited`() {
        // A parsed SMS and a statement line both keep their text in sms_body.
        for (body in listOf("synthetic transfer sms", "synthetic statement line")) {
            reset()
            sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
            sms(2, 9, TransactionType.EXPENSE, "10.00", statedBalance = "500.00", bank = "Other", acct = "7777")
            // Saved after schema 64 and before transfers moved balances: its row kept the balance.
            sms(9, 10, TransactionType.TRANSFER, "100.00")
            val old = transfer(fromBank = null, toBank = null, body = body)
            val before = snapshot()

            runBlocking { repo.applyDeleteBalanceShift(old) }
            assertEquals(body, before, snapshot())
            runBlocking { repo.applyRestoreBalanceShift(old) }
            assertEquals(body, before, snapshot())
            shift(old, old.copy(amount = BigDecimal("150.00")))
            assertEquals(body, before, snapshot())
        }
    }

    @Test
    fun `picking an old SMS transfer's own account in the editor moves it once, and a delete gives it back`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        // Saved before transfers moved balances: its own row kept the balance.
        sms(9, 10, TransactionType.TRANSFER, "100.00")
        val old = transfer(fromBank = null, toBank = null, body = "synthetic transfer sms")
        val before = snapshot()

        // The user picks the source account, so its bank is saved, and edits the amount.
        val picked = old.copy(fromBankName = BANK, amount = BigDecimal("150.00"))
        shift(old, picked)
        assertEquals(listOf(9 to "1000.00", 10 to "850.00"), history())

        runBlocking { repo.applyDeleteBalanceShift(picked) }
        assertEquals(before, snapshot())
        runBlocking { repo.applyRestoreBalanceShift(picked) }
        assertEquals(listOf(9 to "1000.00", 10 to "850.00"), history())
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

    @Test
    fun `a transaction whose SMS stated the balance is never rewritten by a delete, edit or restore`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 10, TransactionType.EXPENSE, "100.00", statedBalance = "900.00")
        sms(3, 11, TransactionType.EXPENSE, "50.00")
        val before = history()
        assertEquals(listOf(9 to "1000.00", 10 to "900.00", 11 to "850.00"), before)

        delete(2)
        assertEquals(before, history())
        restore(2)
        assertEquals(before, history())
        edit(2, "130.00")
        assertEquals(before, history())
    }

    @Test
    fun `deleting a back-dated card spend returns the later row's owed and limit`() {
        backDatedRoundTrip(loan = false)
    }

    @Test
    fun `deleting a back-dated loan spend returns the later row's owed and limit`() {
        backDatedRoundTrip(loan = true)
    }

    private fun backDatedRoundTrip(loan: Boolean) {
        val card = !loan
        sms(1, 9, TransactionType.CREDIT, "100.00", statedBalance = "100.00", card = card, loan = loan, limit = "10000.00")
        // The bank states available 9600 with owed 150, so the limit is 9750: it differs from the row before.
        sms(2, 11, TransactionType.CREDIT, "50.00", card = card, loan = loan, available = "9600.00")
        fun figures() = rows.filter { it.transactionId != 3L }.sortedBy { it.timestamp }.map { it.balance to it.creditLimit }
        val before = figures()
        assertEquals(listOf(BigDecimal("100.00") to BigDecimal("10000.00"), BigDecimal("150.00") to BigDecimal("9750.00")), before)

        sms(3, 10, TransactionType.CREDIT, "200.00", card = card, loan = loan, limit = "10000.00") // back-dated
        val later = { rows.first { it.transactionId == 2L }.let { it.balance to it.creditLimit } }
        assertEquals(BigDecimal("350.00") to BigDecimal("9950.00"), later())

        delete(3)
        assertEquals(before, figures())
        assertEquals(BigDecimal("9600.00"), later().second!! - later().first) // the bank's available is kept

        restore(3)
        assertEquals(BigDecimal("350.00") to BigDecimal("9950.00"), later())
    }

    @Test
    fun `an INR spend edited to USD gives the INR amount back and a later delete moves nothing`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 10, TransactionType.EXPENSE, "500.00")
        assertEquals(BigDecimal("500.00"), latest().balance)

        val inr = txn(2)
        val usd = txn(2, amount = "6.00").copy(currency = "USD")
        runBlocking { repo.reflectTransactionEdit(inr, usd) }
        assertEquals(BigDecimal("1000.00"), latest().balance)

        runBlocking { repo.applyDeleteBalanceShift(usd) }
        assertEquals(BigDecimal("1000.00"), latest().balance)
    }

    @Test
    fun `a USD spend edited to INR applies at the edit and a later delete returns to the start`() {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 10, TransactionType.EXPENSE, "10.00", currency = "USD")
        assertEquals(BigDecimal("1000.00"), latest().balance)

        val usd = txn(2)
        val inr = txn(2).copy(currency = "INR")
        runBlocking { repo.reflectTransactionEdit(usd, inr) }
        assertEquals(BigDecimal("990.00"), latest().balance)

        runBlocking { repo.applyDeleteBalanceShift(inr) }
        assertEquals(BigDecimal("1000.00"), latest().balance)
    }

    @Test
    fun `a delete walks past one page of derived rows and stops at the anchor beyond it`() {
        val start = at(0)
        sms(1, 0, TransactionType.EXPENSE, "1.00", statedBalance = "100000.00", time = start)
        for (n in 2L..151L) sms(n, 0, TransactionType.EXPENSE, "10.00", time = start.plusMinutes(n))
        sms(152, 0, TransactionType.EXPENSE, "10.00", statedBalance = "50000.00", time = start.plusMinutes(152))
        sms(153, 0, TransactionType.EXPENSE, "10.00", time = start.plusMinutes(153))
        val before = rows.sortedBy { it.timestamp }.map { it.balance }
        pages = 0

        delete(2)

        val after = rows.sortedBy { it.timestamp }.map { it.balance }
        assertEquals(before[0], after[0])
        for (i in 1..150) assertEquals(before[i] + BigDecimal("10.00"), after[i]) // own row and the 149 after it
        assertEquals(before.drop(151), after.drop(151)) // anchor and what follows it untouched
        assertEquals(2, pages) // 100 rows, then 51 ending at the anchor: not every later row at once
    }

    /**
     * A transfer SMS from ACCT to FAR at the same bank: its own row (balance stated
     * or not), then the far account's leg as SmsTransferLinker writes it.
     */
    private fun linkedTransfer(ownStated: String? = null): TransactionEntity {
        sms(1, 9, TransactionType.EXPENSE, "10.00", statedBalance = "1000.00")
        sms(2, 9, TransactionType.EXPENSE, "10.00", statedBalance = "500.00", acct = FAR)
        sms(9, 10, TransactionType.EXPENSE, "100.00", statedBalance = ownStated)
        runBlocking { repo.insertTransferLegBalance(BANK, FAR, at(10), 9, incoming = true, amount = BigDecimal("100.00")) }
        return transfer(toBank = BANK, toAcct = FAR, body = "synthetic transfer sms")
            .copy(balanceAfter = ownStated?.let(::BigDecimal))
    }

    @Test
    fun `deleting and restoring a linked SMS transfer moves both accounts back and forth`() {
        val linked = linkedTransfer()
        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(acct = FAR))
        val before = snapshot()

        runBlocking { repo.applyDeleteBalanceShift(linked) }
        assertEquals(listOf(9 to "1000.00", 10 to "1000.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "500.00"), history(acct = FAR))

        runBlocking { repo.applyRestoreBalanceShift(linked) }
        assertEquals(before, snapshot())
    }

    @Test
    fun `deleting a linked transfer whose SMS stated the balance keeps it and takes back the far leg`() {
        val linked = linkedTransfer(ownStated = "880.00")
        runBlocking { repo.applyDeleteBalanceShift(linked) }
        assertEquals(listOf(9 to "1000.00", 10 to "880.00"), history()) // the bank's figure
        assertEquals(listOf(9 to "500.00", 10 to "500.00"), history(acct = FAR))
    }

    @Test
    fun `an amount edit on a linked transfer moves both and keeps a later stated balance`() {
        val linked = linkedTransfer()
        sms(3, 11, TransactionType.EXPENSE, "10.00", statedBalance = "590.00", acct = FAR)
        sms(4, 12, TransactionType.EXPENSE, "10.00", acct = FAR)

        shift(linked, linked.copy(amount = BigDecimal("150.00")))

        assertEquals(listOf(9 to "1000.00", 10 to "850.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "650.00", 11 to "590.00", 12 to "580.00"), history(acct = FAR))
        assertEquals(4, history(acct = FAR).size) // no now-row
    }

    @Test
    fun `a linked transfer turned into an expense moves its own account once and gives the far leg back`() {
        val linked = linkedTransfer()
        shift(linked, linked.copy(transactionType = TransactionType.EXPENSE))
        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "500.00"), history(acct = FAR))
    }

    @Test
    fun `a linked transfer edited to another currency moves neither account, then or on a delete`() {
        val linked = linkedTransfer()
        val usd = linked.copy(currency = "USD")

        shift(linked, usd)
        assertEquals(listOf(9 to "1000.00", 10 to "1000.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "500.00"), history(acct = FAR))
        val edited = snapshot()
        runBlocking { repo.applyDeleteBalanceShift(usd) }
        assertEquals(edited, snapshot()) // nothing applied in USD, so nothing taken back
        runBlocking { repo.applyRestoreBalanceShift(usd) }
        assertEquals(edited, snapshot())

        shift(usd, linked) // back to INR moves both again
        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history())
        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(acct = FAR))
    }

    private fun latest() = rows.filter { it.bankName == BANK && it.accountLast4 == ACCT }.maxBy { it.timestamp }

    private companion object {
        const val BANK = "Test Bank"
        const val ACCT = "1234"
        const val FAR = "5678"
    }
}
