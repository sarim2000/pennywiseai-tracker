package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.BudgetCategoryEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.email.EmailDerivedData
import com.pennywiseai.tracker.data.email.EmailGuard
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.BudgetBucketInput
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupSpendingRaw
import com.pennywiseai.tracker.data.repository.BudgetSummaryProvider
import com.pennywiseai.tracker.data.repository.BudgetWindow
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.GoalDetail
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.data.repository.WindowSpending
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

private const val ROOM_COMPAT_BG = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/** The budget and goal tools through [AiTools.call], over mocked storage and the real [BudgetSummaryProvider]. */
class AiToolsBudgetsGoalsTest {
    private val today = LocalDate.now()
    private val window = BudgetWindow(today.withDayOfMonth(1), today.withDayOfMonth(1).plusMonths(1).minusDays(1), 30)

    private val budgets = mockk<BudgetGroupRepository>(relaxed = true)
    private val goals = mockk<GoalRepository>(relaxed = true)
    private val categories = mockk<CategoryRepository>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>()
    private val widgets = mockk<TransactionWidgets>(relaxed = true)
    private val writeAllowed = MutableStateFlow(true)
    private val email = mockk<EmailDerivedData> { coEvery { guard() } returns EmailGuard(false, emptyList()) }
    private val tools: AiTools

    private val food = BudgetWithCategories(
        BudgetEntity(
            id = 1, name = "Groceries", limitAmount = BigDecimal("500"), periodType = BudgetPeriodType.MONTHLY,
            startDate = window.start, endDate = window.end, monthStartDay = 5, groupType = BudgetGroupType.LIMIT,
        ),
        listOf(BudgetCategoryEntity(budgetId = 1, categoryName = "Food", budgetAmount = BigDecimal("300"))),
    )
    private val target = food.copy(budget = food.budget.copy(id = 2, name = "Nest egg", groupType = BudgetGroupType.TARGET), categories = emptyList())
    private var active = listOf(food, target)
    private val displayCurrency = MutableStateFlow("INR")
    private var goalRows = emptyList<GoalEntity>()

    private fun goal(id: Long, name: String, currency: String = "INR", saved: String = "0", archived: Boolean = false, due: LocalDate = today.plusMonths(6)) =
        GoalEntity(id = id, name = name, targetAmount = BigDecimal("1000"), currency = currency, dueDate = due, alreadySaved = BigDecimal(saved), isArchived = archived)

    private val tripFund = goal(1, "Trip fund", saved = "250")
    private val laptop = goal(2, "Laptop", currency = "USD", saved = "1000")
    private val old = goal(3, "Old plan", archived = true)

    // Spending the Budgets screen counts: a sub-category, a refund given back to the parent, and an excluded row.
    private fun tx(id: Long, amount: String, category: String, type: TransactionType = TransactionType.EXPENSE, refundTo: String? = null) = TransactionWithSplits(
        TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "M", category = category, transactionType = type,
            dateTime = today.atTime(12, 0), currency = "INR", transactionHash = "h$id",
            budgetCategory = refundTo, budgetImpactType = refundTo?.let { BudgetImpactType.DEDUCT_SPENT },
        ),
        emptyList(),
    )

    private val spending = listOf(
        tx(1, "100", "Dining"), // a sub-category of Food
        tx(2, "50", "Food"),
        tx(3, "30", "Refunds", TransactionType.INCOME, refundTo = "Food"),
    )

    init {
        val prefs = mockk<CurrencyPreferences> {
            every { baseCurrency } returns flowOf("INR")
            every { unifiedCurrencyMode } returns flowOf(true)
            every { displayCurrency } returns this@AiToolsBudgetsGoalsTest.displayCurrency
        }
        every { budgets.getGroupSpendingAllCurrencies(any(), any(), any()) } answers {
            flowOf(
                BudgetGroupSpendingRaw(
                    budgetsWithCategories = active,
                    windowedSpend = active.map { WindowSpending(it.budget.id, window, spending) },
                    daysElapsed = 10, daysRemaining = 20, today = today, globalStartDay = 1, isCurrentMonth = true,
                    currentWindows = active.associate { it.budget.id to window },
                    parentOf = mapOf("Dining" to "Food"),
                )
            )
        }
        val conversion = mockk<CurrencyConversionService> {
            // INR is the base; one INR is half a USD.
            coEvery { convertAmountOrNull(any(), any(), any(), any()) } answers {
                if (secondArg<String>() == thirdArg<String>()) firstArg<BigDecimal>() else firstArg<BigDecimal>().multiply(BigDecimal("0.5"))
            }
            every { getAllRatesFlow() } returns flowOf(emptyList())
        }
        val gate = mockk<EntitlementGate> { every { isProEntitled } returns MutableStateFlow(true) }
        val access = mockk<AiWriteAccess> { every { allowed } returns writeAllowed }
        val provider = BudgetSummaryProvider(budgets, prefs, conversion)
        val aiBudgetsGoals = AiBudgetsGoals(provider, budgets, goals, categories, prefs, gate, database, widgets, email)
        tools = AiTools(
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), gate, mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), database, access, widgets, aiBudgetsGoals, email,
        )
    }

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT_BG)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        every { budgets.getActiveGroups() } answers { flowOf(active) }
        coEvery { budgets.createGroup(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns 9L
        every { categories.getExpenseCategories() } returns flowOf(listOf(CategoryEntity(name = "Food", color = "#fff"), CategoryEntity(name = "Travel", color = "#fff")))
        goalRows = listOf(tripFund, laptop, old)
        every { goals.observeGoals(any()) } answers { flowOf(goalRows.map { GoalRules.progress(it, emptyList(), today) }) }
        every { goals.observeGoalDetails(any()) } answers { flowOf(goalRows.map { GoalDetail(GoalRules.progress(it, emptyList(), today), emptyList()) }) }
        coEvery { goals.getGoal(any()) } answers { goalRows.firstOrNull { it.id == firstArg<Long>() } }
        coEvery { budgets.getActiveGroup(any()) } answers { active.firstOrNull { it.budget.id == firstArg<Long>() } }
        coEvery { budgets.updateGroup(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            val id = firstArg<Long>()
            active = active.map {
                if (it.budget.id != id) it else BudgetWithCategories(
                    it.budget.copy(name = secondArg(), limitAmount = arg<BigDecimal?>(6) ?: it.budget.limitAmount),
                    arg<List<BudgetBucketInput>>(4).map { b -> BudgetCategoryEntity(budgetId = id, categoryName = b.name, budgetAmount = b.amount, matchType = b.matchType) },
                )
            }
        }
        coEvery { goals.canCreateGoal(any(), any()) } returns true
        coEvery { goals.createGoal(any(), any(), any(), any(), any(), any()) } returns 5L
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT_BG)

    private fun call(name: String, json: String = "{}"): Pair<Boolean, JsonObject> = runBlocking {
        val r = tools.call(name, Json.parseToJsonElement(json).jsonObject)
        val text = r["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val isError = r["isError"]!!.jsonPrimitive.content.toBoolean()
        isError to if (isError) JsonObject(mapOf("error" to JsonPrimitive(text))) else Json.parseToJsonElement(text).jsonObject
    }

    private fun ok(name: String, json: String = "{}") = call(name, json).let { (err, out) -> assertFalse(out.toString(), err); out }
    private fun refused(name: String, json: String = "{}") = call(name, json).let { (err, out) ->
        assertTrue(out.toString(), err)
        out["error"]!!.jsonPrimitive.content
    }

    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    // ---- list_budgets ----

    @Test
    fun `a limited budget says what it counts, and an edit leaves that alone`() {
        val scope = BudgetScope(accountKeys = setOf("Test Bank_0001"))
        active = active.map { it.copy(budget = it.budget.withScope(scope), categories = emptyList()) }
        val listed = ok("list_budgets")["budgets"]!!.jsonArray[0].jsonObject
        assertEquals("false", listed.str("includes_all_spending"))
        assertEquals("Test Bank ••0001", listed["only_counts_spending_from"]!!.jsonObject["accounts"]!!.jsonArray.single().jsonPrimitive.content)

        coEvery { email.guard() } returns EmailGuard(true, emptyList())
        val withheld = ok("list_budgets")
        assertFalse("0001" in withheld.toString())
        assertEquals("false", withheld["budgets"]!!.jsonArray[0].jsonObject.str("includes_all_spending"))

        ok("update_budget", """{"id":"1","limit":700}""")
        // Null keeps the stored accounts: BudgetScopeTest checks that against the database.
        coVerify { budgets.updateGroup(1, any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), scope = null) }
    }

    @Test
    fun `list_budgets tags every amount with its currency and counts spend as the Budgets screen does`() {
        val out = ok("list_budgets")
        val b = out["budgets"]!!.jsonArray[0].jsonObject
        assertEquals("1", b.str("id"))
        assertEquals("Groceries", b.str("name"))
        assertEquals("monthly", b.str("period"))
        assertEquals("limit", b.str("kind"))
        assertEquals("500.00", b["limit"]!!.jsonObject.str("amount"))
        assertEquals("INR", b["limit"]!!.jsonObject.str("currency"))
        // 100 (sub-category, rolled up into Food) + 50, less the 30 refund given back to Food.
        assertEquals("120.00", b["spent"]!!.jsonObject.str("amount"))
        assertEquals("INR", b["spent"]!!.jsonObject.str("currency"))
        assertEquals("380.00", b["remaining"]!!.jsonObject.str("amount"))
        val line = b["categories"]!!.jsonArray[0].jsonObject
        assertEquals("Food", line.str("name"))
        assertEquals("INR", line["spent"]!!.jsonObject.str("currency"))
        assertEquals("target", out["budgets"]!!.jsonArray[1].jsonObject.str("kind"))
    }

    // ---- create_budget ----

    @Test
    fun `a category limit of zero is accepted, as list_budgets shows a category with no share`() {
        val out = ok("create_budget", """{"name":"Zero share","limit":"100","categories":[{"name":"travel","limit":"0"}]}""")
        assertEquals("9", out.str("id"))
    }

    @Test
    fun `create_budget goes through createGroup with the screen's defaults`() {
        val out = ok("create_budget", """{"name":" Travel ","limit":"1500.50","categories":[{"name":"travel","limit":"200"}]}""")
        assertEquals("9", out.str("id"))
        assertEquals("INR", out["limit"]!!.jsonObject.str("currency"))
        coVerify {
            budgets.createGroup(
                name = "Travel", groupType = BudgetGroupType.LIMIT, color = "#1565C0", currency = "INR",
                buckets = listOf(BudgetBucketInput("Travel", BigDecimal("200"))), displayOrder = any(),
                limitAmount = BigDecimal("1500.50"), periodType = BudgetPeriodType.MONTHLY, weekStartDay = null,
                monthStartDay = null, startDate = null, endDate = null, rollover = false,
            )
        }
        coVerify { widgets.refresh() }
    }

    @Test
    fun `create_budget maps Investments to the type line and weekly options through`() {
        ok("create_budget", """{"name":"Invest","limit":"900","period":"weekly","week_start_day":3,"rollover":true,"categories":[{"name":"investments"}]}""")
        coVerify {
            budgets.createGroup(
                name = "Invest", groupType = any(), color = any(), currency = any(),
                buckets = listOf(BudgetBucketInput("Investments", BigDecimal.ZERO, "INVESTMENT")), displayOrder = any(),
                limitAmount = any(), periodType = BudgetPeriodType.WEEKLY, weekStartDay = 3, monthStartDay = null,
                startDate = null, endDate = null, rollover = true,
            )
        }
    }

    @Test
    fun `create_budget refuses bad input and writes nothing`() {
        val bad = listOf(
            """{"limit":"10"}""", """{"name":"X"}""", """{"name":"X","limit":"-5"}""", """{"name":"X","limit":"0"}""",
            """{"name":"X","limit":"12.345"}""", """{"name":"X","limit":"1e3"}""", """{"name":"X","limit":"1,000"}""",
            """{"name":"X","limit":"abc"}""", """{"name":"X","limit":"10","colour":"red"}""",
            """{"name":"X","limit":"10","period":"yearly"}""", """{"name":"X","limit":"10","week_start_day":2}""",
            """{"name":"X","limit":"10","period":"one_time"}""", """{"name":"X","limit":"10","period":"one_time","start_date":"2026-02-01","end_date":"2026-02-01"}""",
            """{"name":"X","limit":"10","period":"one_time","rollover":true,"start_date":"2026-02-01","end_date":"2026-03-01"}""",
            """{"name":"X","limit":"10","categories":[{"name":"Nope"}]}""", """{"name":"X","limit":"10","categories":[{"name":"Food"},{"name":"food"}]}""",
            """{"name":"Groceries","limit":"10"}""", """{"name":"X","limit":"10","month_start_day":40}""",
        )
        bad.forEach { refused("create_budget", it) }
        coVerify(exactly = 0) { budgets.createGroup(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        assertTrue(refused("create_budget", """{"name":"X","limit":"10","colour":"red"}""").contains("\"colour\" isn't a field"))
        assertTrue(refused("create_budget", """{"name":"X","limit":"12.345"}""").contains("at most 2 decimal places in INR"))
    }

    @Test
    fun `writes are refused while changes are off, and nothing is called`() {
        writeAllowed.value = false
        listOf(
            "create_budget" to """{"name":"X","limit":"10"}""", "update_budget" to """{"id":"1","name":"Y"}""", "delete_budget" to """{"id":"1"}""",
            "create_goal" to """{"name":"X","target_amount":"10"}""", "update_goal" to """{"id":"1","name":"Y"}""", "delete_goal" to """{"id":"1"}""",
        ).forEach { (n, a) -> assertTrue(n, refused(n, a).startsWith("Changes from AI apps are off")) }
        coVerify(exactly = 0) { budgets.deleteGroup(any()) }
        coVerify(exactly = 0) { goals.deleteGoal(any()) }
        coVerify(exactly = 0) { goals.createGoal(any(), any(), any(), any(), any(), any()) }
        // Reads still work.
        ok("list_goals")
        ok("list_budgets")
    }

    // ---- update_budget ----

    @Test
    fun `update_budget changes only the sent fields`() {
        val out = ok("update_budget", """{"id":"1","name":"Food shop"}""")
        assertEquals("Food shop", out.str("updated"))
        coVerify {
            budgets.updateGroup(
                budgetId = 1, name = "Food shop", groupType = BudgetGroupType.LIMIT, color = food.budget.color,
                buckets = listOf(BudgetBucketInput("Food", BigDecimal("300"), null)), currency = "INR",
                limitAmount = BigDecimal("500"), periodType = BudgetPeriodType.MONTHLY, weekStartDay = null, monthStartDay = null,
                startDate = null, endDate = null, rollover = null,
            )
        }
    }

    @Test
    fun `update_budget can replace categories, limit and cadence`() {
        ok("update_budget", """{"id":"1","limit":"650","categories":[],"period":"one_time","start_date":"2026-12-01","end_date":"2026-12-31"}""")
        coVerify {
            budgets.updateGroup(
                budgetId = 1, name = "Groceries", groupType = any(), color = any(), buckets = emptyList(), currency = any(),
                limitAmount = BigDecimal("650"), periodType = BudgetPeriodType.CUSTOM, weekStartDay = null, monthStartDay = null,
                startDate = LocalDate.of(2026, 12, 1), endDate = LocalDate.of(2026, 12, 31), rollover = null,
            )
        }
    }

    @Test
    fun `update_budget refuses unknown ids and fields, empty updates and budgets only the app can edit`() {
        assertTrue(refused("update_budget", """{"id":"99","name":"Y"}""").contains("No budget with id \"99\""))
        assertTrue(refused("update_budget", """{"id":"abc","name":"Y"}""").contains("list_budgets"))
        assertTrue(refused("update_budget", """{"id":"1","color":"red"}""").contains("isn't a field"))
        assertTrue(refused("update_budget", """{"id":"1"}""").startsWith("Nothing to change"))
        assertTrue(refused("update_budget", """{"id":"2","name":"Y"}""").contains("only be changed in PennyWise"))
        assertTrue(refused("update_budget", """{"id":"1","limit":"1.234"}""").contains("decimal places"))
        assertTrue(refused("update_budget", """{"id":"1","rollover":"yes"}""").contains("true or false"))
        assertTrue(refused("update_budget", """{"id":"1","name":"nest egg"}""").contains("already exists"))
        coVerify(exactly = 0) { budgets.updateGroup(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    // ---- delete_budget ----

    @Test
    fun `delete_budget deletes by id and refuses an unknown one`() {
        assertEquals("Groceries", ok("delete_budget", """{"id":"1"}""").str("deleted"))
        coVerify { budgets.deleteGroup(1) }
        assertTrue(refused("delete_budget", """{"id":"99"}""").contains("No budget with id"))
        assertTrue(refused("delete_budget", """{"id":"1","force":true}""").contains("isn't a field"))
        coVerify(exactly = 1) { budgets.deleteGroup(any()) }
    }

    // ---- goals ----

    @Test
    fun `list_goals tags each goal's amounts with the goal's own currency`() {
        val goals = ok("list_goals")["goals"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("Trip fund", "Laptop", "Old plan"), goals.map { it.str("name") })
        val trip = goals[0]
        assertEquals("1", trip.str("id"))
        assertEquals("1000.00", trip["target"]!!.jsonObject.str("amount"))
        assertEquals("INR", trip["target"]!!.jsonObject.str("currency"))
        assertEquals("250.00", trip["saved"]!!.jsonObject.str("amount"))
        assertEquals("active", trip.str("status"))
        assertEquals("USD", goals[1]["saved"]!!.jsonObject.str("currency"))
        assertEquals("reached", goals[1].str("status"))
        assertEquals("archived", goals[2].str("status"))
    }

    @Test
    fun `create_goal goes through createGoal with the screen's defaults`() {
        ok("create_goal", """{"name":"Bike","target_amount":"4000"}""")
        coVerify {
            goals.createGoal(
                name = "Bike", targetAmount = BigDecimal("4000"), currency = "INR", dueDate = today.plusYears(1),
                color = any(), alreadySaved = BigDecimal.ZERO,
            )
        }
        ok("create_goal", """{"name":"Fund","target_amount":"1.5","currency":"usd","deadline":"${today.plusDays(40)}","already_saved":"0.25"}""")
        coVerify {
            goals.createGoal(
                name = "Fund", targetAmount = BigDecimal("1.5"), currency = "USD", dueDate = today.plusDays(40),
                color = any(), alreadySaved = BigDecimal("0.25"),
            )
        }
    }

    @Test
    fun `create_goal refuses bad amounts, currencies, dates, names and unknown fields`() {
        val bad = listOf(
            """{"target_amount":"10"}""", """{"name":"G"}""", """{"name":"G","target_amount":"0"}""", """{"name":"G","target_amount":"-1"}""",
            """{"name":"G","target_amount":"1.234"}""", """{"name":"G","target_amount":"10","currency":"ZZZ"}""",
            """{"name":"G","target_amount":"10","deadline":"$today"}""", """{"name":"G","target_amount":"10","deadline":"soon"}""",
            """{"name":"G","target_amount":"10","already_saved":"-1"}""", """{"name":"G","target_amount":"10","already_saved":"1.234"}""",
            """{"name":"G","target_amount":"10","icon":"x"}""", """{"name":"trip FUND","target_amount":"10"}""",
        )
        bad.forEach { refused("create_goal", it) }
        // A JOD goal has three decimals, not two.
        assertTrue(refused("create_goal", """{"name":"G","target_amount":"1.2345","currency":"JOD"}""").contains("at most 3 decimal places in JOD"))
        coVerify(exactly = 0) { goals.createGoal(any(), any(), any(), any(), any(), any()) }
        ok("create_goal", """{"name":"G","target_amount":"1.234","currency":"JOD"}""")
    }

    @Test
    fun `update_goal changes only the sent fields`() {
        ok("update_goal", """{"id":"1","target_amount":"1200"}""")
        coVerify { goals.updateGoal(tripFund.copy(targetAmount = BigDecimal("1200"))) }
        ok("update_goal", """{"id":"1","name":"Holiday","deadline":"${today.plusDays(90)}"}""")
        coVerify { goals.updateGoal(tripFund.copy(name = "Holiday", dueDate = today.plusDays(90))) }
    }

    @Test
    fun `update_goal refuses unknown ids, fields and empty updates, and passes on the currency lock`() {
        assertTrue(refused("update_goal", """{"id":"99","name":"Y"}""").contains("No goal with id"))
        assertTrue(refused("update_goal", """{"id":"1","already_saved":"5"}""").contains("isn't a field"))
        assertTrue(refused("update_goal", """{"id":"1"}""").startsWith("Nothing to change"))
        assertTrue(refused("update_goal", """{"id":"1","target_amount":"1.234"}""").contains("decimal places"))
        assertTrue(refused("update_goal", """{"id":"1","deadline":"$today"}""").contains("after today"))
        assertTrue(refused("update_goal", """{"id":"1","name":"laptop"}""").contains("already exists"))
        coEvery { goals.updateGoal(any()) } throws IllegalStateException("A goal's currency can't change once it holds money")
        assertTrue(refused("update_goal", """{"id":"1","currency":"USD"}""").contains("can't change once it holds money"))
    }

    @Test
    fun `update_goal keeps a past deadline that is not changed`() {
        val missed = goal(4, "Late", due = today.minusDays(3))
        goalRows = listOf(missed)
        ok("update_goal", """{"id":"4","name":"Later"}""")
        coVerify { goals.updateGoal(missed.copy(name = "Later")) }
        assertEquals("active", ok("list_goals")["goals"]!!.jsonArray[0].jsonObject.str("status"))
        assertEquals("true", ok("list_goals")["goals"]!!.jsonArray[0].jsonObject.str("past_deadline"))
    }

    @Test
    fun `delete_goal deletes by id and refuses an unknown one`() {
        assertEquals("Trip fund", ok("delete_goal", """{"id":"1"}""").str("deleted"))
        coVerify { goals.deleteGoal(1) }
        assertTrue(refused("delete_goal", """{"id":"99"}""").contains("No goal with id"))
    }

    @Test
    fun `in unified mode limits are written back in the stored currency and read back unchanged`() {
        displayCurrency.value = "USD"
        val before = ok("list_budgets")
        val b = before["budgets"]!!.jsonArray[0].jsonObject
        assertEquals("INR", before.str("limit_currency"))
        // Stored figures stay in the base currency; the screen's figures are converted and kept apart.
        assertEquals("500.00", b["limit"]!!.jsonObject.str("amount"))
        assertEquals("INR", b["limit"]!!.jsonObject.str("currency"))
        assertEquals("USD", b["effective_limit"]!!.jsonObject.str("currency"))
        assertEquals("USD", b["spent"]!!.jsonObject.str("currency"))
        assertEquals("USD", b["remaining"]!!.jsonObject.str("currency"))
        val line = b["categories"]!!.jsonArray[0].jsonObject
        assertEquals("300.00", line["limit"]!!.jsonObject.str("amount"))
        assertEquals("INR", line["limit"]!!.jsonObject.str("currency"))
        assertEquals("USD", line["spent"]!!.jsonObject.str("currency"))

        // Send the limits exactly as listed.
        val limit = b["limit"]!!.jsonObject.str("amount")
        val lineLimit = line["limit"]!!.jsonObject.str("amount")
        val out = ok("update_budget", """{"id":"1","limit":"$limit","categories":[{"name":"Food","limit":"$lineLimit"}]}""")
        assertEquals("500.00", out["limit"]!!.jsonObject.str("amount"))
        assertEquals("INR", out["limit"]!!.jsonObject.str("currency"))
        coVerify { budgets.updateGroup(1, any(), any(), any(), listOf(BudgetBucketInput("Food", BigDecimal("300.00"))), "INR", BigDecimal("500.00"), any(), any(), any(), any(), any(), any()) }

        val after = ok("list_budgets")["budgets"]!!.jsonArray[0].jsonObject
        assertEquals(b["limit"], after["limit"])
        assertEquals(line["limit"], after["categories"]!!.jsonArray[0].jsonObject["limit"])
        assertEquals(b["effective_limit"], after["effective_limit"])
    }

    @Test
    fun `update_goal applies the sent fields to the goal as stored when it writes, so an app edit in between is kept`() {
        val archivedMeanwhile = tripFund.copy(isArchived = true, color = "#000000", alreadySaved = BigDecimal("400"))
        coEvery { goals.getGoal(1) } returnsMany listOf(tripFund, archivedMeanwhile)
        ok("update_goal", """{"id":"1","name":"Holiday"}""")
        coVerify { goals.updateGoal(archivedMeanwhile.copy(name = "Holiday")) }
        coVerify(exactly = 0) { goals.updateGoal(tripFund.copy(name = "Holiday")) }
    }

    @Test
    fun `update_budget applies the sent fields to the budget as stored when it writes, so an app edit in between is kept`() {
        val edited = BudgetWithCategories(
            food.budget.copy(limitAmount = BigDecimal("700"), color = "#123456"),
            listOf(BudgetCategoryEntity(budgetId = 1, categoryName = "Travel", budgetAmount = BigDecimal("90"))),
        )
        coEvery { budgets.getActiveGroup(1) } returnsMany listOf(food, edited)
        ok("update_budget", """{"id":"1","name":"Food shop"}""")
        coVerify {
            budgets.updateGroup(
                1, "Food shop", BudgetGroupType.LIMIT, "#123456", listOf(BudgetBucketInput("Travel", BigDecimal("90"), null)), "INR",
                BigDecimal("700"), any(), any(), any(), any(), any(), any(),
            )
        }
    }
}
