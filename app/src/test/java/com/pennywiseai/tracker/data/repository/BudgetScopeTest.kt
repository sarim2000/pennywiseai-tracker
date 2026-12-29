package com.pennywiseai.tracker.data.repository

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.BudgetPreferences
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.navigation.transactionsFor
import com.pennywiseai.tracker.presentation.budgetgroups.categoryRows
import com.pennywiseai.tracker.presentation.home.safeToSpendCap
import com.pennywiseai.tracker.widget.unifiedGroupSpending
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * A budget limited to some accounts or one profile (#1750, #1695), on a real Room database
 * (in-memory, bundled SQLite): the same rows count on every screen, and it never stands in for
 * the user's whole budget.
 */
class BudgetScopeTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val today = LocalDate.now()
    private val ignored = MutableStateFlow(emptySet<String>())
    private val repo = BudgetGroupRepository(
        db.budgetDao(), db.transactionSplitDao(),
        mockk<BudgetPreferences> {
            every { budgetCycleStartDay } returns flowOf(1)
            coEvery { getBudgetCycleStartDay() } returns 1
        },
        db.categoryDao(), mockk<IgnoredAccountsStore> { every { keysFlow } returns ignored },
        db.cardDao(), db.accountBalanceDao(), db.profileDao()
    )
    private val asIs: suspend (String, BigDecimal) -> BigDecimal? = { _, amount -> amount }
    private val conversion = mockk<CurrencyConversionService> {
        coEvery { convertAmountOrNull(any(), any(), any(), any()) } answers { firstArg() }
        every { getAllRatesFlow() } returns flowOf(emptyList())
    }

    @Before
    fun accounts() = runBlocking<Unit> {
        db.profileDao().insertAll(
            listOf(ProfileEntity(1, "Personal", "#000000"), ProfileEntity(2, "Business", "#000000", 1))
        )
        account(BANK, "0001")
        account(BANK, "0002", profile = 2)
        account(CARD_BANK, "3333", credit = true)
        account(WALLET, AccountBalanceEntity.WALLET_ACCOUNT_MARKER, profile = 2)
        card("1111", linkedTo = "0001")
        card("2222", linkedTo = "0002")
    }

    @After
    fun close() = db.close()

    private suspend fun account(bank: String, last4: String, profile: Long = 1, credit: Boolean = false) =
        db.accountBalanceDao().insertBalance(
            AccountBalanceEntity(
                bankName = bank, accountLast4 = last4, balance = BigDecimal.TEN, timestamp = today.atStartOfDay(),
                profileId = profile, isCreditCard = credit
            )
        )

    private suspend fun card(last4: String, linkedTo: String?) =
        db.cardDao().insertCard(CardEntity(cardLast4 = last4, cardType = CardType.DEBIT, bankName = BANK, accountLast4 = linkedTo))

    private var next = 0
    private fun spend(
        amount: String,
        bank: String?,
        account: String?,
        at: LocalDateTime = today.atTime(9, 0),
        profile: Long? = null,
        edit: TransactionEntity.() -> TransactionEntity = { this }
    ) = runBlocking {
        db.transactionDao().insertTransaction(
            TransactionEntity(
                amount = BigDecimal(amount), merchantName = "Shop", category = "Food", transactionType = TransactionType.EXPENSE,
                dateTime = at, currency = "INR", transactionHash = "h${next++}", bankName = bank, accountNumber = account,
                profileId = profile
            ).edit()
        )
    }

    /** One row per account, card, wallet and none, each a power of ten so a total says which were counted. */
    private fun oneOfEach() {
        spend("1", BANK, "0001")
        spend("10", BANK, "1111")
        spend("100", BANK, "0002")
        spend("1000", BANK, "2222")
        spend("10000", CARD_BANK, "3333")
        spend("100000", WALLET, null)
        spend("1000000", null, null)
    }

    private fun create(scope: BudgetScope = BudgetScope(), buckets: List<BudgetBucketInput> = emptyList(), rollover: Boolean = false): Long =
        runBlocking {
            repo.createGroup(
                "Budget", BudgetGroupType.LIMIT, "#000000", "INR", buckets, limitAmount = BigDecimal("5000000"),
                rollover = rollover, scope = scope
            )
        }

    private fun overall(unified: Boolean) = runBlocking {
        val prefs = mockk<CurrencyPreferences> {
            every { baseCurrency } returns flowOf("INR")
            every { unifiedCurrencyMode } returns flowOf(unified)
            every { displayCurrency } returns flowOf("INR")
        }
        BudgetSummaryProvider(repo, prefs, conversion).summary(YearMonth.from(today)).first()
    }

    private fun raw() = runBlocking { repo.getGroupSpendingAllCurrencies(today.year, today.monthValue).first() }
    private fun home() = runBlocking { homeBudgetSummary(raw(), "INR", "INR") { amount, _, _ -> amount } }

    private fun BigDecimal.whole() = stripTrailingZeros().toPlainString()

    /** What budget [id] spent on every surface, which must agree. */
    private fun spentEverywhere(id: Long): String = runBlocking {
        fun BudgetOverallSummary.of() = groups.single { it.group.budget.id == id }.totalActual.whole()
        val budget = repo.getGroupById(id)!!
        val window = resolveBudgetWindow(budget, today, 1)
        val raw = raw()
        val carries = raw.budgetsWithCategories.associate { it.budget.id to raw.carryFor(it, "INR", "INR", asIs) }
        val figures = mapOf(
            "native" to overall(unified = false).of(),
            "unified" to overall(unified = true).of(),
            "home" to home().of(),
            "history" to repo.getBudgetHistoryForMonth(budget, today.year, today.monthValue, "INR").last().spent.whole(),
            "history unified" to repo.getBudgetHistoryForMonth(budget, today.year, today.monthValue, "INR", asIs).last().spent.whole(),
            "breakdown" to repo.getBudgetWindowBreakdown(budget, window, "INR").totalActual.whole(),
        ) + listOf(true, false).associate { own ->
            "widget $own" to unifiedGroupSpending(raw, carries, asIs, { it }, ownWindows = own)
                .single { it.group.budget.id == id }.totalActual.whole()
        }
        assertEquals("every surface agrees: $figures", 1, figures.values.toSet().size)
        figures.values.first()
    }

    /** A purchase on the card, and the bank debit that paid its bill. */
    private fun cardBill(edit: TransactionEntity.() -> TransactionEntity = { this }) {
        spend("100", CARD_BANK, "3333") { copy(transactionType = TransactionType.CREDIT) }
        spend("1000", BANK, "0001") { copy(paysCard = "${CARD_BANK}_3333", category = "Others").edit() }
    }

    @Test
    fun `a budget for all spending counts a card's purchases and not its bill too`() {
        cardBill()
        assertEquals("100", spentEverywhere(create()))
        assertEquals("100", spentEverywhere(create(BudgetScope(profileId = 1))))
        assertEquals("100", spentEverywhere(create(rollover = true)))
    }

    @Test
    fun `a budget that can't see the card's purchases counts its bill`() {
        cardBill()
        assertEquals("1000", spentEverywhere(create(BudgetScope(accountKeys = setOf("${BANK}_0001")))))
        ignored.value = setOf("${CARD_BANK}_3333")
        assertEquals("1000", spentEverywhere(create()))
    }

    @Test
    fun `a card bill follows its card to a new name`() = runBlocking {
        cardBill()
        db.moveScopedBudgets(CARD_BANK, "3333", to = "New Bank" to "4444", merged = true)
        assertEquals(1, db.transactionDao().getAllTransactions().first().count { it.paysCard == "New Bank_4444" })
    }

    @Test
    fun `a card bill counts when the user says so`() {
        cardBill { copy(countsCardBill = true) }
        assertEquals("1100", spentEverywhere(create()))
    }

    @Test
    fun `a payment later turned into a transfer to a loan account counts as its EMI`() {
        cardBill { copy(transactionType = TransactionType.TRANSFER, countsAsSpending = true) }
        assertEquals("1100", spentEverywhere(create()))
    }

    @Test
    fun `a payment later filed as something else counts as that`() {
        cardBill { copy(category = "Rent") }
        assertEquals("1100", spentEverywhere(create()))
    }

    @Test
    fun `a budget for the bill's category counts it`() {
        cardBill()
        assertEquals("1000", spentEverywhere(create(buckets = listOf(BudgetBucketInput("Others", BigDecimal("5000"))))))
    }

    @Test
    fun `a budget with no limit on accounts counts every row, and needs no accounts read`() {
        oneOfEach()
        val id = create()
        assertEquals("1111111", spentEverywhere(id))
        assertNull(overall(unified = false).groups.single().scopeName)
        val food = create(buckets = listOf(BudgetBucketInput("Food", BigDecimal.TEN)))
        assertEquals("1111111", spentEverywhere(food))
    }

    @Test
    fun `one account counts its own rows and its linked debit card's`() {
        oneOfEach()
        assertEquals("11", spentEverywhere(create(accounts("${BANK}_0001"))))
        // A bank's name can hold a comma and an underscore.
        assertEquals("10000", spentEverywhere(create(accounts("${CARD_BANK}_3333"))))
        assertEquals("11", spentEverywhere(create(accounts("${BANK}_0001"), listOf(BudgetBucketInput("Food", BigDecimal.TEN)))))
    }

    @Test
    fun `several accounts, a wallet with no number among them`() {
        oneOfEach()
        assertEquals("110011", spentEverywhere(create(accounts("${BANK}_0001", "${CARD_BANK}_3333", "${WALLET}_WALLET"))))
        assertEquals("0", spentEverywhere(create(BudgetScope(accountKeys = emptySet()))))
    }

    @Test
    fun `a profile counts its accounts, their cards and wallet, and a row moved to it by hand`() {
        oneOfEach()
        spend("2", BANK, "0001", profile = 2)
        spend("200", BANK, "0002", profile = 1)
        assertEquals("101102", spentEverywhere(create(BudgetScope(profileId = 2))))
        assertEquals("1010211", spentEverywhere(create(BudgetScope(profileId = 1))))
    }

    @Test
    fun `a transfer counted as spending is the account's it left`() {
        // An EMI: the user's own row under the bank, and one the lender's SMS filed under the loan.
        val emi: TransactionEntity.() -> TransactionEntity = {
            copy(
                transactionType = TransactionType.TRANSFER, countsAsSpending = true,
                fromBankName = BANK, fromAccount = "0001", toBankName = "Lender", toAccount = "9999"
            )
        }
        spend("300", BANK, "0001", edit = emi)
        spend("40", "Lender", "9999", edit = emi)
        assertEquals("340", spentEverywhere(create(accounts("${BANK}_0001"))))
        assertEquals("0", spentEverywhere(create(accounts("Lender_9999"))))
        assertEquals("340", spentEverywhere(create(BudgetScope(profileId = 1))))
    }

    @Test
    fun `a limited budget changes no other budget and no income`() {
        oneOfEach()
        spend("7", BANK, "0002") { copy(transactionType = TransactionType.INCOME) }
        create()
        val before = listOf(overall(false), overall(true), home())
        create(accounts("${BANK}_0001"))
        listOf(overall(false), overall(true), home()).zip(before).forEach { (after, was) ->
            assertEquals("7", after.totalIncome.whole())
            assertEquals(was.totalIncome.whole(), after.totalIncome.whole())
            assertEquals(was.groups.single().totalActual.whole(), after.groups.first().totalActual.whole())
        }
    }

    @Test
    fun `rollover carries only what its accounts left`() = runBlocking<Unit> {
        val id = create(accounts("${BANK}_0001"), rollover = true)
        val budget = repo.getGroupById(id)!!
        db.budgetDao().updateBudget(budget.copy(limitAmount = BigDecimal("100"), rolloverSince = today.minusMonths(3)))
        val lastMonth = YearMonth.from(today).minusMonths(1).atDay(10).atTime(9, 0)
        spend("60", BANK, "1111", at = lastMonth)
        spend("30", BANK, "0002", at = lastMonth)

        for (g in listOf(overall(false), overall(true), home()).map { it.groups.single() }) assertEquals("40", g.carry.whole())
        val stored = repo.getGroupById(id)!!
        assertEquals("40", repo.getBudgetHistoryForMonth(stored, today.year, today.monthValue, "INR").last().carry!!.amount.amount.whole())
        assertEquals("60", repo.getBudgetWindowBreakdown(stored, BudgetWindow(lastMonth.toLocalDate(), lastMonth.toLocalDate(), 1), "INR").totalActual.whole())
    }

    @Test
    fun `changing the accounts restarts rollover, and an edit that sends none keeps them`() = runBlocking<Unit> {
        val scope = accounts("${BANK}_0001")
        val id = create(scope, rollover = true)
        val since = today.minusMonths(3)
        db.budgetDao().updateRolloverSince(id, since)
        suspend fun update(scope: BudgetScope? = null) = repo.updateGroup(
            id, "Renamed", BudgetGroupType.LIMIT, "#000000", emptyList(), limitAmount = BigDecimal("5000000"), scope = scope
        )

        update()
        assertEquals(scope to since, repo.getGroupById(id)!!.let { it.scope to it.rolloverSince })
        update(BudgetScope(profileId = 2))
        assertEquals(BudgetScope(profileId = 2), repo.getGroupById(id)!!.scope)
        assertNotEquals(since, repo.getGroupById(id)!!.rolloverSince)
    }

    @Test
    fun `a limited budget doesn't cap Safe to Spend or lead Home`() {
        val id = create(BudgetScope(profileId = 1))
        for (summary in listOf(overall(false), overall(true), home())) {
            assertNull(summary.safeToSpendCap(today))
            assertNull(summary.heroBudgetGroup(today))
            assertFalse(summary.groups.single().coversAllSpending)
            // Home on that profile leads with it; on another, with neither.
            assertEquals(id, summary.heroBudgetGroup(today, profileId = 1)!!.group.budget.id)
            assertNull(summary.heroBudgetGroup(today, profileId = 2))
        }
        create()
        for (summary in listOf(overall(false), overall(true), home())) {
            assertEquals("5000000", summary.safeToSpendCap(today)!!.amount.whole())
            assertNotEquals(id, summary.heroBudgetGroup(today)!!.group.budget.id)
            assertNull(summary.heroBudgetGroup(today, profileId = 2))
        }
    }

    @Test
    fun `its name says the accounts or profile, and which are gone or ignored`() = runBlocking<Unit> {
        ignored.value = setOf("${BANK}_0002")
        val scopes = repo.scopes().first()
        assertNull(scopes.name(BudgetScope()))
        assertEquals("Business", scopes.name(BudgetScope(profileId = 2))!!.profile!!.name)
        assertNull(scopes.name(BudgetScope(profileId = 77))!!.profile)
        val named = scopes.name(accounts("${BANK}_0001", "${BANK}_0002", "Gone Bank_5555", "${WALLET}_WALLET"))!!.accounts!!
        assertEquals(listOf("Gone Bank ••5555", "$BANK ••0001", "$BANK ••0002", WALLET), named.map { it.label })
        assertEquals(listOf(true, false, false, false), named.map { it.deleted })
        assertEquals(listOf(false, false, true, false), named.map { it.ignored })
        // The editor offers no linked card, and an ignored or deleted account only while it's chosen.
        assertEquals(setOf("${BANK}_0001", "${CARD_BANK}_3333", "${WALLET}_WALLET"), scopes.accounts(emptySet()).map { it.key }.toSet())
        assertTrue("Gone Bank_5555" in scopes.accounts(setOf("Gone Bank_5555")).map { it.key })
    }

    @Test
    fun `a category line opens the list on the budget's accounts`() {
        oneOfEach()
        val scope = accounts("${BANK}_0001", "${CARD_BANK}_3333")
        create(scope, listOf(BudgetBucketInput("Food", BigDecimal.TEN)))
        val opened = transactionsFor(overall(false).groups.single().categoryRows("Food", "INR", unified = false))
        assertEquals(scope to true, opened.budgetScope to opened.allProfiles)
        db.transactionDao().let { dao ->
            val counts = runBlocking { repo.scopes().first() }.matcher(opened.budgetScope!!)
            val rows = runBlocking { dao.getAllTransactions().first() }.filter(counts)
            assertEquals("10011", rows.fold(BigDecimal.ZERO) { sum, tx -> sum + tx.amount }.whole())
        }
    }

    @Test
    fun `deleting an account keeps the budget on what it counted, its unlinked card included`() = runBlocking<Unit> {
        oneOfEach()
        val id = create(accounts("${BANK}_0001"))
        val updatedAt = repo.getGroupById(id)!!.updatedAt

        db.moveScopedBudgets(BANK, "0001", to = null)
        db.cardDao().linkCardToAccount(db.cardDao().getCard(BANK, "1111")!!.id, null)
        db.accountBalanceDao().deleteAccount(BANK, "0001")

        assertEquals("11", spentEverywhere(id))
        assertEquals(updatedAt, repo.getGroupById(id)!!.updatedAt)
        assertEquals(1, repo.scopes().first().name(repo.getGroupById(id)!!.scope)!!.accounts!!.count { it.deleted })
    }

    @Test
    fun `a merge or a rename moves the budget to the account's new key`() = runBlocking<Unit> {
        oneOfEach()
        val merged = create(accounts("${BANK}_0001", "${WALLET}_WALLET"))
        db.moveScopedBudgets(BANK, "0001", to = BANK to "0002")
        assertEquals(setOf("${BANK}_0002", "${WALLET}_WALLET"), repo.getGroupById(merged)!!.scopeAccounts)

        // A renamed account's card keeps the old bank, so its rows are named themselves.
        val renamed = create(accounts("${BANK}_0001"))
        AccountBalanceRepository(db.accountBalanceDao(), db.transactionDao(), db, mockk(relaxed = true), this)
            .updateAccountBankName(BANK, "0001", "New Bank")
        assertEquals(setOf("New Bank_0001", "${BANK}_1111"), repo.getGroupById(renamed)!!.scopeAccounts)
        assertEquals("11", spentEverywhere(renamed))

        // The new bank name no longer finds the card, so a new budget is offered it by itself.
        assertTrue("${BANK}_1111" in repo.scopes().first().accounts(emptySet()).map { it.key })
        assertFalse("${BANK}_2222" in repo.scopes().first().accounts(emptySet()).map { it.key })
    }

    @Test
    fun `merging in an account the budget didn't count restarts rollover, and one it did doesn't`() = runBlocking<Unit> {
        val longAgo = today.minusMonths(3)
        suspend fun merged(scope: BudgetScope, to: Pair<String, String> = BANK to "0002"): LocalDate? {
            val id = create(scope, rollover = true)
            db.budgetDao().updateRolloverSince(id, longAgo)
            db.moveScopedBudgets(BANK, "0001", to = to, merged = true)
            return repo.getGroupById(id)!!.rolloverSince
        }
        assertEquals(today, merged(accounts("${BANK}_0001")))
        assertEquals(today, merged(accounts("${BANK}_0002")))
        assertEquals(longAgo, merged(accounts("${BANK}_0001", "${BANK}_0002")))
        assertEquals(longAgo, merged(accounts("${BANK}_0003")))
        // Across banks the source's linked card is named too; the budget already counted it.
        assertEquals(longAgo, merged(accounts("${BANK}_0001", "${WALLET}_WALLET"), to = WALLET to "WALLET"))
    }

    @Test
    fun `merging accounts of two profiles restarts both profiles' rollover, and of one leaves it`() = runBlocking<Unit> {
        val longAgo = today.minusMonths(3)
        val ids = listOf(BudgetScope(profileId = 1), BudgetScope(profileId = 2), BudgetScope()).map { create(it, rollover = true) }
        ids.forEach { db.budgetDao().updateRolloverSince(it, longAgo) }
        suspend fun since() = ids.map { repo.getGroupById(it)!!.rolloverSince }

        db.moveScopedBudgets(WALLET, AccountBalanceEntity.WALLET_ACCOUNT_MARKER, to = BANK to "0002", merged = true)
        assertEquals(listOf(longAgo, longAgo, longAgo), since())
        db.moveScopedBudgets(BANK, "0001", to = BANK to "0002", merged = true)
        assertEquals(listOf(today, today, longAgo), since())
    }

    private fun accounts(vararg keys: String) = BudgetScope(accountKeys = keys.toSet())

    private companion object {
        const val BANK = "Test Bank"
        const val CARD_BANK = "Test, Bank_Card"
        const val WALLET = "Test Wallet"
    }
}
