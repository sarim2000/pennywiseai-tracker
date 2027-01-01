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
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.events.TransactionEvent
import com.pennywiseai.tracker.data.events.TransactionEvents
import com.pennywiseai.tracker.data.events.TransactionOrigin
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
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
import org.junit.After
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
        scanPreferences = mockk { every { atmCashToWallet } returns kotlinx.coroutines.flow.flowOf(false) },
        transactionEvents = events,
        smsTransferLinker = linker,
        cardBillMatcher = mockk(relaxed = true),
    )

    /** Database transactions open right now, and how many were rolled back by a throw. */
    private var openTransactions = 0
    private var rolledBack = 0

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
            openTransactions++
            try {
                secondArg<suspend () -> Any?>().invoke()
            } catch (e: Exception) {
                rolledBack++
                throw e
            } finally {
                openTransactions--
            }
        }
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
    fun `a balance a bank emailed is named, so an SMS rescan keeps it`() = runBlocking {
        val prefs = mockk<SharedPreferences>(relaxed = true) { every { getString(any(), any()) } returns null }
        every { context.getSharedPreferences(any(), any()) } returns prefs
        coEvery { balances.getLatestBalance(any(), any()) } returns null
        coEvery { balances.insertBalanceUpdate(any(), any(), any(), any(), any(), any(), any(), any()) } returns 1L
        val body = "The available balance in your account ending XX4321 is Rs. INR 1,234.50 as of 21-DEC-26."

        assertTrue(processor.saveBalanceAlert("HDFC EMAIL", body, 1_797_800_000_000))

        coVerify(exactly = 1) {
            balances.insertBalanceUpdate(any(), "4321", any(), any(), any(), AccountBalanceEntity.SOURCE_EMAIL, any(), true)
        }
    }

    @Test
    fun `a saved transaction queues the money-alert check once`() = runBlocking {
        val result = processor.saveParsedTransaction(parsed(balance = null, accountLast4 = null), BODY)

        assertTrue(result.reason, result.success)
        verify(exactly = 1) { alerts.onTransactionSaved() }
        verify(exactly = 0) { alerts.showLowBalance(any()) }
    }

    @Test
    fun `a charge at a bill's new price says which bill, for the alert's button`() = runBlocking {
        coEvery { subscriptions.priceChangedSubscriptionFor(any()) } returns
            com.pennywiseai.tracker.data.database.entity.SubscriptionEntity(
                id = 7, merchantName = "Synthetic Stream", amount = BigDecimal("130"), nextPaymentDate = null,
            )

        val result = processor.saveParsedTransaction(parsed(balance = null, accountLast4 = null), BODY)

        assertEquals(SmsTransactionProcessor.PriceChange(7, "Synthetic Stream", BigDecimal("130")), result.priceChange)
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
    fun `the row and its balance commit together, and the alert waits for the commit`() = runBlocking {
        val openAt = mutableMapOf<String, Int>()
        stubBalanceWrite(before = BigDecimal("900"))
        coEvery { transactions.insertTransaction(any()) } answers { openAt["row"] = openTransactions; 42L }
        coEvery { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) } answers {
            openAt["balance"] = openTransactions
            arg<(BigDecimal?) -> AccountBalanceEntity>(4).invoke(BigDecimal("900"))
        }
        every { alerts.showLowBalance(any()) } answers { openAt["alert"] = openTransactions }

        assertTrue(processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY).success)

        assertEquals(mapOf("row" to 1, "balance" to 1, "alert" to 0), openAt)
        coVerify(exactly = 1) { database.withTransaction(any<suspend () -> Any?>()) }
    }

    @Test
    fun `a balance that fails to save rolls the row back and reports the message as failed`() = runBlocking {
        stubBalanceWrite(before = BigDecimal("900"))
        coEvery { balances.insertSmsTransactionBalance(any(), any(), any(), any(), any()) } throws
            IllegalStateException("disk full")

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)

        assertTrue("worth trying again", result.failed && !result.settled)
        assertEquals(1, rolledBack)
        verify(exactly = 0) { alerts.onTransactionSaved() }
        verify(exactly = 0) { alerts.showLowBalance(any()) }
        verify(exactly = 0) { widgets.refresh() }
    }

    @Test
    fun `an app's second notification of one payment is booked, one with its own reference isn't`() = runBlocking {
        fun text(ref: Int) = "PKR 500.00 sent to DEMO RECIPIENT A/C *9901 via IBFT from FBL A/C *1234 on 06-FEB-2026 02:22 PM Ref # $ref."
        val sender = "FaysalBank"
        val at = 1_780_000_000_000L
        val saved = com.pennywiseai.parser.core.bank.BankParserFactory.getParsers(sender)
            .firstNotNullOf { it.parse(text(960855), sender, at) }.toEntity()
        coEvery { transactions.getTransactionByAmountAndDate(any(), any(), any()) } returns listOf(saved)

        assertTrue(processor.isNotificationBooked(sender, text(960855), at + 60_000))
        assertFalse(processor.isNotificationBooked(sender, text(960856), at + 60_000))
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
        coEvery { balances.settleManualBalance(any(), any(), any()) } returns Unit

        val result = processor.saveParsedTransaction(parsed(balance = BigDecimal("400")), BODY)
        assertTrue(result.reason, result.success)
        coVerify(exactly = 1) { database.withTransaction(any<suspend () -> Any?>()) }
        // Pinned before the insert, or the recompute would absorb this row; an SMS
        // balance written behind the wallet's MANUAL row would never show (#1394).
        coVerifyOrder {
            balances.ensureManualOpening("Cash", wallet)
            transactions.insertTransaction(any())
            balances.settleManualBalance("Cash", wallet, any())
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

    /** A card the user marked Credit; its account owes [owed], or has no row yet when null. */
    private fun markedCreditCard(owed: BigDecimal?): io.mockk.CapturingSlot<AccountBalanceEntity> {
        coEvery { cards.getCard(bank, account) } returns CardEntity(cardLast4 = account, cardType = CardType.CREDIT, bankName = bank)
        coEvery { cards.updateCardBalance(any(), any(), any(), any()) } returns Unit
        coEvery { transactions.clearBalanceAfter(any()) } returns Unit
        coEvery { balances.getLatestBalance(bank, account) } returns owed?.let {
            AccountBalanceEntity(
                bankName = bank, accountLast4 = account, balance = it,
                timestamp = LocalDateTime.of(2026, 1, 1, 9, 0), currency = "INR",
                isCreditCard = true, accountType = "CREDIT",
            )
        }
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(owed).also { saved.captured = it }
        }
        return saved
    }

    private fun cardSms(type: TransactionType = TransactionType.EXPENSE) =
        parsed(balance = BigDecimal("8900")).copy(type = type, isFromCard = true)

    @Test
    fun `a debit-style SMS on a card marked Credit raises what is owed by the amount, not to the stated balance`() = runBlocking {
        val saved = markedCreditCard(owed = BigDecimal("1000"))

        val result = processor.saveParsedTransaction(cardSms(), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(BigDecimal("1050"), saved.captured.balance)
        assertTrue(saved.captured.isCreditCard)
        coVerify(exactly = 1) { transactions.clearBalanceAfter(42L) }
    }

    @Test
    fun `a debit-style SMS opens a new account for a card marked Credit at the amount owed`() = runBlocking {
        // After "delete all transactions": no account row, the cards table still says Credit.
        val saved = markedCreditCard(owed = null)

        processor.saveParsedTransaction(cardSms(), BODY)

        assertEquals(BigDecimal("50"), saved.captured.balance)
        assertTrue(saved.captured.isCreditCard)
        coVerify(exactly = 1) { transactions.clearBalanceAfter(42L) }
    }

    @Test
    fun `a refund SMS on a card marked Credit lowers what is owed by the amount`() = runBlocking {
        val saved = markedCreditCard(owed = BigDecimal("1000"))

        processor.saveParsedTransaction(cardSms(TransactionType.INCOME), BODY)

        assertEquals(BigDecimal("950"), saved.captured.balance)
        coVerify(exactly = 1) { transactions.clearBalanceAfter(42L) }
    }

    @Test
    fun `a balance-less credit-card refund creates a credit card and keeps its last balance`() = runBlocking {
        // First SMS ever for this card, and it is a refund: INCOME, no balance stated.
        coEvery { cards.getCard(bank, account) } returns null
        val creditSlot = slot<Boolean>()
        coEvery { cards.findOrCreateCard(any(), any(), capture(creditSlot)) } returns
            CardEntity(cardLast4 = account, cardType = CardType.CREDIT, bankName = bank)
        coEvery { cards.updateCardBalance(any(), any(), any(), any()) } returns Unit
        coEvery { balances.getLatestBalance(bank, account) } returns AccountBalanceEntity(
            bankName = bank, accountLast4 = account, balance = BigDecimal("1000"),
            timestamp = LocalDateTime.of(2026, 1, 1, 9, 0), currency = "INR",
            isCreditCard = true, accountType = "CREDIT",
        )
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(BigDecimal("1000")).also { saved.captured = it }
        }
        val refundBody = "Refund initiated: Amt: Rs.50.00 on HDFC Bank Credit Card 4321."
        val refund = parsed(balance = null).copy(
            type = TransactionType.INCOME, isFromCard = true, smsBody = refundBody,
        )

        val result = processor.saveParsedTransaction(refund, refundBody)

        assertTrue(result.reason, result.success)
        assertTrue(creditSlot.captured)
        assertEquals(BigDecimal("950"), saved.captured.balance)
        coVerify(exactly = 0) { cards.updateCardBalance(any(), any(), any(), any()) }
    }

    @Test
    fun `a refund naming the credit card after a lookalike merchant still creates a credit card`() = runBlocking {
        coEvery { cards.getCard(bank, account) } returns null
        val creditSlot = slot<Boolean>()
        coEvery { cards.findOrCreateCard(any(), any(), capture(creditSlot)) } returns
            CardEntity(cardLast4 = account, cardType = CardType.CREDIT, bankName = bank)
        coEvery { cards.updateCardBalance(any(), any(), any(), any()) } returns Unit
        coEvery { balances.getLatestBalance(bank, account) } returns AccountBalanceEntity(
            bankName = bank, accountLast4 = account, balance = BigDecimal("1000"),
            timestamp = LocalDateTime.of(2026, 1, 1, 9, 0), currency = "INR",
            isCreditCard = true, accountType = "CREDIT",
        )
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(BigDecimal("1000")).also { saved.captured = it }
        }
        val body = "The transaction from CREDIT CARD SERVICES with EGP 50.00 on your credit card#4321 has been refunded."
        val refund = parsed(balance = null).copy(
            type = TransactionType.INCOME, isFromCard = true, smsBody = body,
        )

        val result = processor.saveParsedTransaction(refund, body)

        assertTrue(result.reason, result.success)
        assertTrue(creditSlot.captured)
        assertEquals(BigDecimal("950"), saved.captured.balance)
    }

    @Test
    fun `a debit charge at a merchant named like a credit card stays a debit card`() = runBlocking {
        coEvery { cards.getCard(bank, account) } returns null
        val creditSlot = slot<Boolean>()
        coEvery { cards.findOrCreateCard(any(), any(), capture(creditSlot)) } returns
            CardEntity(cardLast4 = account, cardType = CardType.DEBIT, bankName = bank)
        coEvery { cards.updateCardBalance(any(), any(), any(), any()) } returns Unit
        coEvery { balances.getLatestBalance(bank, account) } returns null
        val saved = slot<AccountBalanceEntity>()
        coEvery { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(null).also { saved.captured = it }
        }
        val body = "Your debit card ending with#4321 was charged at CREDIT CARD SERVICES"
        val charge = parsed(balance = null).copy(
            type = TransactionType.EXPENSE, isFromCard = true, smsBody = body,
        )

        val result = processor.saveParsedTransaction(charge, body)

        assertTrue(result.reason, result.success)
        assertFalse(creditSlot.captured)
        assertFalse(saved.captured.isCreditCard)
        assertEquals(BigDecimal("-50"), saved.captured.balance)
    }

    @Test
    fun `a refund to a card named Debit or Credit Card stays a debit card`() = runBlocking {
        coEvery { cards.getCard(bank, account) } returns null
        val creditSlot = slot<Boolean>()
        coEvery { cards.findOrCreateCard(any(), any(), capture(creditSlot)) } returns
            CardEntity(cardLast4 = account, cardType = CardType.DEBIT, bankName = bank)
        coEvery { balances.getLatestBalance(bank, account) } returns null
        coEvery { balances.insertSmsTransactionBalance(bank, account, any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (args[4] as (BigDecimal?) -> AccountBalanceEntity)(null)
        }

        for (body in listOf(
            "Rs.50.00 has been refunded to your Debit/Credit Card XX4321",
            "Rs.50.00 has been refunded to your debit / credit card XX4321",
            "Rs.50.00 has been refunded to your Debit or Credit Card XX4321",
            "Rs.50.00 has been refunded to your Debit Card/Credit Card XX4321",
            "Rs.50.00 has been refunded to your Debit & Credit Card XX4321",
            // A merchant named like a credit card, then the debit card's own label.
            "The transaction from CREDIT CARD SERVICES on your debit card#4321 with EGP 50.00 has been refunded.",
            "Refund of Rs 50 from CREDIT CARD SVCS to Debit Card XX4321",
        )) {
            val refund = parsed(balance = null).copy(
                type = TransactionType.INCOME, isFromCard = true, smsBody = body,
            )

            val result = processor.saveParsedTransaction(refund, body)

            assertTrue(result.reason, result.success)
            assertFalse(body, creditSlot.captured)
        }
    }

    @Test
    fun `a card SMS the parser typed CREDIT keeps its stated balance`() = runBlocking {
        val saved = markedCreditCard(owed = BigDecimal("1000"))

        processor.saveParsedTransaction(cardSms(TransactionType.CREDIT), BODY)

        assertEquals(BigDecimal("8900"), saved.captured.balance)
        coVerify(exactly = 0) { transactions.clearBalanceAfter(any()) }
    }

    @Test
    fun `a savings account SMS keeps its stated balance on the account and the row`() = runBlocking {
        val saved = stubBalanceWrite(BigDecimal("1000"))
        val stored = slot<TransactionEntity>()
        coEvery { transactions.insertTransaction(capture(stored)) } returns 42L

        processor.saveParsedTransaction(parsed(balance = BigDecimal("950")), BODY)

        assertEquals(BigDecimal("950"), saved.captured.balance)
        assertEquals(BigDecimal("950"), stored.captured.balanceAfter)
        coVerify(exactly = 0) { transactions.clearBalanceAfter(any()) }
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

    @Test
    fun `a saved SMS is settled inside the save's lock, and a failed settle doesn't fail the save`() = runBlocking {
        stubBalanceWrite(before = BigDecimal("900"))
        var lockedDuringSettle = false
        coEvery { linker.settleLocked(any(), any()) } answers {
            lockedDuringSettle = BankAccountMergeStore.mutationMutex.isLocked
            throw IllegalStateException("settle failed")
        }

        val result = processor.saveParsedTransaction(parsed(balance = null), BODY)

        assertTrue(result.reason, result.success)
        assertEquals(42L, result.transactionId)
        assertTrue(lockedDuringSettle)
        assertFalse(BankAccountMergeStore.mutationMutex.isLocked)
        coVerify(exactly = 1) { linker.settleLocked(42L, any()) }
    }

    /** The account sits at [before] with a threshold; captures the row the processor saves. */
    private fun stubBalanceWrite(before: BigDecimal): io.mockk.CapturingSlot<AccountBalanceEntity> {
        val existing = AccountBalanceEntity(
            bankName = bank,
            accountLast4 = account,
            balance = before,
            timestamp = LocalDateTime.of(2026, 1, 1, 9, 0),
            currency = "INR",
            lowBalanceThreshold = threshold,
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
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
        const val BODY = "Paid INR 50.00 at Juice Bar"
    }
}
