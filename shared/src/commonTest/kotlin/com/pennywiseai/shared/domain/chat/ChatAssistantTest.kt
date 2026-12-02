package com.pennywiseai.shared.domain.chat

import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.money.SpendingPeriod
import com.pennywiseai.shared.domain.usecase.FakeAccounts
import com.pennywiseai.shared.domain.usecase.FakeCategories
import com.pennywiseai.shared.domain.usecase.FakeTransactions
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DAY = 24L * 60 * 60 * 1000
private const val NOW = 1_792_000_000_000L // 2026-10-14 UTC

// October 2026 in UTC, as the app would pass it: [1 Oct, 1 Nov).
private val OCTOBER = SpendingPeriod(1_790_812_800_000L, 1_793_491_200_000L)

class ChatAssistantTest {
    private val transactions = FakeTransactions()
    private val assistant = ChatAssistant(transactions, FakeAccounts(), FakeCategories(), TimeZone.UTC) { NOW }

    private suspend fun seed(merchant: String, minor: Long, daysAgo: Int, currency: String = "INR", category: String = "Food & Dining") =
        transactions.insert(
            SharedTransaction(
                amountMinor = minor, merchantName = merchant, category = category,
                transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = NOW - daysAgo * DAY, currency = currency
            )
        )

    @Test
    fun addIsOnlyAProposalUntilConfirmed() = runTest {
        val result = assistant.proposeAdd(120.0, "Starbucks", "Food & Dining", "EXPENSE", "", "coffee 120 at starbucks", "INR")

        val add = assertIs<PendingChatAction.Add>(result.action)
        assertEquals(12_000L, add.draft.amountMinor)
        assertEquals("INR", add.draft.currency)
        assertTrue(transactions.rows.isEmpty(), "nothing is written by the proposal")

        assertNull(assistant.confirm(add))
        assertEquals(1, transactions.rows.size)
        assertEquals("Starbucks", transactions.rows.single().merchantName)
    }

    @Test
    fun theUsersWordsDecideIncomeOrExpense() = runTest {
        val spend = assistant.proposeAdd(500.0, "Landlord", "Salary", "INCOME", "", "paid rent 500", "INR").action
        assertEquals(SharedTransactionType.EXPENSE, assertIs<PendingChatAction.Add>(spend).draft.type)
        val income = assistant.proposeAdd(50_000.0, "Acme", "Salary", "EXPENSE", "", "got my salary", "INR").action
        assertEquals("Salary", assertIs<PendingChatAction.Add>(income).draft.category)
        assertNull(assistant.proposeAdd(0.0, "X", "", "EXPENSE", "", "zero", "INR").action)
    }

    @Test
    fun statedLastFourPicksTheAccountTheBankNameOnlyNarrows() {
        val accounts = listOf("1234", "5678").map {
            SharedAccountBalanceEntity(bankName = "HDFC Bank", accountLast4 = it, timestampEpochMillis = 0, balanceMinor = 0, createdAtEpochMillis = 0)
        }
        val draft = { account: String ->
            ChatDrafts.fromToolArgs(10.0, "Shop", "", "EXPENSE", account, "paid 10", "INR", emptyList(), accounts)!!
        }
        assertEquals("5678", draft("HDFC 5678").accountLast4)
        assertNull(draft("hdfc").accountLast4) // two HDFC accounts: ask, don't guess
        assertEquals("No account (say which, last 4 digits)", draft("hdfc").accountLabel)
    }

    @Test
    fun deleteFindsTheRowTheUserMeansAndWaitsForConfirm() = runTest {
        seed("Tea Stall", 2_000, daysAgo = 0)
        val id = seed("Tea Stall", 3_000, daysAgo = 1)

        val delete = assertIs<PendingChatAction.Delete>(assistant.proposeChange(true, "the tea", 30.0, 0, "", "").action)
        assertEquals(id, delete.transaction.id) // the model's wrong "today" is dropped; the amount holds
        assertFalse(transactions.rows.first { it.id == id }.isDeleted)

        assistant.confirm(delete)
        assertTrue(transactions.rows.first { it.id == id }.isDeleted)
    }

    @Test
    fun updateChangesOnlyWhatWasAsked() = runTest {
        val id = seed("Uber", 25_000, daysAgo = 1)
        val update = assertIs<PendingChatAction.Update>(assistant.proposeChange(false, "uber", 0.0, 1, "travel", "").action)
        assertEquals("Travel", update.newCategory)
        assertNull(update.newMerchant)

        assistant.confirm(update)
        assertEquals("Travel", transactions.rows.first { it.id == id }.category)
        assertEquals("Uber", transactions.rows.first { it.id == id }.merchantName)
    }

    @Test
    fun aSplitRowKeepsItsCategoriesButCanBeRenamed() = runTest {
        val id = seed("Mall", 30_000, daysAgo = 1, category = "Shopping")
        val parts = listOf(SharedTransactionSplit("Shopping", 20_000), SharedTransactionSplit("Food & Dining", 10_000))
        transactions.replaceSplits(id, parts)

        val refused = assistant.proposeChange(false, "mall", 0.0, 1, "travel", "")
        assertNull(refused.action, refused.reply)
        assertTrue(refused.reply.contains("split across categories"), refused.reply)

        // A card proposed before the split was made is refused on confirm too.
        val stale = PendingChatAction.Update(transactions.rows.first { it.id == id }.copy(splits = emptyList()), "Travel", null)
        assertNotNull(assistant.confirm(stale))
        assertEquals("Shopping", transactions.rows.first { it.id == id }.category)
        assertEquals(parts, transactions.rows.first { it.id == id }.splits)

        val rename = assertIs<PendingChatAction.Update>(assistant.proposeChange(false, "mall", 0.0, 1, "", "City Mall").action)
        assertNull(assistant.confirm(rename))
        assertEquals("City Mall", transactions.rows.first { it.id == id }.merchantName)
    }

    @Test
    fun noMatchNoCard() = runTest {
        seed("Tea Stall", 2_000, daysAgo = 0)
        assertNull(assistant.proposeChange(true, "netflix", 0.0, -1, "", "").action)
    }

    @Test
    fun totalsStayPerCurrency() = runTest {
        seed("Swiggy", 45_000, daysAgo = 0)
        seed("Swiggy", 5_000, daysAgo = 1)
        seed("Starbucks", 1_000, daysAgo = 0, currency = "USD")

        assertEquals("INR 500.00, USD 10.00 on Food & Dining this month across 3 transactions.", assistant.spendingByCategory("food", OCTOBER))
        assertEquals("This month: INR 500.00, USD 10.00 spent, nothing received, 3 transactions.", assistant.monthSummary(OCTOBER))
        assertEquals("Nothing spent on Groceries this month.", assistant.spendingByCategory("groceries", OCTOBER))
    }

    @Test
    fun monthFiguresAreTheSharedPeriodSpending() = runTest {
        seed("Swiggy", 45_000, daysAgo = 0)
        // Card spend and a transfer are rows of the month, not spend (as on Home).
        transactions.insert(
            SharedTransaction(
                amountMinor = 9_000, merchantName = "Card Shop", category = "Food & Dining",
                transactionType = SharedTransactionType.CREDIT, occurredAtEpochMillis = NOW
            )
        )
        transactions.insert(
            SharedTransaction(
                amountMinor = 70_000, merchantName = "Own Account", category = "Transfer",
                transactionType = SharedTransactionType.TRANSFER, occurredAtEpochMillis = NOW
            )
        )
        // The first instant of November belongs to November.
        transactions.insert(
            SharedTransaction(
                amountMinor = 3_000, merchantName = "Late Cafe", category = "Food & Dining",
                transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = OCTOBER.endEpochMillis
            )
        )

        assertEquals("This month: INR 450.00 spent, nothing received, 3 transactions.", assistant.monthSummary(OCTOBER))
        assertEquals("INR 450.00 on Food & Dining this month across 1 transactions.", assistant.spendingByCategory("food", OCTOBER))
        assertTrue(assistant.systemPrompt(OCTOBER).contains("INR 450.00 spent, nothing income, 3 transactions"))
    }

    @Test
    fun aRefundComesOffItsCategoryAndAnExcludedRowIsLeftOut() = runTest {
        seed("Test Shop", 50_000, daysAgo = 0, currency = "JOD", category = "Travel")
        transactions.insert(
            SharedTransaction(
                amountMinor = 20_000, merchantName = "Test Shop", category = "Travel", isRefund = true,
                transactionType = SharedTransactionType.INCOME, occurredAtEpochMillis = NOW, currency = "JOD"
            )
        )
        transactions.insert(
            SharedTransaction(
                amountMinor = 9_000, merchantName = "Test Cafe", category = "Travel", excludedFromAnalytics = true,
                transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = NOW, currency = "JOD"
            )
        )

        assertEquals("This month: JOD 30.000 spent, nothing received, 2 transactions.", assistant.monthSummary(OCTOBER))
        assertEquals("JOD 30.000 on Travel this month across 2 transactions.", assistant.spendingByCategory("travel", OCTOBER))
    }

    @Test
    fun aThreeDecimalAmountPicksTheExactRow() = runTest {
        seed("Test Cafe", 1_235, daysAgo = 0, currency = "JOD") // JOD 1.235
        seed("Test Cafe", 1_240, daysAgo = 0, currency = "JOD") // JOD 1.240

        val delete = assertIs<PendingChatAction.Delete>(assistant.proposeChange(true, "test cafe", 1.235, -1, "", "").action)
        assertEquals(1_235L, delete.transaction.amountMinor)
        val other = assertIs<PendingChatAction.Delete>(assistant.proposeChange(true, "test cafe", 1.24, -1, "", "").action)
        assertEquals(1_240L, other.transaction.amountMinor)
    }

    @Test
    fun aLargeExactAmountStillMatchesExactly() = runTest {
        // 16,777,216.001 x 1000 is 16777216000.999998 in a Double: no fixed tolerance fits every size.
        seed("Test Dealer", 16_777_216_001L, daysAgo = 0, currency = "JOD")
        seed("Test Dealer", 16_777_216_002L, daysAgo = 0, currency = "JOD")

        val result = assistant.proposeChange(true, "test dealer", 16_777_216.001, -1, "", "")

        assertEquals(16_777_216_001L, assertIs<PendingChatAction.Delete>(result.action).transaction.amountMinor)
        assertFalse(result.reply.startsWith("Not an exact match"))
    }

    @Test
    fun finderTreatsAStatedAmountAsAHardFilterButLoosensIt() {
        val today = LocalDate(2026, 10, 15)
        val tea = SharedTransaction(id = 1, amountMinor = 2_000, merchantName = "Tea", category = "Food", transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = NOW)
        assertNull(ChatTransactionFinder.findBest(listOf(tea), "tea", 99.0, null, today, TimeZone.UTC))
        val match = assertNotNull(ChatTransactionFinder.findWithFallback(listOf(tea), "tea", 99.0, null, today, TimeZone.UTC))
        assertTrue(match.loosened)
    }

    @Test
    fun promptCapsLongListsAndBudgetUsesTheModelsContext() {
        assertEquals("Food, Travel, and 1 more", ChatPrompt.promptList(listOf("Food", "Travel", "Groceries"), 14))
        val prompt = ChatPrompt.compose("2026-10-15", "nothing", List(500) { "Category $it" }, emptyList(), emptyList())
        assertTrue(ChatPrompt.fitsBudget(listOf(prompt), "hi", contextSize = 4096))
        assertFalse(ChatPrompt.fitsBudget(listOf(prompt, "x".repeat(8000)), "hi", contextSize = 4096))
    }

    @Test
    fun aClaimedChangeWithoutACardIsCalledOut() {
        assertNotNull(ChatAssistant.nothingChangedNote("I've added the coffee for you.", proposedSomething = false))
        assertNull(ChatAssistant.nothingChangedNote("I've added the coffee for you.", proposedSomething = true))
        assertNull(ChatAssistant.nothingChangedNote("You spent INR 500.00 on food.", proposedSomething = false))
    }
}
