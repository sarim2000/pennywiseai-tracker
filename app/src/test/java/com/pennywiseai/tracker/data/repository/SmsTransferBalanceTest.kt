package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.BalanceRowAt
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.ledgerType
import com.pennywiseai.tracker.data.mapper.toEntity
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

/**
 * #1688: an SMS transfer that names its own account as a leg moves that account's
 * balance when it is booked, and a delete, an edit or a rescan of it stays in step.
 * [book] builds the row exactly as both SMS writers do (SmsTransactionProcessor and
 * ScanTransactionWriter): BalanceCalculator.balanceAfter by BalanceCalculator.ownLegType.
 */
class SmsTransferBalanceTest {
    private val t0 = LocalDateTime.of(2026, 1, 1, 12, 0)
    private val rows = mutableListOf<AccountBalanceEntity>()
    private val txns = mutableMapOf<Long, TransactionEntity>()
    private var nextId = 1L

    /** A null [bank] matches any bank, as a last-4 lookup does. */
    private fun forAccount(acct: String, bank: String? = BANK) =
        rows.filter { (bank == null || it.bankName == bank) && it.accountLast4 == acct }
    private fun latest(acct: String, bank: String? = BANK) =
        forAccount(acct, bank).maxWithOrNull(compareBy({ it.timestamp }, { it.id }))
    private fun derived(row: AccountBalanceEntity) =
        row.sourceType == "TRANSACTION" && (row.smsSource == null || txns[row.transactionId]?.balanceAfter == null)

    private val balanceDao = mockk<AccountBalanceDao>(relaxed = true) {
        coEvery { insertBalance(any()) } answers {
            val row = firstArg<AccountBalanceEntity>().copy(id = nextId++)
            rows.add(row)
            row.id
        }
        coEvery { getLatestBalance(any(), any()) } answers { latest(secondArg(), firstArg()) }
        coEvery { getLatestBalanceByLast4(any()) } answers { latest(firstArg(), bank = null) }
        coEvery { getBalanceAtOrBefore(any(), any(), any()) } answers {
            forAccount(secondArg(), firstArg()).filter { it.timestamp <= thirdArg<LocalDateTime>() }
                .maxWithOrNull(compareBy({ it.timestamp }, { it.id }))
        }
        coEvery { getBalanceRowsAfterPage(any(), any(), any(), any(), any()) } answers {
            forAccount(secondArg(), firstArg()).filter { it.timestamp > thirdArg<LocalDateTime>() }.sortedBy { it.timestamp }
                .map { BalanceRowAt(it.id, it.balance, it.creditLimit, derived(it), it.timestamp) }
        }
        coEvery { getOwnBalanceRow(any(), any(), any()) } answers {
            forAccount(secondArg(), firstArg()).filter { it.transactionId == thirdArg<Long>() }.minByOrNull { it.timestamp }
        }
        coEvery { getOwnBalanceRowViaDebitCard(any(), any(), any()) } returns null // no cards here
        coEvery { getBalancesForTransaction(any()) } answers { rows.filter { it.transactionId == firstArg<Long>() } }
        coEvery { deleteBalanceById(any()) } answers { rows.removeAll { it.id == firstArg<Long>() } }
        coEvery { updateBalanceById(any(), any()) } answers { update(firstArg(), secondArg()) }
        coEvery { updateBalanceAndLimitById(any(), any(), any()) } answers { update(firstArg(), secondArg()) }
        coEvery { getOpeningRow(any(), any()) } returns null
        coEvery { countSmsSourcedBalances(any(), any()) } returns 1
    }

    private fun update(id: Long, balance: BigDecimal) {
        val i = rows.indexOfFirst { it.id == id }
        rows[i] = rows[i].copy(balance = balance)
    }

    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(
        balanceDao, mockk<TransactionDao>(relaxed = true), database, mockk(relaxed = true),
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
    )

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun opening(
        balance: String,
        card: Boolean = false,
        bank: String = BANK,
        at: LocalDateTime = t0,
        acct: String = A,
        currency: String = "INR"
    ) {
        rows += AccountBalanceEntity(
            id = nextId++, bankName = bank, accountLast4 = acct, balance = BigDecimal(balance),
            timestamp = at, sourceType = null, isCreditCard = card, currency = currency
        )
    }

    private fun txn(
        id: Long,
        amount: String,
        type: TransactionType = TransactionType.TRANSFER,
        from: String? = A,
        to: String? = UNTRACKED
    ) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = "Synthetic", category = "Others",
        transactionType = type, dateTime = t0.plusMinutes(id), transactionHash = "h$id",
        bankName = BANK, accountNumber = A, fromAccount = from, toAccount = to
    ).also { txns[id] = it }

    /** What both SMS writers do for an SMS that states no balance. */
    private fun book(t: TransactionEntity) = runBlocking {
        repo.insertSmsTransactionBalance(BANK, A, t.dateTime) { before ->
            val card = latest(A)!!.isCreditCard
            AccountBalanceEntity(
                bankName = BANK, accountLast4 = A, timestamp = t.dateTime, transactionId = t.id,
                isCreditCard = card, smsSource = "sms", sourceType = "TRANSACTION",
                balance = BalanceCalculator.balanceAfter(
                    explicitBalance = null,
                    isCreditCard = card,
                    transactionType = BalanceCalculator.ownLegType(t.transactionType, t, BANK, A),
                    transactionAmount = t.amount,
                    transactionCurrency = t.currency,
                    accountCurrency = t.currency,
                    currentBalance = before
                )
            )
        }
    }

    private fun assertBalance(expected: String) =
        assertEquals(0, BigDecimal(expected).compareTo(latest(A)!!.balance))

    @Test
    fun `an SMS transfer to an untracked account lowers the source balance`() {
        opening("5000")
        book(txn(1, "500"))
        assertBalance("4500")
    }

    @Test
    fun `deleting it gives the money back`() = runBlocking {
        opening("5000")
        val t = txn(1, "500")
        book(t)
        repo.applyDeleteBalanceShift(t)
        assertBalance("5000")
    }

    @Test
    fun `deleting it also moves a later derived row`() = runBlocking {
        opening("5000")
        val t = txn(1, "500")
        book(t)
        book(txn(2, "100", type = TransactionType.EXPENSE, from = null, to = null))
        assertBalance("4400")
        repo.applyDeleteBalanceShift(t)
        assertBalance("4900")
    }

    @Test
    fun `editing its amount shifts the balance by the difference`() = runBlocking {
        opening("5000")
        val t = txn(1, "500")
        book(t)
        repo.applyTransactionBalanceShift(t, t.copy(amount = BigDecimal("700")))
        assertBalance("4300")
    }

    @Test
    fun `turning it into an expense keeps the balance`() = runBlocking {
        opening("5000")
        val t = txn(1, "500")
        book(t)
        repo.applyTransactionBalanceShift(t, t.copy(transactionType = TransactionType.EXPENSE))
        assertBalance("4500")
    }

    @Test
    fun `a rescan that books it again does not count it twice`() = runBlocking {
        opening("5000")
        val t = txn(1, "500")
        book(t)
        repo.removeSmsTransactionBalances(t.id)
        book(t)
        assertBalance("4500")
    }

    @Test
    fun `an SMS transfer into the account raises it`() = runBlocking {
        opening("5000")
        val t = txn(1, "500", from = UNTRACKED, to = A)
        book(t)
        assertBalance("5500")
        repo.applyDeleteBalanceShift(t)
        assertBalance("5000")
    }

    @Test
    fun `a transfer out of a card raises what it owes, and a delete takes it back`() = runBlocking {
        opening("1000", card = true)
        val t = txn(1, "500")
        book(t)
        assertBalance("1500")
        repo.applyDeleteBalanceShift(t)
        assertBalance("1000")
    }

    @Test
    fun `a transfer that names no leg leaves the balance, and so does its delete`() = runBlocking {
        opening("5000")
        val t = txn(1, "500", from = null, to = null)
        book(t)
        assertBalance("5000")
        repo.applyDeleteBalanceShift(t)
        assertBalance("5000")
    }

    @Test
    fun `an SMS transfer to another bank's account with the same last 4 lowers the source, and a delete gives it back`() = runBlocking {
        opening("5000")
        opening("3000", bank = OTHER_BANK, at = t0.plusDays(1)) // newer, so a last-4 lookup finds it first
        // #1742: the mapper names the SMS's own side with its bank; the far side has none.
        val t = txn(1, "500", from = A, to = A).copy(fromBankName = BANK, ownLegStamped = true).also { txns[it.id] = it }
        book(t)
        assertBalance("4500")
        repo.applyDeleteBalanceShift(t)
        assertBalance("5000")
        assertEquals(listOf("3000"), forAccount(A, OTHER_BANK).map { it.balance.toPlainString() })
    }

    @Test
    fun `a same-digits row an earlier build saved with a rule-stamped source still deletes back to where it was`() = runBlocking {
        opening("5000")
        // A TRANSFER_FROM_ACCOUNT rule named the source with its bank; the mapper stamped nothing.
        val t = txn(1, "500", from = A, to = A).copy(fromBankName = BANK).also { txns[it.id] = it }
        book(t)
        assertBalance("5000") // both sides named the account, so it never moved
        repo.applyDeleteBalanceShift(t)
        assertBalance("5000")
    }

    /** The row [toEntity] saves for a Bank ••A "to ••A" transfer SMS: source banked, destination not (#1742). */
    private fun sameDigitsSms(id: Long, amount: String): TransactionEntity {
        val at = t0.plusMinutes(id)
        return com.pennywiseai.parser.core.ParsedTransaction(
            amount = BigDecimal(amount), type = com.pennywiseai.parser.core.TransactionType.TRANSFER,
            merchant = null, reference = null, accountLast4 = A, balance = null, smsBody = "synthetic transfer sms",
            sender = "TEST", timestamp = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
            bankName = BANK, fromAccount = A, toAccount = A
        ).toEntity().copy(id = id).also { txns[id] = it }
    }

    /**
     * A rename or merge of BANK ••A onto [bank] ••[acct], as updateAccountBankName and the
     * merge leave it: balance rows and the row move, the banked source side is retargeted
     * (RETARGET_TRANSFER_LEG_REFS_SQL, see RetargetTransferLegRefsSqlTest), the bankless
     * destination, another account with the same digits, stays.
     */
    private fun moveAccount(t: TransactionEntity, bank: String, acct: String): TransactionEntity {
        rows.replaceAll { if (it.bankName == BANK && it.accountLast4 == A) it.copy(bankName = bank, accountLast4 = acct) else it }
        return t.copy(bankName = bank, accountNumber = acct, fromBankName = bank, fromAccount = acct).also { txns[it.id] = it }
    }

    @Test
    fun `a same-digits SMS transfer booked from the mapper's row, then deleted, restores the source exactly`() = runBlocking {
        opening("5000")
        val t = sameDigitsSms(1, "500")
        book(t)
        assertBalance("4500")
        repo.applyTransactionBalanceShift(t, t.copy(amount = BigDecimal("600")))
        assertBalance("4400")
        repo.applyDeleteBalanceShift(t.copy(amount = BigDecimal("600")))
        assertBalance("5000")
    }

    @Test
    fun `a same-digits SMS transfer still reverts exactly after its account is renamed`() = runBlocking {
        opening("5000")
        val t = sameDigitsSms(1, "500")
        book(t)
        val renamed = moveAccount(t, RENAMED, A)
        val edited = renamed.copy(amount = BigDecimal("600"))
        repo.applyTransactionBalanceShift(renamed, edited)
        assertEquals(0, BigDecimal("4400").compareTo(latest(A, RENAMED)!!.balance))
        repo.applyDeleteBalanceShift(edited)
        assertEquals(0, BigDecimal("5000").compareTo(latest(A, RENAMED)!!.balance))
    }

    @Test
    fun `a same-digits SMS transfer still reverts exactly after its account is merged into another`() = runBlocking {
        opening("5000")
        val t = sameDigitsSms(1, "500")
        book(t)
        val merged = moveAccount(t, RENAMED, B)
        val edited = merged.copy(amount = BigDecimal("600"))
        repo.applyTransactionBalanceShift(merged, edited)
        assertEquals(0, BigDecimal("4400").compareTo(latest(B, RENAMED)!!.balance))
        repo.applyDeleteBalanceShift(edited)
        assertEquals(0, BigDecimal("5000").compareTo(latest(B, RENAMED)!!.balance))
    }

    @Test
    fun `another bank's account with the same last 4 is never touched`() = runBlocking {
        opening("5000")
        opening("3000", bank = OTHER_BANK, at = t0.plusDays(1)) // newer, so a last-4 lookup finds it first
        val t = txn(1, "500")
        book(t)
        assertBalance("4500")
        val edited = t.copy(amount = BigDecimal("700"))
        repo.applyTransactionBalanceShift(t, edited)
        assertBalance("4300")
        repo.applyDeleteBalanceShift(edited)
        assertBalance("5000")
        assertEquals(listOf("3000"), forAccount(A, OTHER_BANK).map { it.balance.toPlainString() })
    }

    @Test
    fun `editing an SMS transfer leaves the other tracked account to its own SMS`() = runBlocking {
        opening("5000")
        opening("3000", acct = B)
        val t = txn(1, "500", to = B)
        book(t)
        val edited = t.copy(amount = BigDecimal("700"))
        repo.applyTransactionBalanceShift(t, edited)
        assertBalance("4300")
        assertEquals(listOf("3000"), forAccount(B).map { it.balance.toPlainString() })
        repo.applyDeleteBalanceShift(edited)
        assertBalance("5000")
        assertEquals(listOf("3000"), forAccount(B).map { it.balance.toPlainString() })
    }

    @Test
    fun `editing a transfer that moved both accounts still moves both`() = runBlocking {
        opening("5000")
        opening("3000", acct = B)
        val t = txn(1, "500", to = B)
        book(t)
        // The destination's row as a manual transfer writes it.
        rows += latest(B)!!.copy(id = nextId++, balance = BigDecimal("3500"), timestamp = t.dateTime, transactionId = t.id, sourceType = "TRANSACTION")
        repo.applyTransactionBalanceShift(t, t.copy(amount = BigDecimal("700")))
        assertBalance("4300")
        assertEquals(0, BigDecimal("3700").compareTo(latest(B)!!.balance))
    }

    @Test
    fun `moving a transfer's destination still books the new account`() = runBlocking {
        opening("5000")
        opening("3000", acct = B)
        val t = txn(1, "500")
        book(t)
        repo.applyTransactionBalanceShift(t, t.copy(toAccount = B))
        assertBalance("4500")
        assertEquals(0, BigDecimal("3500").compareTo(latest(B)!!.balance))
    }

    @Test
    fun `moving a transfer to another bank's account books the source there and leaves the destination`() = runBlocking {
        opening("5000")
        opening("8000", bank = OTHER_BANK)
        opening("3000", acct = B)
        val t = txn(1, "500", to = B)
        book(t)
        repo.applyTransactionBalanceShift(t, t.copy(bankName = OTHER_BANK))
        assertBalance("5000")
        assertEquals(0, BigDecimal("7500").compareTo(latest(A, OTHER_BANK)!!.balance))
        assertEquals(0, BigDecimal("3000").compareTo(latest(B)!!.balance))
    }

    @Test
    fun `an SMS transfer side that names no bank never moves another bank's account with that last 4`() = runBlocking {
        opening("5000")
        opening("3000", bank = OTHER_BANK, acct = B)
        val t = txn(1, "500").copy(smsBody = "synthetic transfer sms")
        txns[t.id] = t
        book(t)
        // The side now names B but no bank: only another bank has a B.
        val edited = t.copy(toAccount = B)
        repo.applyTransactionBalanceShift(t, edited)
        assertBalance("4500")
        assertEquals(listOf("3000"), forAccount(B, OTHER_BANK).map { it.balance.toPlainString() })
        val bigger = edited.copy(amount = BigDecimal("700"))
        repo.applyTransactionBalanceShift(edited, bigger)
        assertBalance("4300")
        assertEquals(listOf("3000"), forAccount(B, OTHER_BANK).map { it.balance.toPlainString() })
        repo.applyDeleteBalanceShift(bigger)
        assertBalance("5000")
        repo.applyRestoreBalanceShift(bigger)
        assertBalance("4300")
        assertEquals(listOf("3000"), forAccount(B, OTHER_BANK).map { it.balance.toPlainString() })
    }

    @Test
    fun `a row an earlier build wrote on a bankless side's last-4 match is still taken back`() = runBlocking {
        opening("5000")
        opening("3000", bank = OTHER_BANK, acct = B)
        val t = txn(1, "500", to = B).copy(smsBody = "synthetic transfer sms")
        txns[t.id] = t
        book(t)
        rows += latest(B, OTHER_BANK)!!.copy(
            id = nextId++, balance = BigDecimal("3500"), timestamp = t.dateTime.plusMinutes(1),
            transactionId = t.id, sourceType = "TRANSACTION"
        )
        repo.applyDeleteBalanceShift(t)
        assertBalance("5000")
        assertEquals(0, BigDecimal("3000").compareTo(latest(B, OTHER_BANK)!!.balance))
    }

    @Test
    fun `an SMS expense turned into a transfer to a bankless last 4 leaves another bank's account`() = runBlocking {
        opening("5000")
        opening("3000", bank = OTHER_BANK, acct = B)
        val t = txn(1, "500", type = TransactionType.EXPENSE, from = null, to = null).copy(smsBody = "synthetic sms")
        txns[t.id] = t
        book(t)
        repo.applyTransactionBalanceShift(t, t.copy(transactionType = TransactionType.TRANSFER, fromAccount = A, toAccount = B))
        assertBalance("4500")
        assertEquals(listOf("3000"), forAccount(B, OTHER_BANK).map { it.balance.toPlainString() })
    }

    @Test
    fun `moving a transfer side onto an account in another currency writes no row, and a delete leaves it`() = runBlocking {
        opening("5000")
        opening("300", acct = B, currency = "USD")
        val t = txn(1, "500")
        book(t)
        val edited = t.copy(toAccount = B, toBankName = BANK)
        repo.applyTransactionBalanceShift(t, edited)
        assertBalance("4500")
        assertEquals(listOf("300"), forAccount(B).map { it.balance.toPlainString() })
        repo.applyDeleteBalanceShift(edited)
        assertBalance("5000")
        assertEquals(listOf("300"), forAccount(B).map { it.balance.toPlainString() })
    }

    @Test
    fun `moving a transfer side onto an account in its own currency still writes the row`() = runBlocking {
        opening("5000")
        opening("3000", acct = B)
        val t = txn(1, "500")
        book(t)
        val edited = t.copy(toAccount = B, toBankName = BANK)
        repo.applyTransactionBalanceShift(t, edited)
        assertEquals(0, BigDecimal("3500").compareTo(latest(B)!!.balance))
        repo.applyDeleteBalanceShift(edited)
        assertBalance("5000")
        assertEquals(0, BigDecimal("3000").compareTo(latest(B)!!.balance))
    }

    @Test
    fun `a move onto an SMS account whose rows keep the INR default is judged by its bank's currency`() = runBlocking {
        opening("5000")
        // A UAE bank's account whose rows still carry the legacy INR default: its currency is AED.
        opening("3000", bank = UAE_BANK, acct = B)
        val t = txn(1, "500").copy(currency = "AED")
        txns[t.id] = t
        book(t)
        repo.applyTransactionBalanceShift(t, t.copy(toAccount = B, toBankName = UAE_BANK))
        assertEquals(0, BigDecimal("3500").compareTo(latest(B, UAE_BANK)!!.balance))
    }

    @Test
    fun `a marked pair's leg moves its account as its ledger type`() {
        val source = txn(1, "500", to = B).copy(transferPairId = "pair")
        val destination = source.copy(id = 2, accountNumber = B)
        assertEquals(source.ledgerType(), BalanceCalculator.ownLegType(source.transactionType, source, BANK, A))
        assertEquals(destination.ledgerType(), BalanceCalculator.ownLegType(destination.transactionType, destination, BANK, B))
    }

    private companion object {
        const val BANK = "Test Bank"
        const val A = "1111"
        const val B = "2222"
        const val UNTRACKED = "9999"
        const val OTHER_BANK = "Other Bank"
        const val RENAMED = "Renamed Bank"
        const val UAE_BANK = "Liv Bank"
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
    }
}
