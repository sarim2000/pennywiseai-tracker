package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.BalanceRowAt
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * A transfer SMS between two of your accounts at one bank moves the far one too, once,
 * at the transfer's time, and only when it's an SMS account of yours in that currency.
 */
class SmsTransferLinkerTest {

    private val rows = mutableListOf<AccountBalanceEntity>()
    private val stated = mutableMapOf<Long, Boolean>() // transaction id -> its SMS stated the balance
    private val txns = mutableMapOf<Long, TransactionEntity>()
    private val ignoredAccounts = mutableSetOf<Pair<String, String>>()
    private var merges = mapOf<String, String>()
    private var nextRowId = 1L
    private var nextTxnId = 100L

    private val dao = Proxy.newProxyInstance(
        AccountBalanceDao::class.java.classLoader, arrayOf(AccountBalanceDao::class.java)
    ) { _, method, args ->
        fun account(r: AccountBalanceEntity) = r.bankName == args[0] && r.accountLast4 == args[1]
        when (method.name) {
            "insertBalance" -> {
                val row = args[0] as AccountBalanceEntity
                rows.removeAll { it.bankName == row.bankName && it.accountLast4 == row.accountLast4 && it.timestamp == row.timestamp }
                rows += row.copy(id = nextRowId++)
                nextRowId - 1
            }
            "getLatestBalance" -> rows.filter(::account).maxByOrNull { it.timestamp }
            "getOpeningRow" -> rows.firstOrNull { account(it) && it.sourceType == AccountBalanceRepository.SOURCE_OPENING }
            "countSmsSourcedBalances" -> rows.count { account(it) && it.smsSource != null }
            "fillMissingAccountType" -> {
                rows.replaceAll { if (account(it) && it.accountType == null) it.copy(accountType = args[2] as String, isCreditCard = args[3] as Boolean) else it }
                1
            }
            "existsBalanceAt" -> rows.any { account(it) && it.timestamp == args[2] }
            "getBalanceAtOrBefore" -> rows.filter { account(it) && it.timestamp <= args[2] as LocalDateTime }
                .maxByOrNull { it.timestamp }
            "getBalanceRowsAfterPage" -> {
                val frozenBefore = args[3] as LocalDateTime?
                rows.filter { account(it) && it.timestamp > args[2] as LocalDateTime }
                    .sortedBy { it.timestamp }
                    .map {
                        val derived = it.sourceType == "TRANSACTION" && (
                            (it.smsSource == null && (frozenBefore == null || it.createdAt >= frozenBefore)) ||
                                (it.smsSource != null && stated[it.transactionId] == false)
                            )
                        BalanceRowAt(it.id, it.balance, it.creditLimit, derived, it.timestamp)
                    }.take(args[4] as Int)
            }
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

    private val transactionDao = mockk<TransactionDao> {
        coEvery { getTransactionById(any()) } answers { txns[firstArg()] }
        coEvery { setTransferToSide(any(), any(), any(), any()) } answers {
            val id = firstArg<Long>()
            txns[id] = txns.getValue(id).copy(toBankName = secondArg(), toAccount = thirdArg()); 1
        }
        coEvery { setTransferFromSide(any(), any(), any(), any()) } answers {
            val id = firstArg<Long>()
            txns[id] = txns.getValue(id).copy(fromBankName = secondArg(), fromAccount = thirdArg()); 1
        }
    }
    private val ignored = mockk<IgnoredAccountsStore> {
        every { isIgnored(any(), *anyVararg()) } answers {
            val all = args.flatMap { if (it is Array<*>) it.toList() else listOf(it) }
            (all[0] to all.getOrNull(1)) in ignoredAccounts
        }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(dao, mockk(), database, mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined))
    private val linker = SmsTransferLinker(transactionDao, repo, ignored) { bank, currency, suffix ->
        merges["$bank|$currency|$suffix"] ?: suffix
    }

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun at(h: Int) = LocalDateTime.of(2026, 1, 1, h, 0)

    /** An SMS row on an account; [statedBalance] null for one whose SMS stated none. */
    private fun smsRow(
        acct: String, h: Int, balance: String, statedBalance: Boolean = true, bank: String = BANK,
        card: Boolean = false, loan: Boolean = false, limit: String? = null, currency: String = "EGP",
        profileId: Long = 1, time: LocalDateTime = at(h)
    ) {
        val id = nextTxnId++
        stated[id] = statedBalance
        rows += AccountBalanceEntity(
            id = nextRowId++, bankName = bank, accountLast4 = acct, balance = BigDecimal(balance), timestamp = time,
            transactionId = id, smsSource = "synthetic sms $id", sourceType = "TRANSACTION", isCreditCard = card,
            accountType = if (loan) AccountBalanceEntity.LOAN_TYPE else "SAVINGS",
            creditLimit = limit?.let(::BigDecimal), currency = currency, profileId = profileId,
            createdAt = LocalDateTime.of(2025, 1, 1, 0, 0)
        )
    }

    /**
     * A saved transfer SMS of [amount] whose own side is marked (out of [own] to [far],
     * or into [own] from [far] when [incoming]), with the own row its save wrote.
     */
    private fun transferSms(
        own: String = OWN, far: String = FAR, h: Int = 10, amount: String = "100.00", incoming: Boolean = false,
        statedOwn: String? = null, currency: String = "EGP", edit: TransactionEntity.() -> TransactionEntity = { this }
    ): Long {
        val id = nextTxnId++
        val txn = TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Account Transfer", category = "Transfers",
            transactionType = TransactionType.TRANSFER, dateTime = at(h), transactionHash = "h$id",
            bankName = BANK, accountNumber = own, currency = currency, smsBody = "synthetic transfer $id",
            balanceAfter = statedOwn?.let(::BigDecimal),
            fromAccount = if (incoming) far else own, fromBankName = if (incoming) null else BANK,
            toAccount = if (incoming) own else far, toBankName = if (incoming) BANK else null
        ).edit()
        txns[id] = txn
        stated[id] = statedOwn != null
        runBlocking {
            repo.insertSmsTransactionBalance(BANK, own, at(h)) { before ->
                val latest = rows.filter { it.bankName == BANK && it.accountLast4 == own }.maxBy { it.timestamp }
                latest.copy(
                    id = 0, timestamp = at(h), transactionId = id, smsSource = "synthetic transfer $id",
                    balance = BalanceCalculator.balanceAfter(
                        statedOwn?.let(::BigDecimal), latest.isLiability,
                        if (incoming) TransactionType.INCOME else TransactionType.EXPENSE,
                        BigDecimal(amount), currency, latest.currency, before
                    )
                )
            }
        }
        return id
    }

    private fun link(id: Long, rebuildStartedAt: LocalDateTime? = null) = runBlocking { linker.linkLocked(id, rebuildStartedAt) }

    private fun history(acct: String, bank: String = BANK) =
        rows.filter { it.bankName == bank && it.accountLast4 == acct }.sortedBy { it.timestamp }
            .map { it.timestamp.hour to it.balance.toPlainString() }

    private fun leg(id: Long, acct: String = FAR) = rows.single { it.accountLast4 == acct && it.transactionId == id }

    @Test
    fun `a transfer out moves your other account at the bank in by the amount, at the transfer's time`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()

        assertTrue(link(id))

        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history(OWN))
        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(FAR))
        assertEquals(BANK to FAR, txns.getValue(id).let { it.toBankName to it.toAccount })
        val leg = leg(id)
        assertNull(leg.smsSource)
        assertEquals("TRANSACTION", leg.sourceType)
    }

    @Test
    fun `money into your account takes it out of the far one`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms(incoming = true)

        assertTrue(link(id))

        assertEquals(listOf(9 to "1000.00", 10 to "1100.00"), history(OWN))
        assertEquals(listOf(9 to "500.00", 10 to "400.00"), history(FAR))
        assertEquals(BANK to FAR, txns.getValue(id).let { it.fromBankName to it.fromAccount })
    }

    @Test
    fun `paying your card at the bank lowers what's owed and keeps its limit`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "300.00", card = true, limit = "10000.00")
        val id = transferSms()

        link(id)

        assertEquals(BigDecimal("200.00") to BigDecimal("10000.00"), leg(id).let { it.balance to it.creditLimit })
    }

    @Test
    fun `paying your loan at the bank lowers what's owed`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "5000.00", loan = true)
        val id = transferSms()

        link(id)

        assertEquals(listOf(9 to "5000.00", 10 to "4900.00"), history(FAR))
    }

    @Test
    fun `a loan whose type a rebuild lost is linked as a loan once the scan puts its type back`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "5000.00", loan = true)
        val snapshot = rows.last()
        // Rebuilt from a balance-only SMS: the row came back without its type.
        rows.replaceAll { if (it.accountLast4 == FAR) it.copy(accountType = null) else it }
        val id = transferSms()

        runBlocking {
            com.pennywiseai.tracker.worker.smsscan.restoringAccountsAfterRebuild(
                repo, listOf(snapshot), emptyList(), rebuilt = false
            ) { }
            linker.linkAll(listOf(id), rebuildStartedAt = null) // as the worker does, after the restore
        }

        assertEquals(listOf(9 to "5000.00", 10 to "4900.00"), history(FAR))
    }

    @Test
    fun `a far account whose balance before the transfer is in another currency isn't moved`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00", currency = "USD") // before the account's SMS turned to EGP
        smsRow(FAR, 12, "800.00")
        val id = transferSms()

        assertFalse(link(id))

        assertEquals(listOf(9 to "500.00", 12 to "800.00"), history(FAR))
        assertNull(txns.getValue(id).toBankName)
    }

    @Test
    fun `an account with no row before the transfer moves from zero, and its later derived rows follow`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 12, "50.00", statedBalance = false)
        val id = transferSms()

        link(id)

        assertEquals(listOf(10 to "100.00", 12 to "150.00"), history(FAR))
    }

    @Test
    fun `a back-dated transfer moves the far account's later rows up to the next anchor`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        smsRow(FAR, 11, "450.00", statedBalance = false)
        rows += AccountBalanceEntity(
            id = nextRowId++, bankName = BANK, accountLast4 = FAR, balance = BigDecimal("800.00"), timestamp = at(12),
            sourceType = AccountBalanceRepository.SOURCE_MANUAL, currency = "EGP"
        ) // an "Update balance"
        smsRow(FAR, 13, "780.00", statedBalance = false)
        val id = transferSms()

        link(id)

        assertEquals(listOf(9 to "500.00", 10 to "600.00", 11 to "550.00", 12 to "800.00", 13 to "780.00"), history(FAR))
    }

    @Test
    fun `a stated own balance stays the bank's and the far account still moves`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms(statedOwn = "870.00")

        link(id)

        assertEquals(listOf(9 to "1000.00", 10 to "870.00"), history(OWN))
        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(FAR))
    }

    @Test
    fun `a far account at another bank with the same last 4 isn't moved`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00", bank = "Other Bank")
        val id = transferSms()

        assertFalse(link(id))

        assertEquals(listOf(9 to "500.00"), history(FAR, bank = "Other Bank"))
        assertNull(txns.getValue(id).toBankName)
    }

    @Test
    fun `a manual, ignored or other-currency far account isn't moved`() {
        val cases = listOf<() -> Unit>(
            {
                rows += AccountBalanceEntity(
                    id = nextRowId++, bankName = BANK, accountLast4 = FAR, balance = BigDecimal("500.00"),
                    timestamp = at(1), sourceType = AccountBalanceRepository.SOURCE_OPENING, currency = "EGP"
                )
            },
            { smsRow(FAR, 9, "500.00"); ignoredAccounts += BANK to FAR },
            { smsRow(FAR, 9, "500.00", currency = "USD") },
        )
        for ((i, setUp) in cases.withIndex()) {
            rows.clear(); ignoredAccounts.clear()
            smsRow(OWN, 9, "1000.00")
            setUp()
            val before = history(FAR)
            val id = transferSms()

            assertFalse("case $i", link(id))
            assertEquals("case $i", before, history(FAR))
        }
    }

    @Test
    fun `nothing moves for a deleted, paired, retyped or bank-named row, or one in another currency than the own account`() {
        val edits = listOf<TransactionEntity.() -> TransactionEntity>(
            { copy(isDeleted = true) },
            { copy(transferPairId = "pair") },
            { copy(transactionType = TransactionType.EXPENSE) },
            { copy(toBankName = BANK) }, // as the schema-64 migration named every older side
            { copy(smsBody = null) },
        )
        for ((i, edit) in edits.withIndex()) {
            rows.clear()
            smsRow(OWN, 9, "1000.00")
            smsRow(FAR, 9, "500.00")
            assertFalse("case $i", link(transferSms(edit = edit)))
            assertEquals("case $i", listOf(9 to "500.00"), history(FAR))
        }

        rows.clear()
        smsRow(OWN, 9, "1000.00", currency = "USD")
        smsRow(FAR, 9, "500.00")
        assertFalse(link(transferSms()))
        assertEquals(listOf(9 to "500.00"), history(FAR))
    }

    @Test
    fun `a far side that is the own account isn't moved twice`() {
        smsRow(OWN, 9, "1000.00")
        merges = mapOf("$BANK|EGP|111" to OWN)
        val id = transferSms(far = "111")

        assertFalse(link(id))
        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history(OWN))
    }

    @Test
    fun `a short mask merged into a 4-digit account is linked under the merged number`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        merges = mapOf("$BANK|EGP|222" to FAR)
        val id = transferSms(far = "222")

        assertTrue(link(id))

        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(FAR))
        assertEquals(FAR, txns.getValue(id).toAccount)
    }

    @Test
    fun `a far row at the transfer's exact time is kept and the leg goes just after it`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        smsRow(FAR, 10, "700.00")
        val id = transferSms()

        link(id)

        assertEquals(listOf(at(9), at(10), at(10).plusNanos(1_000_000)), rows.filter { it.accountLast4 == FAR }.map { it.timestamp }.sorted())
        assertEquals(BigDecimal("800.00"), leg(id).balance)
    }

    @Test
    fun `linking again changes nothing`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()
        link(id)
        val once = rows.toList()

        assertFalse(link(id))
        assertEquals(once, rows)
    }

    @Test
    fun `a leg written during a resync stays derived, unlike a delta row that survived the wipe`() {
        val rebuildStartedAt = LocalDateTime.now()
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 8, "500.00")
        // A manual transfer's delta row from before the resync: it already holds what follows.
        rows += AccountBalanceEntity(
            id = nextRowId++, bankName = BANK, accountLast4 = FAR, balance = BigDecimal("450.00"), timestamp = at(12),
            transactionId = 7, sourceType = "TRANSACTION", currency = "EGP", createdAt = rebuildStartedAt.minusDays(1)
        )
        val later = transferSms(h = 11)
        link(later, rebuildStartedAt)
        assertTrue(leg(later).createdAt >= rebuildStartedAt)

        val earlier = transferSms(h = 10)
        link(earlier, rebuildStartedAt)

        // The earlier leg moves the later one (derived) and stops at the surviving delta row.
        assertEquals(listOf(8 to "500.00", 10 to "600.00", 11 to "700.00", 12 to "450.00"), history(FAR))
    }

    @Test
    fun `a far account in another profile moves too, and keeps its profile`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00", profileId = 2)
        val id = transferSms()

        link(id)

        assertEquals(2L, leg(id).profileId)
        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history(OWN))
    }

    @Test
    fun `a scan links each row it was given, oldest id first`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val first = transferSms(h = 10)
        val second = transferSms(h = 11, amount = "50.00")
        val notGiven = transferSms(h = 12, amount = "10.00")

        runBlocking { linker.linkAll(listOf(second, first), null) }

        assertEquals(listOf(9 to "500.00", 10 to "600.00", 11 to "650.00"), history(FAR))
        assertNull(txns.getValue(notGiven).toBankName)
    }

    private companion object {
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
        const val BANK = "Banque Misr"
        const val OWN = "1111"
        const val FAR = "2222"
    }
}
