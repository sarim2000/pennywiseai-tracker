package com.pennywiseai.tracker.worker.smsscan

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.tracker.core.TimeConstants
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.manager.SmsScanParamsCalculator
import com.pennywiseai.tracker.data.manager.SmsScanParamsInput
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.unmockkStatic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger
import com.pennywiseai.parser.core.TransactionType as ParsedType

class SmsScanPipelineTest {

    private lateinit var h: ScanHarness

    @Before
    fun setUp() {
        h = ScanHarness()
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    /** Real dispatchers run the stages, so a deadlock has to fail instead of hanging the build. */
    private fun scanTest(block: suspend CoroutineScope.() -> Unit): Unit = runBlocking {
        withTimeout(60_000L) { block() }
    }

    private fun List<TransactionEntity>.hashes() = map { it.transactionHash }.toSet()

    @Test
    fun `the same SMS twice in one scan books one transaction`() = scanTest {
        val sms = hdfcDebit(1)

        val stats = h.scan(listOf(sms, sms.copy(id = 2L)))

        assertEquals(1, h.store.all.size)
        assertEquals(2, stats.processed.get())
        assertEquals(2, stats.parsed.get())
        assertEquals(1, stats.saved.get())
    }

    @Test
    fun `a payment already booked from the bank's email isn't booked again by a scan`() = scanTest {
        h.scan(listOf(hdfcDebit(1)))
        // As the email booked it: another sender, its own wording, some minutes later.
        h.store.updateAll { it.copy(smsSender = "HDFC EMAIL", smsBody = "email", transactionHash = "email", dateTime = it.dateTime.plusMinutes(40)) }

        val stats = h.scan(listOf(hdfcDebit(1)))

        assertEquals(0, stats.saved.get())
        assertEquals(1, h.store.all.size)
    }

    /** A debit-style card spend stating an available balance, as some banks send for a card marked Credit. */
    private fun cardSpendStatingAvailable(type: ParsedType = ParsedType.EXPENSE): Pair<ScannedSms, ParsedTransaction> {
        val sms = scannedSms("AD-ZQTBNK-S", "Rs 600.00 debited from card XX4321. Available Balance Rs 8,900.00")
        return sms to ParsedTransaction(
            amount = BigDecimal("600"), type = type, merchant = "Juice Bar", reference = null,
            accountLast4 = "4321", balance = BigDecimal("8900"), smsBody = sms.body, sender = sms.sender,
            timestamp = sms.timestamp, bankName = "Zqt Bank", currency = "INR", isFromCard = true,
        )
    }

    private fun markCardCredit(owed: BigDecimal?) {
        coEvery { h.cards.getCard("Zqt Bank", "4321") } returns
            CardEntity(cardLast4 = "4321", cardType = CardType.CREDIT, bankName = "Zqt Bank")
        coEvery { h.balances.getLatestBalance("Zqt Bank", "4321") } returns owed?.let {
            AccountBalanceEntity(
                bankName = "Zqt Bank", accountLast4 = "4321", balance = it, timestamp = LocalDateTime.of(2025, 1, 1, 9, 0),
                currency = "INR", isCreditCard = true, accountType = "CREDIT",
            )
        }
        coEvery { h.balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } answers {
            arg<(BigDecimal?) -> AccountBalanceEntity>(4).invoke(owed).also { h.builtBalances += it }
        }
    }

    @Test
    fun `a first-seen credit-card refund opens a credit card and keeps the card's last balance`() = scanTest {
        val sms = scannedSms("AD-ZQTBNK-S", "Refund initiated: Amt: Rs.50.00 on Zqt Bank Credit Card 4321.")
        val parsed = ParsedTransaction(
            amount = BigDecimal("50"), type = ParsedType.INCOME, merchant = "Refund", reference = null,
            accountLast4 = "4321", balance = null, smsBody = sms.body, sender = sms.sender,
            timestamp = sms.timestamp, bankName = "Zqt Bank", currency = "INR", isFromCard = true,
        )
        val isCredit = io.mockk.slot<Boolean>()
        coEvery { h.cards.findOrCreateCard("4321", "Zqt Bank", capture(isCredit)) } returns
            CardEntity(id = 7, cardLast4 = "4321", cardType = CardType.CREDIT, bankName = "Zqt Bank")

        h.scan(listOf(sms), classify = { ParseResult.Transaction(it, parsed) })

        assertTrue(isCredit.captured)
        assertTrue(h.builtBalances.single().isCreditCard)
        // No balance in the SMS: the card's stored balance is left alone, not cleared.
        coVerify(exactly = 0) { h.cards.updateCardBalance(any(), any(), any(), any()) }
    }

    @Test
    fun `a rule that makes a first-seen card spend a credit movement still writes its balance`() = scanTest {
        val rule = TransactionRule(
            name = "Card 4321 is credit",
            conditions = listOf(RuleCondition(TransactionField.ACCOUNT, ConditionOperator.EQUALS, "Zqt Bank||4321")),
            actions = listOf(RuleAction(TransactionField.TYPE, ActionType.SET, "CREDIT"))
        )
        val scan = ScanHarness(
            ScanRunContext(
                merchantCategories = emptyMap(),
                categoryIsIncome = emptyMap(),
                rulesByType = TransactionType.entries.associateWith { listOf(rule) },
                accountsBeforeRebuild = emptyMap(),
                rebuildStartedAt = null,
            )
        )
        val sms = scannedSms("AD-ZQTBNK-S", "Rs.50.00 spent on Zqt Bank Card 4321 at Demo Shop.")
        val parsed = ParsedTransaction(
            amount = BigDecimal("50"), type = ParsedType.EXPENSE, merchant = "Demo Shop", reference = null,
            accountLast4 = "4321", balance = null, smsBody = sms.body, sender = sms.sender,
            timestamp = sms.timestamp, bankName = "Zqt Bank", currency = "INR", isFromCard = true,
        )

        scan.scan(listOf(sms), classify = { ParseResult.Transaction(it, parsed) })

        // The card is typed from the SMS (a debit card); the rule's credit movement is still booked.
        assertEquals(TransactionType.CREDIT, scan.store.all.single().transactionType)
        assertTrue(scan.builtBalances.single().isCreditCard)
    }

    @Test
    fun `a debit-style SMS on a card marked Credit moves what is owed by the amount`() = scanTest {
        markCardCredit(owed = BigDecimal("1000"))
        val (sms, parsed) = cardSpendStatingAvailable()

        h.scan(listOf(sms), classify = { ParseResult.Transaction(it, parsed) })

        val row = h.builtBalances.single()
        assertTrue(row.isCreditCard)
        assertEquals(BigDecimal("1600"), row.balance)
        coVerify(exactly = 1) { h.transactions.clearBalanceAfter(h.store.all.single().id) }
    }

    @Test
    fun `a debit-style SMS opens a card marked Credit with no account at the amount owed`() = scanTest {
        markCardCredit(owed = null)
        val (sms, parsed) = cardSpendStatingAvailable()

        h.scan(listOf(sms), classify = { ParseResult.Transaction(it, parsed) })

        assertEquals(BigDecimal("600"), h.builtBalances.single().balance)
        coVerify(exactly = 1) { h.transactions.clearBalanceAfter(any()) }
    }

    @Test
    fun `a refund SMS on a card marked Credit lowers what is owed by the amount`() = scanTest {
        markCardCredit(owed = BigDecimal("1000"))
        val (sms, parsed) = cardSpendStatingAvailable(ParsedType.INCOME)

        h.scan(listOf(sms), classify = { ParseResult.Transaction(it, parsed) })

        assertEquals(BigDecimal("400"), h.builtBalances.single().balance)
    }

    @Test
    fun `a card SMS the parser typed CREDIT keeps its stated balance in a scan`() = scanTest {
        markCardCredit(owed = BigDecimal("1000"))
        val (sms, parsed) = cardSpendStatingAvailable(ParsedType.CREDIT)

        h.scan(listOf(sms), classify = { ParseResult.Transaction(it, parsed) })

        assertEquals(BigDecimal("8900"), h.builtBalances.single().balance)
        coVerify(exactly = 0) { h.transactions.clearBalanceAfter(any()) }
    }

    @Test
    fun `scanning the inbox again adds nothing`() = scanTest {
        val inbox = (1..10).map(::hdfcDebit)
        h.scan(inbox)
        assertEquals(1, h.widgetRefreshes.get())

        val second = h.scan(inbox)

        assertEquals(0, second.saved.get())
        assertEquals(10, h.store.all.size)
        assertEquals("no balance applied twice", 10, h.balanceTimes.size)
        assertEquals("nothing changed, so no widget refresh", 1, h.widgetRefreshes.get())
    }

    @Test
    fun `messages read out of order are all booked, each balance at its own time`() = scanTest {
        val oldestFirst = (1..12).map(::hdfcDebit)
        val expected = oldestFirst.map {
            (h.classifier.classify(it) as ParseResult.Transaction).parsed.toEntity().transactionHash
        }.toSet()

        h.scan(oldestFirst.reversed())

        assertEquals(expected, h.store.all.hashes())
        assertEquals(h.store.all.map { it.dateTime }.sorted(), h.balanceTimes.sorted())
    }

    @Test
    fun `a card spend whose parse finishes late still counts in the card balance`() = scanTest {
        // Card rows aren't shifted by a back-dated row (AccountBalanceRepository.insertSmsTransactionBalance),
        // so each one moves from the row at or before it, exactly as the fake below does.
        coEvery { h.balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } answers {
            val at = thirdArg<LocalDateTime>()
            val before = h.builtBalances.filter { !it.timestamp.isAfter(at) }.maxByOrNull { it.timestamp }
            arg<(BigDecimal?) -> AccountBalanceEntity>(4).invoke(before?.balance).also { h.builtBalances += it }
        }
        val older = scannedSms(
            "AD-SBICRD-S",
            "Rs.200.00 spent on your SBI Credit Card ending with 0001 at TESTSHOP on 15/11/26.",
            id = 1L,
            timestamp = 1_760_000_000_000L,
        )
        val newer = scannedSms(
            "AD-SBICRD-S",
            "Rs.300.00 spent on your SBI Credit Card ending with 0001 at TESTMART on 16/11/26.",
            id = 2L,
            timestamp = 1_760_000_000_500L,
        )

        h.scan(
            listOf(older, newer),
            classify = { sms ->
                if (sms.id == older.id) Thread.sleep(300)
                h.classifier.classify(sms)
            },
        )

        val latest = h.builtBalances.maxBy { it.timestamp }
        assertTrue(latest.isCreditCard)
        assertEquals("both spends are owed", BigDecimal("500.00"), latest.balance.setScale(2))
    }

    @Test
    fun `a transaction the user deleted stays deleted on a rescan`() = scanTest {
        val inbox = listOf(hdfcDebit(1))
        h.scan(inbox)
        // Stored under another hash, as when a parser fix changes the amount.
        h.store.updateAll { it.copy(isDeleted = true, transactionHash = "older-parser-hash") }

        val second = h.scan(inbox)

        assertEquals(0, second.saved.get())
        assertEquals(1, h.store.all.size)
        assertTrue(h.store.all.single().isDeleted)
    }

    @Test
    fun `an SMS booked under an older hash is not booked twice`() = scanTest {
        val inbox = listOf(hdfcDebit(1))
        h.scan(inbox)
        h.store.updateAll { it.copy(transactionHash = "older-parser-hash") }

        val second = h.scan(inbox)

        assertEquals(0, second.saved.get())
        assertEquals(1, h.store.all.size)
    }

    @Test
    fun `unrecognized senders are filed once at the end`() = scanTest {
        h.scan(
            listOf(
                scannedSms("AD-NEWBNK-T", "Your statement is ready", id = 1L),
                scannedSms("ZQTBNK", "Card payment EUR 12.50 at TEST SHOP", id = 2L),
                scannedSms("+10000000000", "I paid 12.50 EUR for lunch", id = 3L),
            )
        )

        assertEquals(1, h.filedUnrecognized.size)
        assertEquals(setOf("AD-NEWBNK-T", "ZQTBNK"), h.filedUnrecognized.single().map { it.sender }.toSet())
    }

    @Test
    fun `more than a batch of unrecognized SMS is filed in batches of 50`() = scanTest {
        h.scan((1..120).map { scannedSms("AD-NEWBNK-T", "Notice number $it", id = it.toLong()) })

        assertEquals(listOf(50, 50, 20), h.filedUnrecognized.map { it.size })
    }

    @Test
    fun `a taught message is offered again unless that very SMS is booked`() = scanTest {
        val booked = scannedSms("NEWBNK", "Paid SAR 50.00 at Juice Bar", id = 1L)
        val offered = scannedSms("NEWBNK", "Paid SAR 60.00 at Juice Bar", id = 2L)
        coEvery { h.transactions.getAnyBySmsAround(booked.body, any(), any(), any()) } returns transactionRow(1L)

        h.scan(
            listOf(booked, offered),
            classify = { ParseResult.StoreUnrecognized(it) },
            isTaught = { true },
        )

        coVerify(exactly = 1) { h.unrecognized.insertOrRevive(match { it.smsBody == offered.body }) }
        coVerify(exactly = 0) { h.unrecognized.insertOrRevive(match { it.smsBody == booked.body }) }
    }

    @Test
    fun `a parser that throws drops only that message`() = scanTest {
        val inbox = (1..6).map(::hdfcDebit)

        val stats = h.scan(
            inbox,
            classify = { sms -> if (sms.id == 3L) error("parser bug") else h.classifier.classify(sms) },
        )

        assertEquals(6, stats.processed.get())
        assertEquals(5, stats.parsed.get())
        assertEquals(5, h.store.all.size)
    }

    @Test
    fun `a failed save skips only that message`() = scanTest {
        val inbox = (1..6).map(::hdfcDebit)
        val failing = inbox[2].body
        h.store.beforeInsert = { row -> check(row.smsBody != failing) { "disk full" } }

        val stats = h.scan(inbox)

        assertEquals(6, stats.processed.get())
        assertEquals(5, stats.saved.get())
        assertEquals(5, h.store.all.size)
        assertEquals(SmsScanCounts(saved = 5, failed = 1), stats.counts())
        assertEquals(6, stats.counts().examined)
    }

    @Test
    fun `a failed save keeps the scan cursor, so an ordinary retry re-reads and saves it`() = scanTest {
        val day = TimeConstants.MILLIS_PER_DAY
        val lastScan = 1_760_000_000_000L
        val firstRun = lastScan + 10 * day
        val retryRun = firstRun + 60 * 60_000L
        // Inside the first scan's window, but older than the retry's 3-day overlap.
        val old = hdfcDebit(1).copy(timestamp = lastScan + day)
        val inbox = object : SmsMessageSource {
            override suspend fun streamTo(feed: SendChannel<ScannedSms>, scanStartMillis: Long, onUnreadable: () -> Unit) {
                if (old.timestamp >= scanStartMillis) feed.send(old)
            }
        }
        fun scanStart(cursor: Long, now: Long) = SmsScanParamsCalculator.compute(
            SmsScanParamsInput(
                lastScanTimestamp = cursor,
                scanMonths = 12,
                scanAllTime = false,
                scanUseCustomDate = false,
                lastScanPeriod = 12,
                nowMillis = now,
            )
        ).scanStartTime
        assertTrue("an advanced cursor would skip it", scanStart(firstRun, retryRun) > old.timestamp)

        var cursor = lastScan
        h.store.beforeInsert = { error("disk full") }
        val first = ProcessingStats(total = 1)
        h.pipeline(inbox).run(scanStart(cursor, firstRun), first)
        if (first.mayAdvanceCursor()) cursor = firstRun
        assertEquals(1, first.failed.get())

        h.store.beforeInsert = {}
        val retry = ProcessingStats(total = 1)
        h.pipeline(inbox).run(scanStart(cursor, retryRun), retry)

        assertEquals(1, retry.saved.get())
        assertEquals(1, h.store.all.size)
        assertTrue(retry.mayAdvanceCursor())
    }

    @Test
    fun `losing SMS access fails the scan instead of finishing it empty`() = scanTest {
        val noAccess = object : SmsMessageSource {
            override suspend fun streamTo(feed: SendChannel<ScannedSms>, scanStartMillis: Long, onUnreadable: () -> Unit) {
                throw SecurityException("READ_SMS not granted")
            }
        }

        val failure = runCatching { h.pipeline(noAccess).run(0L, ProcessingStats(total = 0)) }.exceptionOrNull()

        assertTrue(failure is SecurityException)
    }

    @Test
    fun `an SMS read that breaks off saves what it read, then fails the scan`() = scanTest {
        val read = (1..5).map(::hdfcDebit)
        val brokenRead = object : SmsMessageSource {
            override suspend fun streamTo(feed: SendChannel<ScannedSms>, scanStartMillis: Long, onUnreadable: () -> Unit) {
                read.forEach { feed.send(it) }
                throw IllegalStateException("cursor window broke")
            }
        }
        val stats = ProcessingStats(total = 10)

        val failure = runCatching { h.pipeline(brokenRead).run(0L, stats) }.exceptionOrNull()

        assertTrue("the scan must not pass for a finished one", failure is IllegalStateException)
        assertEquals(5, stats.processed.get())
        assertEquals("every message read before the break is saved", 5, h.store.all.size)
    }

    @Test
    fun `an unreadable row counts as not read and doesn't hold the cursor`() = scanTest {
        val inbox = object : SmsMessageSource {
            override suspend fun streamTo(feed: SendChannel<ScannedSms>, scanStartMillis: Long, onUnreadable: () -> Unit) {
                feed.send(hdfcDebit(1))
                onUnreadable()
                feed.send(hdfcDebit(2))
            }
        }
        val stats = ProcessingStats(total = 3)

        h.pipeline(inbox).run(0L, stats)

        assertEquals(1, stats.notRead.get())
        assertEquals(3, stats.counts().examined)
        assertEquals(2, h.store.all.size)
        assertTrue("the scan moves on past it, so the next one doesn't stop there again", stats.mayAdvanceCursor())
    }

    @Test
    fun `every message lands in exactly one outcome`() = scanTest {
        val special = hdfcDebit(3)
        val broken = hdfcDebit(4)
        val inbox = listOf(
            hdfcDebit(1),
            hdfcDebit(2),
            hdfcDebit(1).copy(id = 99L),
            scannedSms("AD-SHOPXX-P", "Big sale today", id = 10L),
            scannedSms("AD-NEWBNK-T", "Your statement is ready", id = 11L),
            special,
            broken,
        )

        val stats = h.scan(
            inbox,
            classify = { sms ->
                when (sms.id) {
                    special.id -> ParseResult.SpecialNotification(sms) {}
                    broken.id -> error("parser bug")
                    else -> h.classifier.classify(sms)
                }
            },
        )

        assertEquals(
            SmsScanCounts(saved = 2, duplicates = 1, excluded = 0, unrecognised = 1, discarded = 2, special = 1),
            stats.counts(),
        )
        assertEquals(inbox.size, stats.counts().examined)
        assertEquals(stats.processed.get(), stats.counts().examined)
    }

    @Test
    fun `a balance or mandate that fails to save counts as failed, not special`() = scanTest {
        val stats = h.scan(
            listOf(hdfcDebit(1), hdfcDebit(2)),
            classify = { sms ->
                ParseResult.SpecialNotification(sms) { if (sms.id == 2L) error("database is locked") }
            },
        )

        assertEquals(SmsScanCounts(special = 1, failed = 1), stats.counts())
        assertFalse(stats.mayAdvanceCursor())
    }

    @Test
    fun `unrecognized messages that fail to file count as failed`() = scanTest {
        coEvery { h.unrecognized.insertAll(any()) } throws IllegalStateException("disk full")

        val stats = h.scan(
            listOf(
                scannedSms("AD-NEWBNK-T", "Your statement is ready", id = 1L),
                scannedSms("ZQTBNK", "Card payment EUR 12.50 at TEST SHOP", id = 2L),
            )
        )

        assertEquals(SmsScanCounts(failed = 2), stats.counts())
        assertFalse(stats.mayAdvanceCursor())
    }

    @Test
    fun `an ignored account's messages count as excluded`() = scanTest {
        every { h.ignored.isIgnored(any(), *anyVararg()) } returns true

        val stats = h.scan((1..3).map(::hdfcDebit))

        assertEquals(SmsScanCounts(excluded = 3), stats.counts())
        assertTrue(h.store.all.isEmpty())
    }

    @Test
    fun `a balance that fails to save rolls the row back, and the next scan books both`() = scanTest {
        val inbox = (1..3).map(::hdfcDebit)
        coEvery { h.balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } throws
            IllegalStateException("database is locked")

        val stats = h.scan(inbox)

        assertEquals(3, stats.failed.get())
        assertTrue(h.store.all.isEmpty())

        h.balancesWork()
        assertEquals(3, h.scan(inbox).saved.get())
        assertEquals(3, h.builtBalances.size)
    }

    @Test
    fun `on the last try a balance that still fails doesn't cost the transaction`() = scanTest {
        val last = ScanHarness(
            ScanRunContext(
                merchantCategories = emptyMap(), categoryIsIncome = emptyMap(), rulesByType = emptyMap(),
                accountsBeforeRebuild = emptyMap(), rebuildStartedAt = null, lastTry = true,
            )
        )
        coEvery { last.balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } throws
            IllegalStateException("never fits")

        assertEquals(3, last.scan((1..3).map(::hdfcDebit)).saved.get())
        assertEquals(3, last.store.all.size)
    }

    @Test
    fun `stopping during a balance write leaves neither, so the next scan books both`() = scanTest {
        val inbox = listOf(hdfcDebit(1))
        coEvery { h.balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } throws
            CancellationException("work stopped")

        failureOf { h.scan(inbox) }

        assertTrue("the row must not stay without its balance", h.store.all.isEmpty())

        h.balancesWork()
        assertEquals(1, h.scan(inbox).saved.get())
        assertEquals(1, h.builtBalances.size)
    }

    @Test
    fun `cancelling mid-scan then scanning again books every message exactly once`() = scanTest {
        val inbox = (1..20).map(::hdfcDebit)
        val inserts = AtomicInteger(0)
        val job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            h.pipeline(ListSmsSource(inbox)).run(0L, ProcessingStats(total = inbox.size))
        }
        // Room throws out of a transaction that gets cancelled, and the row rolls back.
        h.store.beforeInsert = {
            if (inserts.incrementAndGet() == 5) {
                job.cancel()
                throw CancellationException("work stopped")
            }
        }

        job.start()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse("the save lock must be released", BankAccountMergeStore.mutationMutex.isLocked)
        assertEquals("an interrupted scan refreshes nothing", 0, h.widgetRefreshes.get())
        assertEquals("the interrupted insert left no row", 4, h.store.all.size)

        h.store.beforeInsert = {}
        val second = h.scan(inbox)

        assertEquals(20, h.store.all.size)
        assertEquals(20, h.store.all.map { it.smsBody }.toSet().size)
        assertEquals(16, second.saved.get())
    }

    /** A stage that ends without cancelling the scan leaves the others waiting; time out well before scanTest. */
    private suspend fun failureOf(scan: suspend () -> Unit) =
        runCatching { withTimeout(5_000L) { scan() } }.exceptionOrNull()

    @Test
    fun `a parse that cancels itself fails the scan instead of hanging it`() = scanTest {
        // More than the result buffer, so the saver waiting on the missing index stops the parsers.
        val inbox = (1..2_000).map(::hdfcDebit)

        val failure = failureOf {
            h.pipeline(ListSmsSource(inbox), classify = { sms ->
                if (sms.id == inbox.first().id) throw CancellationException("parse cancelled")
                ParseResult.Discard(sms)
            }).run(0L, ProcessingStats(total = inbox.size))
        }

        assertEquals("parse cancelled", failure?.message)
    }

    @Test
    fun `a save that cancels itself fails the scan instead of hanging it`() = scanTest {
        val inbox = (1..2_000).map(::hdfcDebit)
        h.store.beforeInsert = { throw CancellationException("save cancelled") }

        val failure = failureOf { h.pipeline(ListSmsSource(inbox)).run(0L, ProcessingStats(total = inbox.size)) }

        assertEquals("save cancelled", failure?.message)
    }

    @Test
    fun `a read that cancels itself fails the scan instead of passing for a finished one`() = scanTest {
        val read = (1..5).map(::hdfcDebit)
        val cancelledRead = object : SmsMessageSource {
            override suspend fun streamTo(feed: SendChannel<ScannedSms>, scanStartMillis: Long, onUnreadable: () -> Unit) {
                read.forEach { feed.send(it) }
                throw CancellationException("read cancelled")
            }
        }

        val failure = failureOf { h.pipeline(cancelledRead).run(0L, ProcessingStats(total = 10)) }

        assertEquals("returning would move the cursor past the unread messages", "read cancelled", failure?.message)
    }

    @Test
    fun `the feed stays bounded while saving is blocked`() = scanTest {
        val inbox = (1..5000).map(::hdfcDebit)
        val source = ListSmsSource(inbox)
        val parsers = 3
        val saving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        h.store.beforeInsert = {
            saving.complete(Unit)
            release.await()
        }
        val job = launch(Dispatchers.Default) {
            h.pipeline(source, parserConcurrency = parsers).run(0L, ProcessingStats(total = inbox.size))
        }

        saving.await()
        while (source.sent.get() < SmsScanPipeline.PARSE_CHANNEL_CAPACITY) delay(10)
        delay(300)
        val sent = source.sent.get()

        job.cancel()
        release.complete(Unit)
        job.join()
        // The feed buffer, the result buffer, one held by each parser and the one being saved.
        val bound = SmsScanPipeline.PARSE_CHANNEL_CAPACITY + SmsScanPipeline.RESULT_CHANNEL_CAPACITY + parsers + 2
        assertTrue("sent $sent messages past a blocked saver (bound $bound)", sent <= bound)
    }

    @Test
    fun `the feed stays bounded while the oldest message is still being parsed`() = scanTest {
        val inbox = (1..5000).map(::hdfcDebit)
        val source = ListSmsSource(inbox)
        val parsers = 3
        val release = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            h.pipeline(
                source,
                classify = { sms ->
                    if (sms.id == inbox.first().id) runBlocking { release.await() }
                    h.classifier.classify(sms)
                },
                parserConcurrency = parsers,
            ).run(0L, ProcessingStats(total = inbox.size))
        }

        // The held parse can't be cancelled, so it's let go even when the wait below times out.
        val sent = try {
            while (source.sent.get() < SmsScanPipeline.PARSE_CHANNEL_CAPACITY) delay(10)
            delay(300)
            source.sent.get()
        } finally {
            job.cancel()
            release.complete(Unit)
        }
        job.join()
        // The feed buffer, what waits between the parsers and the saver, and the one the feed holds.
        val bound = SmsScanPipeline.PARSE_CHANNEL_CAPACITY + SmsScanPipeline.RESULT_CHANNEL_CAPACITY + 1
        assertTrue("sent $sent messages past a stalled parse (bound $bound)", sent <= bound)
    }

    @Test
    fun `a rebuild hands its start time and the saved account types to the balance write`() = scanTest {
        val startedAt = LocalDateTime.of(2026, 10, 1, 9, 0)
        val typedBefore = AccountBalanceEntity(
            bankName = "HDFC Bank",
            accountLast4 = "1234",
            balance = BigDecimal("100.00"),
            timestamp = startedAt,
            accountType = "SAVINGS",
        )
        val rebuild = ScanHarness(
            ScanRunContext(
                merchantCategories = emptyMap(),
                categoryIsIncome = emptyMap(),
                rulesByType = emptyMap(),
                accountsBeforeRebuild = mapOf(("HDFC Bank" to "1234") to typedBefore),
                rebuildStartedAt = startedAt,
            )
        )

        rebuild.scan(listOf(hdfcDebit(1)))

        coVerify(exactly = 1) {
            rebuild.balances.insertSmsTransactionBalance("HDFC Bank", "1234", any(), startedAt, any())
        }
        assertEquals("SAVINGS", rebuild.builtBalances.single().accountType)
    }

    @Test
    fun `progress ends at the total`() = scanTest {
        val inbox = (1..30).map(::hdfcDebit)
        var last = -1

        h.scan(inbox, onProgress = { last = it.processed.get() })

        assertEquals(inbox.size, last)
    }

    private fun hdfcDebitOn(account: String, n: Int) =
        hdfcDebit(n).let { it.copy(body = it.body.replace("XX1234", "XX$account")) }

    private fun moveToAccountScan(tracked: Set<Pair<String, String>>): ScanHarness {
        val rule = TransactionRule(
            name = "Move 1234 to 5678",
            conditions = listOf(RuleCondition(TransactionField.ACCOUNT, ConditionOperator.EQUALS, "HDFC Bank||1234")),
            actions = listOf(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "HDFC Bank||5678"))
        )
        return ScanHarness(
            ScanRunContext(
                merchantCategories = emptyMap(),
                categoryIsIncome = emptyMap(),
                rulesByType = TransactionType.entries.associateWith { listOf(rule) },
                accountsBeforeRebuild = emptyMap(),
                rebuildStartedAt = LocalDateTime.of(2026, 10, 1, 9, 0),
                trackedAccounts = tracked,
            )
        )
    }

    private suspend fun ScanHarness.scanInOrder(messages: List<ScannedSms>) {
        pipeline(ListSmsSource(messages), parserConcurrency = 1).run(0L, ProcessingStats(total = messages.size))
    }

    @Test
    fun `a rebuild moves a row onto a tracked account whether its own messages come before or after`() = scanTest {
        val tracked = setOf("HDFC Bank" to "5678")
        for (inbox in listOf(
            listOf(hdfcDebitOn("1234", 1), hdfcDebitOn("5678", 2)),
            listOf(hdfcDebitOn("5678", 2), hdfcDebitOn("1234", 1)),
            listOf(hdfcDebitOn("1234", 1)),
        )) {
            val scan = moveToAccountScan(tracked)
            scan.scanInOrder(inbox)
            val moved = scan.store.all.single { it.smsBody?.contains("XX1234") == true }
            assertEquals("5678", moved.accountNumber)
            unmockkStatic(ROOM_COMPAT)
        }
    }

    @Test
    fun `a scan counts an account it has already filed a row under as tracked`() = scanTest {
        val scan = moveToAccountScan(tracked = emptySet())
        scan.scanInOrder(listOf(hdfcDebitOn("5678", 2), hdfcDebitOn("1234", 1)))
        assertEquals("5678", scan.store.all.single { it.smsBody?.contains("XX1234") == true }.accountNumber)
    }

    @Test
    fun `a rule's target that no balance row, scan start or message knows stays put`() = scanTest {
        val scan = moveToAccountScan(tracked = emptySet())
        scan.scanInOrder(listOf(hdfcDebitOn("1234", 1)))
        assertEquals("1234", scan.store.all.single().accountNumber)
    }
}
