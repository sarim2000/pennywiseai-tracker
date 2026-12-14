package com.pennywiseai.tracker.aiaccess

import android.content.Context
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.GoalRules
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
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
import java.time.LocalDateTime

private const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"

/** Verifies write tools, Review vs Direct mode gating, Demo Mode guard, Freeze guard, and NEEDS/WANTS sync. */
class AiToolsForkGuardsTest {
    private val transactions = mockk<TransactionRepository>(relaxed = true)
    private val tags = mockk<TagRepository>(relaxed = true)
    private val categories = mockk<CategoryRepository>(relaxed = true)
    private val mappings = mockk<MerchantMappingRepository>(relaxed = true)
    private val aliases = mockk<MerchantAliasRepository>(relaxed = true)
    private val rules = mockk<RuleRepository>(relaxed = true)
    private val budgets = mockk<BudgetGroupRepository>(relaxed = true)
    private val goals = mockk<GoalRepository>(relaxed = true)
    private val preferences = mockk<UserPreferencesRepository>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>()
    private val demoModeManager = mockk<DemoModeManager>()
    private val writeAllowed = MutableStateFlow(true)
    private val writeMode = MutableStateFlow(AiWriteMode.DIRECT_AUTO_APPLY)
    private val tools: AiTools

    private val cafe = TransactionEntity(
        id = 7L,
        amount = BigDecimal("120"),
        merchantName = "Third Wave Coffee",
        category = "Others",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 10, 5, 12, 0),
        transactionHash = "h7",
        currency = "INR",
    )

    init {
        val access = mockk<AiWriteAccess> {
            every { allowed } returns writeAllowed
            every { mode } returns writeMode
        }
        val appContext = mockk<Context>(relaxed = true)
        val budgetsGoals = AiBudgetsGoals(budgets, goals, categories, preferences, database, appContext)
        val applyUseCase = ApplyRulesToPastTransactionsUseCase(
            transactions, rules, RuleEngine(), tags, mockk(relaxed = true), categories
        )
        tools = AiTools(
            transactions = transactions,
            balances = mockk(relaxed = true),
            subscriptions = mockk(relaxed = true),
            links = mockk(relaxed = true),
            locations = mockk(relaxed = true),
            tags = tags,
            trackingOnlyAccountsStore = mockk(relaxed = true),
            ignoredAccountsStore = mockk(relaxed = true),
            budgetRepository = mockk(relaxed = true),
            goalRepository = goals,
            loanRepository = mockk(relaxed = true),
            transactionGroups = mockk(relaxed = true),
            profiles = mockk(relaxed = true),
            recurringTransactions = mockk(relaxed = true),
            categories = categories,
            mappings = mappings,
            aliases = aliases,
            rules = rules,
            applyRulesToPast = applyUseCase,
            database = database,
            writeAccess = access,
            budgetsGoals = budgetsGoals,
            demoModeManager = demoModeManager,
        )
    }

    @Before
    fun setUp() {
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        every { demoModeManager.isDemoActive } returns false
        every { preferences.baseCurrency } returns flowOf("INR")
        every { preferences.unifiedCurrencyMode } returns flowOf(false)
        every { preferences.displayCurrency } returns flowOf("INR")
        every { categories.getAllCategories() } returns flowOf(
            listOf(
                CategoryEntity(name = "Groceries", color = "#5AC85A", defaultTag = "NEEDS"),
                CategoryEntity(name = "Dining", color = "#FC8019", defaultTag = "WANTS"),
                CategoryEntity(name = "Others", color = "#757575", defaultTag = "WANTS"),
            )
        )
        every { categories.getExpenseCategories() } returns categories.getAllCategories()
        coEvery { transactions.getTransactionById(7L) } returns cafe
        coEvery { transactions.isTransactionFrozen(any(), any()) } returns false
        coEvery { transactions.hasSplits(any()) } returns false
        coEvery { tags.getTagNamesForTransaction(any()) } returns listOf("WANTS")
        every { tags.observeAllTagNames() } returns flowOf(listOf("NEEDS", "WANTS"))
        every { budgets.getActiveGroups() } returns flowOf(emptyList())
        every { goals.observeGoals(any()) } returns flowOf(emptyList())
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun call(name: String, json: String = "{}"): Pair<Boolean, JsonObject> = runBlocking {
        val r = tools.call(name, Json.parseToJsonElement(json).jsonObject)
        parseResult(r)
    }

    private fun approve(name: String, json: String): Pair<Boolean, JsonObject> = runBlocking {
        val r = tools.executeApprovedWrite(name, Json.parseToJsonElement(json).jsonObject)
        parseResult(r)
    }

    private fun parseResult(r: JsonObject): Pair<Boolean, JsonObject> {
        val text = r["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val isError = r["isError"]!!.jsonPrimitive.content.toBoolean()
        return isError to if (isError) JsonObject(mapOf("error" to JsonPrimitive(text))) else Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun `refuses direct write when Demo Mode is active`() {
        every { demoModeManager.isDemoActive } returns true
        val (err, out) = call("create_category", """{"name":"Coffee"}""")
        assertTrue(err)
        assertTrue(out["error"]!!.jsonPrimitive.content.contains("Demo mode"))
        coVerify(exactly = 0) { categories.createCategory(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `refuses direct write in review mode but executes when approved locally`() {
        writeAllowed.value = false
        writeMode.value = AiWriteMode.REVIEW_PROPOSALS

        val (directErr, _) = call("create_category", """{"name":"Coffee"}""")
        assertTrue(directErr)

        val (approvedErr, approvedOut) = approve("create_category", """{"name":"Coffee"}""")
        assertFalse(approvedErr)
        assertEquals("Coffee", approvedOut["created"]!!.jsonPrimitive.content)
        coVerify(exactly = 1) { categories.createCategory("Coffee", any(), false, any(), any(), any(), any()) }
    }

    @Test
    fun `refuses update_transactions row in a frozen period`() {
        coEvery { transactions.isTransactionFrozen(cafe, bypassDemo = true) } returns true
        val (err, out) = call("update_transactions", """{"updates":[{"id":"7","category":"Groceries"}]}""")
        assertFalse(err)
        val res = out["results"]!!.jsonArray[0].jsonObject
        assertEquals("refused", res["result"]!!.jsonPrimitive.content)
        assertTrue(res["reason"]!!.jsonPrimitive.content.contains("frozen"))
        coVerify(exactly = 0) { transactions.updateCategory(any(), any()) }
    }

    @Test
    fun `update_transactions preserves mandatory NEEDS_WANTS sync when custom tags replace list`() {
        val (err, out) = call("update_transactions", """{"updates":[{"id":"7","tags":["office"]}]}""")
        assertFalse(err)
        assertEquals("updated", out["results"]!!.jsonArray[0].jsonObject["result"]!!.jsonPrimitive.content)
        coVerify(exactly = 1) { tags.setTagsForTransaction(7L, listOf("office")) }
        coVerify(exactly = 1) { transactions.syncMandatoryCategoryTag(listOf(7L), "Others") }
    }

    @Test
    fun `categorize_merchants syncs mandatory category tags for moved rows`() {
        coEvery { transactions.getMovableMerchantRowIds("BigBasket", "Others", any()) } returns listOf(11L, 12L)
        coEvery { transactions.moveCategory(listOf(11L, 12L), "Others", "Groceries") } returns 2

        val (err, out) = call("categorize_merchants", """{"mappings":[{"merchant":"BigBasket","category":"Groceries"}]}""")
        assertFalse(err)
        assertEquals(2, out["results"]!!.jsonArray[0].jsonObject["past_transactions_moved"]!!.jsonPrimitive.content.toInt())
        coVerify(exactly = 1) { transactions.syncMandatoryCategoryTag(listOf(11L, 12L), "Groceries") }
    }

    @Test
    fun `create_goal works without Pro paywall restriction`() {
        val deadline = LocalDate.now().plusMonths(3).toString()
        coEvery { goals.createGoal(any(), any(), any(), any(), any(), any()) } returns 5L
        val (err, out) = call("create_goal", """{"name":"Emergency","target_amount":"50000","deadline":"$deadline"}""")
        assertFalse(err)
        assertEquals("5", out["id"]!!.jsonPrimitive.content)
        coVerify(exactly = 1) { goals.createGoal("Emergency", BigDecimal("50000"), "INR", LocalDate.parse(deadline), any(), BigDecimal.ZERO) }
    }
}
