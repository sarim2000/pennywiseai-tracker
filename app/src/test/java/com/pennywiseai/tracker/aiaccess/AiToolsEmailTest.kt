package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.RefundLinkEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.email.EmailDerivedData
import com.pennywiseai.tracker.data.email.EmailGuard
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupSpendingRaw
import com.pennywiseai.tracker.data.repository.BudgetSummaryProvider
import com.pennywiseai.tracker.data.repository.BudgetWindow
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.GoalDetail
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.WindowSpending
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.usecase.ApplyRulesToPastTransactionsUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

private const val ROOM_COMPAT_EMAIL = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/**
 * Google's Limited Use rules: nothing read or worked out from the user's email may reach the relay.
 * Every read and every counting write runs over a ledger where the email's amounts and names are
 * unmistakable ("Emailshop", 7777), and none may show up in any answer.
 */
class AiToolsEmailTest {
    private val today = LocalDate.now()
    private val transactions = mockk<TransactionRepository>(relaxed = true)
    private val balances = mockk<AccountBalanceRepository>(relaxed = true)
    private val subscriptions = mockk<SubscriptionRepository>(relaxed = true)
    private val categories = mockk<CategoryRepository>(relaxed = true)
    private val budgets = mockk<BudgetGroupRepository>(relaxed = true)
    private val goals = mockk<GoalRepository>(relaxed = true)
    private val rules = mockk<RuleRepository>(relaxed = true)
    private val tags = mockk<TagRepository>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>()
    private val email = mockk<EmailDerivedData>()
    private val tools: AiTools

    private fun row(id: Long, merchant: String, amount: String, sender: String? = "AD-HDFCBK", hash: String = "h$id") = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = merchant, category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = today.atTime(12, 0), smsSender = sender,
        bankName = "HDFC Bank", accountNumber = "1234", transactionHash = hash, currency = "INR",
    )

    private val sms = row(1, "Smsshop", "100")
    private val fromBank = row(2, "Emailshop", "7777", sender = "HDFC EMAIL").copy(transferPairId = "p")
    private val fromAdded = row(3, "Emailshop two", "7778", sender = "alerts@bank.example")
    private val gone = row(4, "Emailshop gone", "7779", sender = "HDFC EMAIL").copy(isDeleted = true)
    private val manual = row(5, "Cash lunch", "40", sender = null)
    private val copy = row(6, "emailshop", "7777.00", sender = null)
    private val copyOfDeleted = row(7, "Emailshop gone", "7779", sender = null)
    private val adjustment = row(8, "Balance adjustment", "7770", sender = null, hash = "manual_balance_adjustment_1")
    private val subPaid = row(9, "Emailsub", "7771", sender = null, hash = "subpay-1-2026-12-01")
    private val pairedLeg = row(10, "Paired", "7772").copy(transferPairId = "p")
    // An SMS purchase of 200 that an email's refund paid 30 of, and an SMS's refund 20.
    private val refunded = row(11, "Refunded shop", "200").copy(refundedTotal = BigDecimal("50"))
    private val all = listOf(sms, fromBank, fromAdded, gone, manual, copy, copyOfDeleted, adjustment, subPaid, pairedLeg, refunded)
    private val seen = setOf("1", "5", "11")

    private val guard = EmailGuard(
        used = true, emailRows = listOf(fromBank, fromAdded, gone),
        refundLinks = listOf(
            RefundLinkEntity(purchaseId = 11, refundId = 2, amount = BigDecimal("30")),
            RefundLinkEntity(purchaseId = 11, refundId = 1, amount = BigDecimal("20")),
        ),
    )

    init {
        val gate = mockk<EntitlementGate> { every { isProEntitled } returns MutableStateFlow(true) }
        val access = mockk<AiWriteAccess> { every { allowed } returns MutableStateFlow(true) }
        val prefs = mockk<CurrencyPreferences> {
            every { baseCurrency } returns flowOf("INR")
            every { unifiedCurrencyMode } returns flowOf(true)
            every { displayCurrency } returns flowOf("INR")
        }
        val conversion = mockk<CurrencyConversionService> {
            coEvery { convertAmountOrNull(any(), any(), any(), any()) } answers { firstArg() }
            every { getAllRatesFlow() } returns flowOf(emptyList())
        }
        val planning = AiBudgetsGoals(BudgetSummaryProvider(budgets, prefs, conversion), budgets, goals, categories, prefs, gate, database, mockk(relaxed = true), email)
        val applyRules = ApplyRulesToPastTransactionsUseCase(transactions, rules, RuleEngine(), tags, mockk(relaxed = true), database)
        tools = AiTools(
            transactions, balances, subscriptions, gate, categories, mockk(relaxed = true), mockk(relaxed = true),
            tags, rules, applyRules, database, access, mockk(relaxed = true), planning, email,
        )
    }

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT_EMAIL)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        coEvery { email.guard() } returns guard
        every { transactions.getTransactionsBetweenDates(any<LocalDate>(), any<LocalDate>()) } returns flowOf(all.filterNot { it.isDeleted })
        coEvery { transactions.getTransactionById(any()) } answers { all.firstOrNull { it.id == firstArg<Long>() } }
        coEvery { transactions.getMovableMerchantRowIds(any(), any(), any()) } returns all.filterNot { it.isDeleted }.map { it.id }
        coEvery { transactions.getByIds(any()) } answers { all.filter { it.id in firstArg<List<Long>>() } }
        coEvery { transactions.moveCategory(any(), any(), any()) } answers { firstArg<List<Long>>().size }
        coEvery { transactions.countLiveTransactions() } returns all.size
        coEvery { transactions.maxLiveTransactionId() } returns all.maxOf { it.id }
        coEvery { transactions.getTransactionsPageAfter(any(), any(), any()) } answers { all.filter { it.id > firstArg<Long>() } }
        every { tags.observeTransactionTagNames() } returns flowOf(emptyMap())
        every { tags.observeAllTagNames() } returns flowOf(emptyList())
        every { categories.getAllCategories() } returns flowOf(listOf(CategoryEntity(name = "Others", color = "#fff"), CategoryEntity(name = "Dining", color = "#fff")))
        every { categories.getVisibleCategories() } returns flowOf(listOf(CategoryEntity(name = "Dining", color = "#fff")))
        every { rules.getAllRules() } returns flowOf(emptyList())
        every { balances.getAllLatestBalances() } returns flowOf(
            listOf(AccountBalanceEntity(bankName = "HDFC Bank", accountLast4 = "1234", balance = BigDecimal("7777"), timestamp = LocalDateTime.now()))
        )
        every { subscriptions.getActiveSubscriptions() } returns flowOf(
            listOf(SubscriptionEntity(merchantName = "Emailsub", amount = BigDecimal("7771"), nextPaymentDate = today))
        )
        val window = BudgetWindow(today.withDayOfMonth(1), today.withDayOfMonth(1).plusMonths(1).minusDays(1), 30)
        val budget = BudgetWithCategories(
            BudgetEntity(id = 1, name = "All", limitAmount = BigDecimal("9000"), periodType = BudgetPeriodType.MONTHLY, startDate = window.start, endDate = window.end),
            emptyList(),
        )
        every { budgets.getGroupSpendingAllCurrencies(any(), any(), any()) } returns flowOf(
            BudgetGroupSpendingRaw(
                budgetsWithCategories = listOf(budget),
                windowedSpend = listOf(WindowSpending(1, window, listOf(TransactionWithSplits(fromBank, emptyList())))),
                daysElapsed = 1, daysRemaining = 1, today = today, globalStartDay = 1, isCurrentMonth = true,
                currentWindows = mapOf(1L to window), parentOf = emptyMap(),
            )
        )
        val linked = GoalEntity(id = 1, name = "Linked", targetAmount = BigDecimal("7000"), dueDate = today.plusDays(9))
        val own = GoalEntity(id = 2, name = "Own", targetAmount = BigDecimal("9000"), dueDate = today.plusDays(9))
        val deposits = mapOf(
            1L to listOf(GoalContributionEntity(goalId = 1, amount = BigDecimal("7777"), transactionId = 2)),
            2L to listOf(GoalContributionEntity(goalId = 2, amount = BigDecimal("60"))),
        )
        val details = listOf(linked, own).map { GoalDetail(GoalRules.progress(it, deposits.getValue(it.id), today), deposits.getValue(it.id)) }
        every { goals.observeGoals(any()) } returns flowOf(details.map { it.progress })
        every { goals.observeGoalDetails(any()) } returns flowOf(details)
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT_EMAIL)

    private fun raw(name: String, json: String = "{}"): String = runBlocking {
        tools.call(name, Json.parseToJsonElement(json).jsonObject)["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
    }

    private fun out(name: String, json: String = "{}") = Json.parseToJsonElement(raw(name, json)).jsonObject

    private val range = """"from":"${today.minusDays(5)}","to":"$today""""
    private val rule = """"name":"All","conditions":[{"field":"AMOUNT","operator":"GREATER_THAN","value":"1"}],"actions":[{"field":"CATEGORY","actionType":"SET","value":"Dining"}]"""

    @Test
    fun `no answer of any reading tool holds anything from email`() {
        val answers = listOf(
            raw("search_transactions", "{$range}"),
            raw("search_transactions", """{$range,"query":"emailshop"}"""),
            raw("list_accounts"), raw("list_subscriptions"), raw("list_budgets"), raw("list_goals"),
            raw("list_categories"), raw("list_rules"),
        ) + listOf("category", "merchant", "month", "day", "account", "month_category").map { raw("spending_summary", """{$range,"group_by":"$it"}""") }
        answers.forEach { a ->
            assertFalse(a, a.contains("emailshop", ignoreCase = true) || a.contains("Emailsub") || a.contains("777"))
        }
    }

    @Test
    fun `transactions of its own still come through, and the note gives no count`() {
        val search = out("search_transactions", "{$range}")
        assertEquals(seen, search["transactions"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet())
        assertEquals("3", search["total_matches"]!!.jsonPrimitive.content)
        assertFalse(search["not_included"]!!.jsonPrimitive.content.any { it.isDigit() })
        // 100 + 40 + (200 less the SMS's 20; the email's 30 isn't taken off).
        val total = out("spending_summary", "{$range}")["grand_total"]!!.jsonArray.single().jsonObject
        assertEquals("320.00", total["amount"]!!.jsonPrimitive.content)
    }

    @Test
    fun `figures email may have moved are withheld with a reason, not shown as empty`() {
        for ((tool, list) in listOf("list_accounts" to "accounts", "list_subscriptions" to "subscriptions")) {
            val o = out(tool)
            assertTrue(o[list]!!.jsonArray.isEmpty())
            assertTrue("not_included" in o)
        }
        val budgetList = out("list_budgets")
        val b = budgetList["budgets"]!!.jsonArray.single().jsonObject
        assertEquals("9000.00", b["limit"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        for (k in listOf("spent", "remaining", "effective_limit", "carried_in", "some_spending_not_counted")) assertFalse(k, k in b)
        assertTrue("not_included" in budgetList)
        val (linked, own) = out("list_goals")["goals"]!!.jsonArray.map { it.jsonObject }.sortedBy { it["id"]!!.jsonPrimitive.content }
        for (k in listOf("saved", "status", "past_deadline")) assertFalse(k, k in linked)
        assertEquals("60.00", own["saved"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        // "Linked" is reached, which would sort it last and so give its status away.
        assertEquals(listOf("Linked", "Own"), out("list_goals")["goals"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
    }

    @Test
    fun `an email row can't be changed or told apart from one that doesn't exist`() {
        val r = out("update_transactions", """{"updates":[{"id":"2","tags":["a"]},{"id":"6","tags":["a"]},{"id":"404","tags":["a"]}]}""")
        assertEquals(setOf("not found"), r["results"]!!.jsonArray.map { it.jsonObject["reason"]!!.jsonPrimitive.content }.toSet())
        coVerify(exactly = 0) { tags.setTagsForTransaction(any(), any()) }
    }

    @Test
    fun `rules and merchant moves neither count nor touch email rows`() {
        assertEquals("3", out("preview_rule", """{$rule,"apply_to_past":"all"}""")["past_transactions_would_update"]!!.jsonPrimitive.content)
        assertEquals("3", out("preview_rule", """{$rule,"apply_to_past":"uncategorized"}""")["past_transactions_would_update"]!!.jsonPrimitive.content)
        assertEquals("3", out("create_rule", """{$rule,"apply_to_past":"all"}""")["past_transactions_updated"]!!.jsonPrimitive.content)
        coVerify(exactly = 3) { transactions.updateTransaction(match { it.id.toString() in seen }) }
        coVerify(exactly = 0) { transactions.updateTransaction(match { it.id.toString() !in seen }) }
        val moved = out("categorize_merchants", """{"mappings":[{"merchant":"Emailshop","category":"Dining"}]}""")
        assertEquals("3", moved["results"]!!.jsonArray.single().jsonObject["past_transactions_moved"]!!.jsonPrimitive.content)
        coVerify { transactions.moveCategory(listOf(1L, 5L, 11L), "Others", "Dining") }
    }

    @Test
    fun `an email booked while a call runs is still left out`() {
        // The guard was read before the row landed: its sender alone gives it away.
        coEvery { email.guard() } returns EmailGuard(used = true, emailRows = emptyList())
        val a = raw("search_transactions", "{$range}")
        assertFalse(a, "\"2\"" in a || "\"3\"" in a)
    }

    @Test
    fun `after every transaction is deleted, balances stay withheld`() {
        coEvery { email.guard() } returns EmailGuard(used = true, emailRows = emptyList())
        assertTrue(out("list_accounts")["accounts"]!!.jsonArray.isEmpty())
    }

    @Test
    fun `without email reading nothing changes`() {
        coEvery { email.guard() } returns EmailGuard(used = false, emailRows = emptyList())
        every { transactions.getTransactionsBetweenDates(any<LocalDate>(), any<LocalDate>()) } returns flowOf(listOf(sms, adjustment, subPaid))
        val search = out("search_transactions", "{$range}")
        assertEquals("3", search["total_matches"]!!.jsonPrimitive.content)
        assertFalse("not_included" in search)
        assertEquals(1, out("list_accounts")["accounts"]!!.jsonArray.size)
        assertEquals(1, out("list_subscriptions")["subscriptions"]!!.jsonArray.size)
        assertTrue("spent" in out("list_budgets")["budgets"]!!.jsonArray.single().jsonObject)
    }

    @Test
    fun `every tool is covered here`() {
        // A new tool must be checked for email data, then added to this list and to a test above.
        val source = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "app/src/main/java/com/pennywiseai/tracker/aiaccess/AiTools.kt") }.first { it.exists() }.readText()
        val body = source.substringAfter("val body = when (name) {").substringBefore("else -> return error(")
        val names = Regex("""(?m)^\s+"([a-z_]+)" ->""").findAll(body).map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf(
                "search_transactions", "spending_summary", "list_accounts", "list_subscriptions", "list_categories", "list_rules",
                "list_budgets", "list_goals", "categorize_merchants", "update_transactions", "create_rule", "update_rule", "preview_rule",
                // Answer only with what the caller sent or the user's own names.
                "create_budget", "update_budget", "delete_budget", "create_goal", "update_goal", "delete_goal",
                "set_merchant_aliases", "create_category", "delete_rule",
            ),
            names,
        )
    }
}
