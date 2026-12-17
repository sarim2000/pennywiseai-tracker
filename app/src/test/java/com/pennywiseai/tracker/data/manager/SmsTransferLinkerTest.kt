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
import io.mockk.coVerify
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
 * at the transfer's time, and only when it's an SMS account of yours in that currency,
 * unless that account's own SMS for the same money is within 60 minutes of it, and only
 * at a bank known to text such a transfer once.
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
            "getBalancesForTransaction" -> rows.filter { it.transactionId == args[0] }
            "deleteBalanceById" -> { rows.removeAll { it.id == args[0] }; Unit }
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
        coEvery { refreshCountsAsSpending(any()) } returns Unit
        coEvery { setTransferToSide(any(), any(), any(), any()) } answers {
            val id = firstArg<Long>()
            txns[id] = txns.getValue(id).copy(toBankName = secondArg(), toAccount = thirdArg()); 1
        }
        coEvery { setTransferFromSide(any(), any(), any(), any()) } answers {
            val id = firstArg<Long>()
            txns[id] = txns.getValue(id).copy(fromBankName = secondArg(), fromAccount = thirdArg()); 1
        }
        coEvery { clearTransferSide(any(), any(), any(), any()) } answers {
            val id = firstArg<Long>()
            val (bank, acct) = secondArg<String>() to thirdArg<String>()
            txns[id] = txns.getValue(id).let {
                it.copy(
                    toBankName = if (it.toBankName == bank && it.toAccount == acct) null else it.toBankName,
                    fromBankName = if (it.fromBankName == bank && it.fromAccount == acct) null else it.fromBankName
                )
            }
            1
        }
        coEvery { getAccountRowsBetween(any(), any(), any(), any()) } answers {
            val (from, to) = thirdArg<LocalDateTime>() to arg<LocalDateTime>(3)
            txns.values.filter {
                it.bankName == firstArg() && it.accountNumber == secondArg() && !it.isDeleted &&
                    it.dateTime in from..to
            }
        }
        coEvery { hasSmsRowsOn(any(), any()) } answers {
            txns.values.any { it.bankName == firstArg() && it.accountNumber == secondArg() && !it.isDeleted && it.smsBody != null }
        }
        coEvery { getUnlinkedSmsTransfersAt(any(), any(), any()) } answers {
            val (from, to) = secondArg<LocalDateTime>() to thirdArg<LocalDateTime>()
            txns.values.filter {
                !it.isDeleted && it.transactionType == TransactionType.TRANSFER && it.transferPairId == null &&
                    it.smsBody != null && it.bankName == firstArg() && it.dateTime in from..to &&
                    (it.toBankName == null || it.fromBankName == null)
            }
        }
        coEvery { getSmsTransfersNaming(any(), any(), any(), any()) } answers {
            val (bank, acct) = firstArg<String>() to secondArg<String>()
            val (from, to) = thirdArg<LocalDateTime>() to arg<LocalDateTime>(3)
            txns.values.filter {
                !it.isDeleted && it.transactionType == TransactionType.TRANSFER && it.transferPairId == null &&
                    it.smsBody != null && it.dateTime in from..to &&
                    ((it.toBankName == bank && it.toAccount == acct) || (it.fromBankName == bank && it.fromAccount == acct))
            }
        }
    }
    private val ignored = mockk<IgnoredAccountsStore> {
        every { isIgnored(any(), *anyVararg()) } answers {
            val all = args.flatMap { if (it is Array<*>) it.toList() else listOf(it) }
            (all[0] to all.getOrNull(1)) in ignoredAccounts
        }
    }
    private val database = mockk<PennyWiseDatabase>()
    private val repo = AccountBalanceRepository(dao, mockk { coEvery { refreshAllCountsAsSpending() } returns Unit }, database, mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined))
    private fun linkerFor(banks: Set<String>) =
        SmsTransferLinker(transactionDao, repo, ignored, { bank, currency, suffix ->
            merges["$bank|$currency|$suffix"] ?: suffix
        }, banks)

    private val linker = linkerFor(setOf(BANK))

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            secondArg<suspend () -> Any?>().invoke()
        }
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 1, 1, h, m)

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
     * A saved transfer SMS of [amount] (out of [own] to [far], or into [own] from [far]
     * when [incoming]), both sides named by last 4 only as the parser saves them, with the
     * own row its save wrote.
     */
    private fun transferSms(
        own: String = OWN, far: String = FAR, h: Int = 10, m: Int = 0, amount: String = "100.00", incoming: Boolean = false,
        statedOwn: String? = null, currency: String = "EGP", edit: TransactionEntity.() -> TransactionEntity = { this }
    ): Long {
        val id = nextTxnId++
        val txn = TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Account Transfer", category = "Transfers",
            transactionType = TransactionType.TRANSFER, dateTime = at(h, m), transactionHash = "h$id",
            bankName = BANK, accountNumber = own, currency = currency, smsBody = "synthetic transfer $id",
            balanceAfter = statedOwn?.let(::BigDecimal),
            fromAccount = if (incoming) far else own, toAccount = if (incoming) own else far
        ).edit()
        txns[id] = txn
        stated[id] = statedOwn != null
        runBlocking {
            repo.insertSmsTransactionBalance(BANK, own, at(h, m)) { before ->
                val latest = rows.filter { it.bankName == BANK && it.accountLast4 == own }.maxBy { it.timestamp }
                latest.copy(
                    id = 0, timestamp = at(h, m), transactionId = id, smsSource = "synthetic transfer $id",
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

    /** Settles [id] as a save does; true when that wrote a leg for it. */
    private fun link(id: Long, rebuildStartedAt: LocalDateTime? = null): Boolean {
        val before = rows.count { it.transactionId == id }
        runBlocking { linker.settleLocked(id, rebuildStartedAt) }
        return rows.count { it.transactionId == id } > before
    }

    /**
     * The far account's own SMS for some money, with no stated balance: [type] INCOME for
     * money in, EXPENSE for money out. Saved with its balance row, not settled yet.
     */
    private fun ownSms(
        acct: String = FAR, h: Int = 10, m: Int = 0, amount: String = "100.00",
        type: TransactionType = TransactionType.INCOME
    ): Long {
        val id = nextTxnId++
        txns[id] = TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Transfer", category = "Transfers",
            transactionType = type, dateTime = at(h, m), transactionHash = "h$id",
            bankName = BANK, accountNumber = acct, currency = "EGP", smsBody = "synthetic sms $id"
        )
        stated[id] = false
        runBlocking {
            repo.insertSmsTransactionBalance(BANK, acct, at(h, m)) { before ->
                val latest = rows.filter { it.bankName == BANK && it.accountLast4 == acct }.maxBy { it.timestamp }
                latest.copy(
                    id = 0, timestamp = at(h, m), transactionId = id, smsSource = "synthetic sms $id",
                    balance = BalanceCalculator.balanceAfter(
                        null, latest.isLiability, type, BigDecimal(amount), "EGP", latest.currency, before
                    )
                )
            }
        }
        return id
    }

    private fun minutes(acct: String) =
        rows.filter { it.bankName == BANK && it.accountLast4 == acct }.sortedBy { it.timestamp }
            .map { it.timestamp.toLocalTime().toString() to it.balance.toPlainString() }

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
        // Its destination is now a Loan account: the EMI flag is recomputed (#1830).
        coVerify { transactionDao.refreshCountsAsSpending(listOf(id)) }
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
            linker.settleAll(listOf(id), rebuildStartedAt = null) // as the worker does, after the restore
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
    fun `a scan settles each row it was given, oldest id first`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val first = transferSms(h = 10)
        val second = transferSms(h = 11, amount = "50.00")
        val notGiven = transferSms(h = 12, amount = "10.00")

        runBlocking { linker.settleAll(listOf(second, first), null) }

        assertEquals(listOf(9 to "500.00", 10 to "600.00", 11 to "650.00"), history(FAR))
        assertNull(txns.getValue(notGiven).toBankName)
    }

    @Test
    fun `a scan counts the rows that failed to settle and still settles the rest`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val settles = transferSms(h = 10)
        val fails = transferSms(h = 11, amount = "50.00")
        coEvery { transactionDao.getTransactionById(fails) } throws IllegalStateException("disk I/O")

        val failed = runBlocking { linker.settleAll(listOf(fails, settles), null) }

        assertEquals(1, failed)
        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(FAR))
    }

    @Test
    fun `the far account's own SMS for the money within the hour keeps the transfer from moving it`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        ownSms(h = 10, m = 25) // the bank texted the receiving account too, as late as the list still matches it
        val id = transferSms()

        assertFalse(link(id))

        assertEquals(listOf("09:00" to "500.00", "10:25" to "600.00"), minutes(FAR)) // moved once, by its own SMS
        assertNull(txns.getValue(id).toBankName)
    }

    @Test
    fun `the far account's own SMS arriving after the link takes the leg back`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()
        assertTrue(link(id))
        val received = ownSms(h = 10, m = 6) // counted on top of the leg: 700 for a moment

        link(received)

        assertEquals(listOf("09:00" to "500.00", "10:06" to "600.00"), minutes(FAR))
        assertTrue(rows.none { it.transactionId == id && it.accountLast4 == FAR })
        assertNull(txns.getValue(id).toBankName)
        assertEquals(listOf(9 to "1000.00", 10 to "900.00"), history(OWN)) // the own account keeps its move
    }

    @Test
    fun `money out of the far account matches its own debit SMS`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        ownSms(h = 9, m = 55, type = TransactionType.EXPENSE)
        val id = transferSms(incoming = true)

        assertFalse(link(id))

        assertEquals(listOf("09:00" to "500.00", "09:55" to "400.00"), minutes(FAR))
    }

    @Test
    fun `an SMS outside the hour, for another amount, or the other way doesn't stop the link`() {
        val others = listOf<() -> Unit>(
            { ownSms(h = 11, m = 1) },
            { ownSms(h = 8, m = 59) },
            { ownSms(amount = "100.01") },
            { ownSms(type = TransactionType.EXPENSE) },
        )
        for ((i, other) in others.withIndex()) {
            rows.clear(); txns.clear()
            smsRow(OWN, 9, "1000.00")
            smsRow(FAR, 9, "500.00")
            other()
            val id = transferSms()

            assertTrue("case $i", link(id))
            assertEquals("case $i", BANK to FAR, txns.getValue(id).let { it.toBankName to it.toAccount })
        }
    }

    @Test
    fun `an SMS for another account at the bank leaves the leg alone`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        smsRow("3333", 9, "50.00")
        val id = transferSms()
        link(id)

        link(ownSms(acct = "3333", m = 2))

        assertEquals(listOf(9 to "500.00", 10 to "600.00"), history(FAR))
        assertEquals(BANK, txns.getValue(id).toBankName)
    }

    @Test
    fun `a scan that saved the far account's own SMS too moves it once, whichever came first`() {
        for (smsFirst in listOf(true, false)) {
            rows.clear(); txns.clear()
            smsRow(OWN, 9, "1000.00")
            smsRow(FAR, 9, "500.00")
            val ids = if (smsFirst) listOf(ownSms(m = 1), transferSms()) else listOf(transferSms(), ownSms(m = 1))

            runBlocking { linker.settleAll(ids, null) }

            assertEquals("sms first: $smsFirst", listOf("09:00" to "500.00", "10:01" to "600.00"), minutes(FAR))
        }
    }

    @Test
    fun `the far account's transfer out for the same money isn't its record of money in`() {
        for (outFirst in listOf(true, false)) {
            rows.clear(); txns.clear()
            smsRow(OWN, 9, "1000.00")
            smsRow(FAR, 9, "500.00")
            smsRow("3333", 9, "50.00")
            val ids = if (outFirst) listOf(transferSms(own = FAR, far = "3333", m = 4), transferSms())
            else listOf(transferSms(), transferSms(own = FAR, far = "3333", m = 4))
            val into = ids.single { txns.getValue(it).accountNumber == OWN }

            ids.forEach { link(it) }

            assertEquals("out first: $outFirst", BANK to FAR, txns.getValue(into).let { it.toBankName to it.toAccount })
            assertEquals("out first: $outFirst", "500.00", minutes(FAR).last().second) // +100 in, -100 out
        }
    }

    @Test
    fun `one receiving SMS stands for one of two transfers of the same amount, whatever the order`() {
        val orders = listOf("T1 T2 S", "T1 S T2", "S T1 T2", "scan S T1 T2", "scan T1 T2 S")
        for (order in orders) {
            rows.clear(); txns.clear()
            smsRow(OWN, 9, "1000.00")
            smsRow(FAR, 9, "500.00")
            val saved = mutableMapOf<String, Long>()
            fun save(name: String) = when (name) {
                "T1" -> transferSms(m = 0)
                "T2" -> transferSms(m = 2)
                else -> ownSms(m = 1)
            }.also { saved[name] = it }
            val steps = order.removePrefix("scan ").split(" ")
            if (order.startsWith("scan")) {
                steps.forEach(::save)
                runBlocking { linker.settleAll(saved.values, null) }
            } else {
                steps.forEach { link(save(it)) }
            }

            // 500 + 100 from the SMS + 100 from the one transfer it doesn't stand for.
            assertEquals(order, "700.00", minutes(FAR).last().second)
            assertEquals(order, 1, listOf("T1", "T2").count { txns.getValue(saved.getValue(it)).toBankName == BANK })
            assertEquals(listOf(9 to "1000.00", 10 to "900.00", 10 to "800.00"), history(OWN))
        }
    }

    @Test
    fun `each receiving SMS pairs with the transfer it is near, when their windows overlap`() {
        // Transfers at 10:00 and 11:48, SMS at 09:06 and 10:54: two pairs, so no leg at all.
        val saves = mapOf<String, () -> Long>(
            "T1" to { transferSms(m = 0) }, "T2" to { transferSms(h = 11, m = 48) },
            "S1" to { ownSms(h = 9, m = 6) }, "S2" to { ownSms(m = 54) },
        )
        val orders = listOf("T1 T2 S1 S2", "S1 S2 T1 T2", "T2 S2 T1 S1", "S2 T1 S1 T2")
        for (order in orders) {
            for (scan in listOf(false, true)) {
                rows.clear(); txns.clear()
                smsRow(OWN, 9, "1000.00")
                smsRow(FAR, 9, "500.00")
                val ids = order.split(" ").map { name -> saves.getValue(name)().also { if (!scan) link(it) } }
                if (scan) runBlocking { linker.settleAll(ids, null) }

                assertEquals("$order scan=$scan", "700.00", minutes(FAR).last().second)
                assertTrue("$order scan=$scan", txns.values.none { it.toBankName == BANK })
            }
        }
    }

    @Test
    fun `a transfer that can't move the far account doesn't take up its SMS`() {
        smsRow(OWN, 9, "1000.00")
        smsRow("4444", 9, "300.00", currency = "USD")
        smsRow(FAR, 9, "500.00")
        val stuck = transferSms(own = "4444") // EGP out of a USD account: never linked
        link(stuck)
        link(ownSms(m = 1))
        val moved = transferSms(m = 2)

        assertFalse(link(moved))

        assertEquals("600.00", minutes(FAR).last().second) // the SMS stands for the transfer that could move it
        assertNull(txns.getValue(moved).toBankName)
    }

    @Test
    fun `a transfer whose leg would add to a balance in another currency doesn't take up the SMS`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00", currency = "USD")
        smsRow(FAR, 10, "800.00", time = at(10, 1)) // EGP from 10:01
        listOf(transferSms(m = 0), transferSms(m = 2), ownSms(m = 3)).forEach { link(it) }

        assertEquals("900.00", minutes(FAR).last().second) // the SMS stands for the 10:02 transfer
        assertTrue(txns.values.none { it.toBankName == BANK })
    }

    @Test
    fun `two receiving SMS take back both legs of two transfers of the same amount`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val transfers = listOf(0, 2).map { m -> transferSms(m = m).also { assertTrue(link(it)) } }

        link(ownSms(m = 1))
        link(ownSms(m = 3))

        assertEquals("700.00", minutes(FAR).last().second)
        assertTrue(transfers.all { id -> rows.none { it.transactionId == id && it.accountLast4 == FAR } })
        assertTrue(transfers.all { txns.getValue(it).toBankName == null })
    }

    @Test
    fun `a bank not known to text such a transfer once never moves the far account`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()

        runBlocking { linkerFor(SmsTransferLinker.ONE_SMS_BANKS).settleLocked(id) }

        assertEquals(listOf(9 to "500.00"), history(FAR))
        assertNull(txns.getValue(id).toBankName)
    }

    @Test
    fun `an SMS at a bank not on the list runs no matching query`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val transfer = transferSms()
        val income = ownSms()

        runBlocking {
            val offList = linkerFor(emptySet())
            offList.settleLocked(transfer)
            offList.settleLocked(income)
            offList.settleChanged(listOf(transfer, income))
        }

        coVerify(exactly = 0) {
            transactionDao.getAccountRowsBetween(any(), any(), any(), any())
            transactionDao.getUnlinkedSmsTransfersAt(any(), any(), any())
            transactionDao.getSmsTransfersNaming(any(), any(), any(), any())
        }
        assertFalse(SmsTransferLinker.linksAt(BANK)) // so the scan queues none of them either
        assertTrue(SmsTransferLinker.linksAt("Banque Misr"))
    }

    @Test
    fun `a card or loan kept by hand isn't moved, as no SMS ever wrote its figure`() {
        for (loan in listOf(false, true)) {
            rows.clear(); txns.clear()
            smsRow(OWN, 9, "1000.00")
            rows += AccountBalanceEntity(
                id = nextRowId++, bankName = BANK, accountLast4 = FAR, balance = BigDecimal("2000.00"),
                timestamp = at(1), sourceType = AccountBalanceRepository.SOURCE_MANUAL, currency = "EGP",
                isCreditCard = !loan, accountType = if (loan) AccountBalanceEntity.LOAN_TYPE else null
            )
            val id = transferSms()

            assertFalse("loan=$loan", link(id))
            assertEquals("loan=$loan", listOf(1 to "2000.00"), history(FAR))
        }
    }

    @Test
    fun `an SMS filed under the account that didn't move it doesn't stand for the transfer`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        // A card SMS keeping digits that match FAR while its money moved another account.
        val card = ownSms(m = 5)
        rows.removeAll { it.transactionId == card }

        assertTrue(link(transferSms()))
        assertEquals("600.00", minutes(FAR).last().second)
    }

    @Test
    fun `deleting the SMS a transfer was paired with moves the far account by the transfer`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()
        val received = ownSms(m = 5)
        link(id); link(received)
        assertNull(txns.getValue(id).toBankName)

        txns[received] = txns.getValue(received).copy(isDeleted = true)
        runBlocking { linker.settleChanged(listOf(received)) }
        assertEquals(BANK, txns.getValue(id).toBankName)
        assertTrue(rows.any { it.transactionId == id && it.accountLast4 == FAR })

        txns[received] = txns.getValue(received).copy(isDeleted = false)
        runBlocking { linker.settleChanged(listOf(received)) }
        assertNull(txns.getValue(id).toBankName)
        assertTrue(rows.none { it.transactionId == id && it.accountLast4 == FAR })
    }

    @Test
    fun `restoring a linked transfer whose receiving SMS came while it was deleted gives the leg back`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()
        assertTrue(link(id))
        txns[id] = txns.getValue(id).copy(isDeleted = true)
        link(ownSms(m = 5)) // nothing to pair with while the transfer is deleted

        txns[id] = txns.getValue(id).copy(isDeleted = false)
        runBlocking { linker.settleChanged(listOf(id)) }

        assertTrue(rows.none { it.transactionId == id && it.accountLast4 == FAR })
        assertNull(txns.getValue(id).toBankName)
    }

    @Test
    fun `an SMS stamped at a leg's exact time goes after it instead of replacing it`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        val id = transferSms()
        assertTrue(link(id))

        ownSms(m = 0, amount = "50.00") // another credit, at the transfer's exact time

        assertTrue(rows.any { it.transactionId == id && it.accountLast4 == FAR })
        assertEquals("650.00", minutes(FAR).last().second)
    }

    @Test
    fun `an SMS card whose replay left no SMS text on its rows is still moved`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "800.00", card = true)
        rows.replaceAll { if (it.accountLast4 == FAR) it.copy(smsSource = null) else it }
        txns[nextTxnId] = TransactionEntity(
            id = nextTxnId++, amount = BigDecimal("10.00"), merchantName = "Shop", category = "Shopping",
            transactionType = TransactionType.EXPENSE, dateTime = at(8), transactionHash = "card",
            bankName = BANK, accountNumber = FAR, currency = "EGP", smsBody = "synthetic card sms"
        )

        assertTrue(link(transferSms()))
        assertEquals("700.00", minutes(FAR).last().second) // a payment lowers what's owed
    }

    @Test
    fun `an SMS after two legs at back-to-back milliseconds goes after both and builds on the last`() {
        smsRow(OWN, 9, "1000.00")
        smsRow(FAR, 9, "500.00")
        assertTrue(link(transferSms()))
        assertTrue(link(transferSms(amount = "100.01"))) // its leg goes a millisecond after the first

        ownSms(m = 0, amount = "50.00")

        assertEquals(
            listOf("09:00" to "500.00", "10:00" to "600.00", "10:00:00.001" to "700.01", "10:00:00.002" to "750.01"),
            minutes(FAR)
        )
    }

    private companion object {
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
        const val BANK = "Zqt Bank"
        const val OWN = "1111"
        const val FAR = "2222"
    }
}
