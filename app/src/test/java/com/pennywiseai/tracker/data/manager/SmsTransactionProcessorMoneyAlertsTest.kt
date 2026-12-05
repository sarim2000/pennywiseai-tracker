package com.pennywiseai.tracker.data.manager

import android.content.Context
import android.content.SharedPreferences
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.HuntingtonBankParser
import com.pennywiseai.tracker.core.AppForegroundState
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.events.TransactionEvent
import com.pennywiseai.tracker.data.events.TransactionEvents
import com.pennywiseai.tracker.data.events.TransactionOrigin
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.utils.Money
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import com.pennywiseai.tracker.data.database.entity.TransactionType as SavedType

/**
 * Made-up messages: the processor raises the same money alerts through
 * [MoneyAlerts] as it did when it called the worker directly. A saved live
 * transaction queues the check; a reported balance that falls to the
 * threshold posts the low-balance alert. It announces a save to
 * [TransactionEvents] only once the row is in.
 */
class SmsTransactionProcessorMoneyAlertsTest {
    private val bank = "Zqt Bank"
    private val account = "4321"
    private val threshold = BigDecimal("500")

    private val prefs = mockk<SharedPreferences> {
        every { getStringSet(any(), any()) } returns emptySet()
    }
    private val context = mockk<Context>(relaxed = true) {
        every { getSharedPreferences(any(), any()) } returns prefs
    }
    private val transactions = mockk<TransactionRepository>()
    private val balances = mockk<AccountBalanceRepository>()
    private val cards = mockk<CardRepository>()
    private val mappings = mockk<MerchantMappingRepository>()
    private val subscriptions = mockk<SubscriptionRepository>()
    private val rules = mockk<RuleRepository>()
    private val database = mockk<PennyWiseDatabase>()
    private val ignored = mockk<IgnoredAccountsStore>()
    private val alerts = mockk<MoneyAlerts>()
    private val widgets = mockk<TransactionWidgets>()
    private val events = TransactionEvents(AppForegroundState { true })
    private val linker = mockk<SmsTransferLinker>(relaxed = true)

    private var atmToWallet = false

    private val processor = SmsTransactionProcessor(
        appContext = context,
        transactionRepository = transactions,
        accountBalanceRepository = balances,
        cardRepository = cards,
        merchantMappingRepository = mappings,
        subscriptionRepository = subscriptions,
        ruleRepository = rules,
        ruleEngine = RuleEngine(),
        tagRepository = mockk<TagRepository>(),
        ignoredAccountsStore = ignored,
        database = database,
        moneyAlerts = alerts,
        transactionWidgets = widgets,
        scanPreferences = mockk { every { atmCashToWallet } answers { kotlinx.coroutines.flow.flowOf(atmToWallet) } },
        transactionEvents = events,
        smsTransferLinker = linker,
    )

    @Before
    fun setUp() {
        justRun { widgets.refresh() }
        justRun { alerts.onTransactionSaved() }
        justRun { alerts.showLowBalance(any()) }
        every { ignored.isIgnored(any(), *anyVararg()) } returns false
        coEvery { transactions.getTransactionByHash(any()) } returns null
        coEvery { transactions.getAnyBySms(any(), any()) } returns null
        coEvery { transactions.insertTransaction(any()) } returns 42L
        coEvery { cards.getCard(any(), any()) } returns null
        coEvery { mappings.getCategoryForMerchant(any()) } returns null
        coEvery { rules.getActiveRulesByType(any()) } returns emptyList()
        coEvery { rules.getMerchantAliases() } returns emptyMap()
        coEvery { subscriptions.matchTransactionToSubscription(any()) } returns null
        coEvery { subscriptions.priceChangedSubscriptionFor(any()) } returns null
        coEvery { balances.isManualAccount(any(), any()) } returns false
        // No account is tracked unless a test says so: a rule's move onto one is dropped.
        coEvery { balances.getBalanceCountForAccount(any(), any()) } returns 0
    }

    @Test
    fun `a saved transaction queues the money-alert check once`() = runBlocking {
        val result = processor.saveParsedTransaction(parsed(balance = null, accountLast4 = null), BODY)

        assertTrue(result.reason, result.success)
        verify(exactly = 1) { alerts.onTransactionSaved() }
        verify(exactly = 0) { alerts.showLowBalance(any()) }
    }

    @Test
    fun `a saved transaction refreshes the widgets once`() = runBlocking {
        val result = processor.saveParsedTransaction(parsed(balance = null, accountLast4 = null), BODY)

        assertTrue(result.reason, result.success)
        verify(exactly = 1) { widgets.refresh() }
    }

    @Test
    fun `a duplicate queues nothing`() = runBlocking {
        coEvery { transactions.getTransactionByHash(any()) } returns mockk { every { isDeleted } returns false }

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("100")), BODY)

        assertFalse(result.success)
        verify(exactly = 0) { alerts.onTransactionSaved() }
        verify(exactly = 0) { alerts.showLowBalance(any()) }
        verify(exactly = 0) { widgets.refresh() }
    }

    @Test
    fun `a reported balance that falls to the threshold posts the low-balance alert`() = runBlocking {
        val saved = stubBalanceWrite(before = BigDecimal("900"))

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue(result.reason, result.success)
        verify(exactly = 1) { alerts.onTransactionSaved() }
        verify(exactly = 1) { alerts.showLowBalance(saved.captured) }
        assertEquals(BigDecimal("400"), saved.captured.balance)
    }

    @Test
    fun `a balance already under the threshold doesn't alert again`() = runBlocking {
        stubBalanceWrite(before = BigDecimal("450"))

        processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        verify(exactly = 0) { alerts.showLowBalance(any()) }
    }

    @Test
    fun `a derived balance never alerts, even across the threshold`() = runBlocking {
        val saved = stubBalanceWrite(before = BigDecimal("525"))

        val result = processor.saveParsedTransaction(parsed(balance = null), BODY)

        assertTrue(result.reason, result.success)
        // 525 - 50 crosses 500, but no SMS reported that figure.
        assertEquals(BigDecimal("475"), saved.captured.balance)
        verify(exactly = 0) { alerts.showLowBalance(any()) }
    }

    @Test
    fun `a failing low-balance alert doesn't fail the save`() = runBlocking {
        stubBalanceWrite(before = BigDecimal("900"))
        every { alerts.showLowBalance(any()) } throws IllegalStateException("no channel")

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(42L, result.transactionId)
        verify(exactly = 1) { alerts.onTransactionSaved() }
    }

    @Test
    fun `a rule's account move takes the amount, not the source's reported balance`() = runBlocking {
        val moved = "9876"
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Move juice",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "$bank||$moved"))
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        coEvery { balances.getBalanceCountForAccount(bank, moved) } returns 1
        coEvery { balances.getLatestBalance(bank, moved) } returns null
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, moved, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            val build = args[4] as (BigDecimal?) -> AccountBalanceEntity
            build(BigDecimal("900")).also { saved.captured = it }
        }

        val stored = slot<TransactionEntity>()
        coEvery { transactions.insertTransaction(capture(stored)) } returns 42L

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(BigDecimal("850"), saved.captured.balance)
        coVerify(exactly = 0) { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) }
        verify(exactly = 0) { alerts.showLowBalance(any()) }
        // The 400 is the source account's: kept on the moved row, it would show as
        // ••9876's balance and make that balance row an anchor.
        assertEquals(moved, stored.captured.accountNumber)
        assertNull(stored.captured.balanceAfter)
    }

    @Test
    fun `a rule's type change doesn't turn a new credit card into a debit card`() = runBlocking {
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Card spend is an expense",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(RuleAction(TransactionField.TYPE, ActionType.SET, "EXPENSE"))
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        coEvery { cards.findOrCreateCard(any(), any(), any()) } returns mockk(relaxed = true)
        coEvery { cards.updateCardBalance(any(), any(), any(), any()) } returns Unit
        coEvery { balances.getLatestBalance(any(), any()) } returns null
        coEvery { balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(null)
        }
        val card = parsed(balance = null).copy(type = TransactionType.CREDIT, isFromCard = true)

        val result = processor.saveParsedTransaction(card, BODY)

        assertTrue(result.reason, result.success)
        coVerify { cards.findOrCreateCard(account, bank, isCredit = true) }
    }

    @Test
    fun `a deposit a parser sends as CREDIT and a rule saves as income adds to an account`() = runBlocking {
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Deposits are income",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(RuleAction(TransactionField.TYPE, ActionType.SET, "INCOME"))
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        val saved = stubBalanceWrite(before = BigDecimal("1000"))

        val result = processor.saveParsedTransaction(parsed(balance = null).copy(type = TransactionType.CREDIT), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(BigDecimal("1050"), saved.captured.balance)
    }

    @Test
    fun `a charge whose other channel copy a rule moved is booked once`() = runBlocking {
        val sms = huntingtonCharge("4321", sender = "HUNTINGTON BANK")
        val notification = huntingtonCharge("4321", sender = "Huntington")
        val moved = "9876"
        stubHuntingtonRule(sms.bankName, moved)
        coEvery { transactions.getTransactionByAmountAndDateIncludingDeleted(any(), any(), any()) } returns
            listOf(notification.toEntity().copy(id = 7, accountNumber = moved))

        val result = processor.saveParsedTransaction(sms, sms.smsBody)

        assertFalse(result.success)
        assertTrue(result.intentionallySkipped)
        assertEquals("Duplicate transaction", result.reason)
        coVerify(exactly = 0) { transactions.insertTransaction(any()) }
    }

    @Test
    fun `a real charge from a different source account survives a rule move`() = runBlocking {
        val sms = huntingtonCharge("4321", sender = "HUNTINGTON BANK")
        val notification = huntingtonCharge("8765", sender = "Huntington")
        val moved = "9876"
        stubHuntingtonRule(sms.bankName, moved)
        coEvery { transactions.getTransactionByAmountAndDateIncludingDeleted(any(), any(), any()) } returns
            listOf(notification.toEntity().copy(id = 7, accountNumber = moved))
        coEvery { balances.getBalanceCountForAccount(sms.bankName, moved) } returns 1
        coEvery { balances.getLatestBalance(sms.bankName, moved) } returns null
        coEvery { balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } returns mockk()

        val result = processor.saveParsedTransaction(sms, sms.smsBody)

        assertTrue(result.reason, result.success)
        coVerify(exactly = 1) { transactions.insertTransaction(match { it.accountNumber == moved }) }
    }

    private fun huntingtonCharge(account: String, sender: String): ParsedTransaction =
        HuntingtonBankParser().parse(
            "Huntington Heads Up. We processed an ACH withdrawal: \$50.00 at Juice Shop. Acct CK$account has a \$100.00 bal.",
            sender,
            1764151200000L,
        )!!

    private fun stubHuntingtonRule(bank: String, moved: String) {
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Move juice",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "$bank||$moved"))
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
    }

    @Test
    fun `a rule's move onto a manual account recomputes it and writes no SMS balance`() = runBlocking {
        val wallet = "Home 2026"
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Juice in cash",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Cash||$wallet"))
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        coEvery { balances.isManualAccount("Cash", wallet) } returns true
        coEvery { balances.getBalanceCountForAccount("Cash", wallet) } returns 1
        coEvery { balances.ensureManualOpening(any(), any()) } returns Unit
        coEvery { balances.recomputeManualBalance(any(), any()) } returns Unit

        val transactionExtension = "com.pennywiseai.tracker.data.database.RoomCompatKt"
        mockkStatic(transactionExtension)
        try {
            coEvery { database.withTransaction(any<suspend () -> Long>()) } coAnswers {
                secondArg<suspend () -> Long>().invoke()
            }
            val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)
            assertTrue(result.reason, result.success)
            coVerify(exactly = 1) { database.withTransaction(any<suspend () -> Long>()) }
        } finally {
            unmockkStatic(transactionExtension)
        }
        // Pinned before the insert, or the recompute would absorb this row; an SMS
        // balance written behind the wallet's MANUAL row would never show (#1394).
        coVerifyOrder {
            balances.ensureManualOpening("Cash", wallet)
            transactions.insertTransaction(any())
            balances.recomputeManualBalance("Cash", wallet)
        }
        coVerify(exactly = 0) { balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an old typed-name account rule with no such account leaves the row on the SMS account`() = runBlocking {
        val typed = "Household"
        val legacy = RuleEngine().deserializeActions(
            """[{"field":"BANK_NAME","actionType":"SET","value":"$typed"}]"""
        )
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Old account rule",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = legacy
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        stubBalanceWrite(BigDecimal("1000"))
        val stored = slot<TransactionEntity>()
        coEvery { transactions.insertTransaction(capture(stored)) } returns 42L

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(bank to account, stored.captured.bankName to stored.captured.accountNumber)
        assertEquals(BigDecimal("400"), stored.captured.balanceAfter)
        coVerify(exactly = 0) { balances.insertSmsTransactionBalance(typed, any(), any(), any(), any()) }
        coVerify(exactly = 1) { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) }
    }

    @Test
    fun `a rule's move onto an account that no longer exists leaves the row and its balance on the SMS account`() = runBlocking {
        val gone = "1111"
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Move juice",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "$bank||$gone"))
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        stubBalanceWrite(BigDecimal("1000"))
        val stored = slot<TransactionEntity>()
        coEvery { transactions.insertTransaction(capture(stored)) } returns 42L

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(account, stored.captured.accountNumber)
        assertEquals(BigDecimal("400"), stored.captured.balanceAfter)
        coVerify(exactly = 0) { balances.insertSmsTransactionBalance(bank, gone, any(), any(), any()) }
        coVerify(exactly = 1) { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) }
    }

    @Test
    fun `a row no rule moves keeps its SMS's reported balance`() = runBlocking {
        stubBalanceWrite(BigDecimal("1000"))
        val stored = slot<TransactionEntity>()
        coEvery { transactions.insertTransaction(capture(stored)) } returns 42L

        processor.saveParsedTransaction(parsed(balance = BigDecimal("950")), BODY)

        assertEquals(BigDecimal("950"), stored.captured.balanceAfter)
    }

    @Test
    fun `a rule's account move with a type change moves the account the saved way`() = runBlocking {
        val moved = "9876"
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Juice refund",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = listOf(
                    RuleAction(TransactionField.BANK_NAME, ActionType.SET, "$bank||$moved"),
                    RuleAction(TransactionField.TYPE, ActionType.SET, "INCOME")
                )
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
        coEvery { balances.getBalanceCountForAccount(bank, moved) } returns 1
        coEvery { balances.getLatestBalance(bank, moved) } returns null
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, moved, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            val build = args[4] as (BigDecimal?) -> AccountBalanceEntity
            build(BigDecimal("900")).also { saved.captured = it }
        }

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue(result.reason, result.success)
        // The rule made it income: 900 + 50, not the SMS's expense 900 - 50.
        assertEquals(BigDecimal("950"), saved.captured.balance)
    }

    @Test
    fun `a saved transaction announces one event, with its amount`() = runBlocking {
        val heard = listen()

        processor.saveParsedTransaction(parsed(balance = null, accountLast4 = null), BODY)
        heard.stop()

        assertEquals(
            listOf(TransactionEvent(SavedType.EXPENSE, 1, TransactionOrigin.BANK_MESSAGE, Money(BigDecimal("50"), "INR"))),
            heard.events,
        )
    }

    @Test
    fun `an insert the database ignores announces nothing`() = runBlocking {
        coEvery { transactions.insertTransaction(any()) } returns -1L
        val heard = listen()

        val result = processor.saveParsedTransaction(parsed(balance = null, accountLast4 = null), BODY)
        heard.stop()

        assertFalse(result.success)
        assertTrue(heard.events.isEmpty())
    }

    private class Heard(val events: MutableList<TransactionEvent>, val stop: () -> Unit)

    /** Collects on an unconfined scope, so it is listening before this returns. */
    private fun listen(): Heard {
        val events = mutableListOf<TransactionEvent>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            this@SmsTransactionProcessorMoneyAlertsTest.events.saved.collect { events += it }
        }
        return Heard(events) { job.cancel() }
    }

    /** The account sits at [before] with a threshold; captures the row the processor saves. */
    // ── A transfer SMS moves its own account by direction, then links the far side ──

    private fun transfer(fromAccount: String?, toAccount: String?, balance: BigDecimal? = null) =
        parsed(balance).copy(type = TransactionType.TRANSFER, fromAccount = fromAccount, toAccount = toAccount)

    private fun savedRow(): io.mockk.CapturingSlot<com.pennywiseai.tracker.data.database.entity.TransactionEntity> {
        val row = slot<com.pennywiseai.tracker.data.database.entity.TransactionEntity>()
        coEvery { transactions.insertTransaction(capture(row)) } returns 42L
        return row
    }

    @Test
    fun `a transfer out of the SMS's account takes the amount out and names the account as the source`() = runBlocking {
        val balance = stubBalanceWrite(before = BigDecimal("900"))
        val row = savedRow()

        val result = processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999"), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(BigDecimal("850"), balance.captured.balance)
        assertEquals(bank to account, row.captured.fromBankName to row.captured.fromAccount)
        assertEquals(null, row.captured.toBankName)
        coVerify(exactly = 1) { linker.linkLocked(42L, any()) }
    }

    @Test
    fun `a transfer into the SMS's account adds the amount and isn't taken for a Cash wallet`() = runBlocking {
        val balance = stubBalanceWrite(before = BigDecimal("900"))
        val row = savedRow()

        val result = processor.saveParsedTransaction(transfer(fromAccount = null, toAccount = account), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(BigDecimal("950"), balance.captured.balance)
        assertEquals(bank to account, row.captured.toBankName to row.captured.toAccount)
        // A wallet leg would pin and recompute a manual account in a transaction first.
        coVerify(exactly = 0) { balances.ensureManualOpening(any(), any()) }
    }

    @Test
    fun `a transfer out of a card raises what's owed`() = runBlocking {
        val balance = stubBalanceWrite(before = BigDecimal("900"), card = true)

        processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999"), BODY)

        assertEquals(BigDecimal("950"), balance.captured.balance)
    }

    @Test
    fun `a transfer that states its balance keeps the bank's figure`() = runBlocking {
        val balance = stubBalanceWrite(before = BigDecimal("900"))

        processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999", balance = BigDecimal("777")), BODY)

        assertEquals(BigDecimal("777"), balance.captured.balance)
    }

    @Test
    fun `a transfer whose sides don't name the SMS's account keeps the balance`() = runBlocking {
        val balance = stubBalanceWrite(before = BigDecimal("900"))
        val row = savedRow()

        processor.saveParsedTransaction(transfer(fromAccount = "8888", toAccount = "9999"), BODY)

        assertEquals(BigDecimal("900"), balance.captured.balance)
        assertEquals(null, row.captured.fromBankName)
    }

    @Test
    fun `the link runs inside the save's lock, and a failing link doesn't fail the save`() = runBlocking {
        stubBalanceWrite(before = BigDecimal("900"))
        var lockedDuringLink = false
        coEvery { linker.linkLocked(any(), any()) } answers {
            lockedDuringLink = com.pennywiseai.tracker.data.preferences.BankAccountMergeStore.mutationMutex.isLocked
            throw IllegalStateException("link failed")
        }

        val result = processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999"), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(42L, result.transactionId)
        assertTrue(lockedDuringLink)
        assertFalse(com.pennywiseai.tracker.data.preferences.BankAccountMergeStore.mutationMutex.isLocked)
    }

    private fun ruleOnJuice(vararg actions: RuleAction) {
        coEvery { rules.getActiveRulesByType(any()) } returns listOf(
            TransactionRule(
                name = "Juice transfers",
                conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Juice")),
                actions = actions.toList()
            )
        )
        coEvery { rules.saveRuleApplications(any()) } returns Unit
    }

    @Test
    fun `a transfer a rule retypes moves its account once, the saved way, and names no side`() = runBlocking {
        for ((type, expected) in listOf("EXPENSE" to "850", "INCOME" to "950")) {
            ruleOnJuice(RuleAction(TransactionField.TYPE, ActionType.SET, type))
            val balance = stubBalanceWrite(before = BigDecimal("900"))
            val row = savedRow()

            processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999"), BODY)

            assertEquals(type, BigDecimal(expected), balance.captured.balance)
            assertEquals(type, null, row.captured.fromBankName)
        }
    }

    @Test
    fun `a transfer a rule moves to another account keeps that account's balance and names no side`() = runBlocking {
        val moved = "9876"
        ruleOnJuice(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "$bank||$moved"))
        coEvery { balances.getBalanceCountForAccount(bank, moved) } returns 1
        coEvery { balances.getLatestBalance(bank, moved) } returns null
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, moved, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(BigDecimal("900")).also { saved.captured = it }
        }
        val row = savedRow()

        processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999"), BODY)

        assertEquals(BigDecimal("900"), saved.captured.balance)
        assertEquals(moved, row.captured.accountNumber)
        assertEquals(listOf(null, account), listOf(row.captured.fromBankName, row.captured.fromAccount))
    }

    @Test
    fun `an ATM withdrawal routed to a Cash wallet debits the bank once`() = runBlocking {
        atmToWallet = true
        val wallet = AccountBalanceEntity(
            bankName = "Cash", accountLast4 = "Wallet", balance = BigDecimal("10"),
            timestamp = LocalDateTime.of(2026, 1, 1, 8, 0), currency = "INR", accountType = "CASH"
        )
        coEvery { balances.getAllLatestBalancesOnce() } returns listOf(wallet)
        coEvery { balances.ensureManualOpening(any(), any()) } returns Unit
        coEvery { balances.recomputeManualBalance(any(), any()) } returns Unit
        val balance = stubBalanceWrite(before = BigDecimal("900"))
        val row = savedRow()
        val atm = parsed(balance = null).copy(merchant = "ATM Cash Withdrawal", smsBody = "ATM cash withdrawal INR 50")

        val transactionExtension = "com.pennywiseai.tracker.data.database.RoomCompatKt"
        mockkStatic(transactionExtension)
        try {
            coEvery { database.withTransaction(any<suspend () -> Long>()) } coAnswers {
                secondArg<suspend () -> Long>().invoke()
            }
            val result = processor.saveParsedTransaction(atm, atm.smsBody)
            assertTrue(result.reason, result.success)
        } finally {
            unmockkStatic(transactionExtension)
        }

        assertEquals(SavedType.TRANSFER, row.captured.transactionType)
        assertEquals("Cash" to "Wallet", row.captured.toBankName to row.captured.toAccount)
        assertEquals(BigDecimal("850"), balance.captured.balance) // once, not twice
        coVerify(exactly = 1) { balances.recomputeManualBalance("Cash", "Wallet") }
    }

    @Test
    fun `a transfer in another currency than its account keeps the balance`() = runBlocking {
        val balance = stubBalanceWrite(before = BigDecimal("900"))

        processor.saveParsedTransaction(transfer(fromAccount = account, toAccount = "9999").copy(currency = "USD"), BODY)

        assertEquals(BigDecimal("900"), balance.captured.balance)
    }

    @Test
    fun `a transfer out of a loan raises what's owed and one into it lowers it`() = runBlocking {
        for ((from, to, expected) in listOf(Triple(account, "9999", "950"), Triple("9999", account, "850"))) {
            val balance = stubBalanceWrite(before = BigDecimal("900"), loan = true)

            processor.saveParsedTransaction(transfer(fromAccount = from, toAccount = to), BODY)

            assertEquals(BigDecimal(expected), balance.captured.balance)
        }
    }

    private fun stubBalanceWrite(
        before: BigDecimal,
        card: Boolean = false,
        loan: Boolean = false,
    ): io.mockk.CapturingSlot<AccountBalanceEntity> {
        val existing = AccountBalanceEntity(
            bankName = bank,
            accountLast4 = account,
            balance = before,
            timestamp = LocalDateTime.of(2026, 1, 1, 9, 0),
            currency = "INR",
            lowBalanceThreshold = threshold,
            isCreditCard = card,
            accountType = if (loan) AccountBalanceEntity.LOAN_TYPE else null,
        )
        coEvery { balances.getLatestBalance(bank, account) } returns existing
        val saved = slot<AccountBalanceEntity>()
        coEvery {
            balances.insertSmsTransactionBalance(bank, account, any(), any(), any())
        } answers {
            @Suppress("UNCHECKED_CAST")
            val build = args[4] as (BigDecimal?) -> AccountBalanceEntity
            build(before).also { saved.captured = it }
        }
        return saved
    }

    private fun parsed(balance: BigDecimal?, accountLast4: String? = account) = ParsedTransaction(
        amount = BigDecimal("50"),
        type = TransactionType.EXPENSE,
        merchant = "Juice Bar",
        reference = null,
        accountLast4 = accountLast4,
        balance = balance,
        smsBody = BODY,
        sender = "AD-ZQTBNK",
        timestamp = 1_780_000_000_000L,
        bankName = bank,
        currency = "INR",
    )

    private companion object {
        const val BODY = "Paid INR 50.00 at Juice Bar"
    }
}
