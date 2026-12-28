package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.widget.WidgetRefresher
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #1484: a save writes only what this edit changed, over the row as stored now. */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailStaleSaveTest {
    private var stored = TransactionEntity(
        id = 1, amount = BigDecimal("40"), merchantName = "Store A", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 1, 1, 10, 0),
        transactionHash = "h", description = "old note"
    )
    private val written = mutableListOf<TransactionEntity>()
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(1) } answers { stored }
        coEvery { hasSplits(1) } returns false
        coEvery { updateTransaction(any()) } answers {
            written += firstArg<TransactionEntity>()
            stored = firstArg()
        }
    }
    private val tags = mockk<TagRepository>(relaxed = true) {
        coEvery { getTagNamesForTransaction(1) } returns emptyList()
    }
    private val prefs = mockk<com.pennywiseai.tracker.data.preferences.UserPreferencesRepository>(relaxed = true) {
        every { unifiedCurrencyMode } returns flowOf(false)
    }

    // Runs what the save puts in its database transaction (a relaxed mock would skip it), after
    // anything that "lands" between the save's early read and that transaction.
    private var beforeTransaction: () -> Unit = {}
    private val balances = mockk<AccountBalanceRepository>(relaxed = true) {
        every { profileAccountKeys() } returns flowOf(emptyMap())
        coEvery { inTransaction<Any?>(any()) } coAnswers {
            beforeTransaction()
            firstArg<suspend () -> Any?>().invoke()
        }
    }

    private val goals = mockk<com.pennywiseai.tracker.data.repository.GoalRepository>(relaxed = true) {
        every { observeContributionsForTransaction(any()) } returns flowOf(emptyList())
    }

    private fun viewModel() = TransactionDetailViewModel(
        transactions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        balances, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        tags, mockk(relaxed = true), prefs, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), goals,
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
    ).apply { loadTransaction(1) }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(WidgetRefresher)
        every { WidgetRefresher.refreshTransactionWidgets(any()) } just runs
    }

    @After fun tearDown() {
        unmockkObject(WidgetRefresher)
        Dispatchers.resetMain()
    }

    @Test
    fun `editing only the note keeps a category changed elsewhere`() {
        val vm = viewModel()
        vm.enterEditMode()
        stored = stored.copy(category = "Food")
        vm.updateDescription("new note")
        vm.saveChanges()
        assertEquals("Food", written.single().category)
        assertEquals("new note", written.single().description)
    }

    @Test
    fun `an edited category wins over one changed elsewhere`() {
        val vm = viewModel()
        vm.enterEditMode()
        stored = stored.copy(category = "Food")
        vm.updateCategory("Travel")
        vm.saveChanges()
        assertEquals("Travel", written.single().category)
    }

    @Test
    fun `a change landing after the early read still survives the write`() {
        val vm = viewModel()
        vm.enterEditMode()
        // The save suspends between its first read and the write (receipt).
        beforeTransaction = { stored = stored.copy(category = "Food") }
        vm.updateDescription("new note")
        vm.saveChanges()
        assertEquals("Food", written.single().category)
        assertEquals("new note", written.single().description)
    }

    @Test
    fun `splits that no longer match a changed stored amount stop the save`() {
        val vm = viewModel()
        vm.enterEditMode()
        vm.enableSplitMode()
        stored = stored.copy(amount = BigDecimal("80"))
        vm.updateDescription("new note")
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(UiText.Res(R.string.txn_detail_error_splits_total), vm.errorMessage.value)
    }

    @Test
    fun `an account picked in the edit is merged with its bank, not with the stored number`() {
        val start = stored.copy(accountNumber = "1234", bankName = "Bank A")
        val edited = start.copy(bankName = "Bank B")
        val fresh = start.copy(accountNumber = "5678", bankName = "Bank C")
        val merged = mergeEditOntoFresh(start, edited, fresh)
        assertEquals("1234", merged.accountNumber)
        assertEquals("Bank B", merged.bankName)
        val untouched = mergeEditOntoFresh(start, start, fresh)
        assertEquals("5678", untouched.accountNumber)
        assertEquals("Bank C", untouched.bankName)
    }

    @Test
    fun `a loan linked after the edit opened blocks a currency change on the merged row`() {
        val vm = viewModel()
        vm.enterEditMode()
        beforeTransaction = { stored = stored.copy(loanId = 3) }
        vm.updateCurrency("USD")
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(UiText.Res(R.string.txn_detail_error_loan_currency_locked), vm.errorMessage.value)
    }

    @Test
    fun `exclusion changed elsewhere survives a save that did not touch it`() {
        val vm = viewModel()
        vm.enterEditMode()
        stored = stored.copy(excludedFromAnalytics = true)
        vm.updateDescription("new note")
        vm.saveChanges()
        assertTrue(written.single().excludedFromAnalytics)
    }

    @Test
    fun `a loan linked after the early read blocks a type change`() {
        val vm = viewModel()
        vm.enterEditMode()
        beforeTransaction = { stored = stored.copy(loanId = 3) }
        vm.updateTransactionType(TransactionType.INCOME)
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(UiText.Res(R.string.txn_detail_error_loan_type_locked), vm.errorMessage.value)
    }

    @Test
    fun `an inferred bank does not override an account changed elsewhere`() {
        stored = stored.copy(accountNumber = "1234", bankName = null)
        val vm = viewModel()
        vm.enterEditMode()
        stored = stored.copy(accountNumber = "5678", bankName = "Bank B")
        vm.updateDescription("new note")
        vm.saveChanges()
        assertEquals("5678", written.single().accountNumber)
        assertEquals("Bank B", written.single().bankName)
    }

    @Test
    fun `a row removed meanwhile writes nothing and closes the edit and the screen`() {
        val vm = viewModel()
        vm.enterEditMode()
        coEvery { transactions.getTransactionById(1) } returns null
        vm.updateDescription("new note")
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(false, vm.isEditMode.value)
        assertEquals(false, vm.saveSuccess.value)
        assertEquals(UiText.Res(R.string.txn_detail_error_gone), vm.errorMessage.value)
        assertTrue(vm.deleteSuccess.value)
        io.mockk.coVerify(exactly = 0) { balances.reflectTransactionEdit(any(), any()) }
    }

    @Test
    fun `a split card purchase saves a note and refuses a type change`() {
        stored = stored.copy(transactionType = TransactionType.CREDIT, lentSharesTotal = BigDecimal("10"))
        val vm = viewModel()
        vm.enterEditMode()
        vm.updateDescription("new note")
        vm.saveChanges()
        assertEquals(TransactionType.CREDIT, written.single().transactionType)
        vm.enterEditMode()
        vm.updateTransactionType(TransactionType.EXPENSE)
        vm.saveChanges()
        assertEquals(1, written.size)
        assertEquals(UiText.Res(R.string.split_error_type_locked), vm.errorMessage.value)
    }

    @Test
    fun `a split bill's currency change is refused as a split, not a loan`() {
        val vm = viewModel()
        vm.enterEditMode()
        beforeTransaction = { stored = stored.copy(lentSharesTotal = BigDecimal("10")) }
        vm.updateCurrency("USD")
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(UiText.Res(R.string.split_error_currency_locked), vm.errorMessage.value)
    }

    @Test
    fun `a cleared amount field blocks the save until a valid amount is typed`() {
        val vm = viewModel()
        vm.enterEditMode()
        vm.updateAmount("")
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(1, vm.amountRefusals.value)
        vm.updateAmount("0")
        vm.saveChanges()
        assertTrue(written.isEmpty())
        assertEquals(2, vm.amountRefusals.value)
        vm.updateAmount("55")
        vm.saveChanges()
        assertEquals(BigDecimal("55"), written.single().amount)
        assertEquals(0, vm.amountRefusals.value)
    }

    @Test
    fun `picking an account saves it and its balance, unless one was set meanwhile`() {
        val account = TransactionDetailViewModel.AccountInfo("Test Bank", "1234", "Test Bank ••1234", isCreditCard = false)
        stored = stored.copy(bankName = "Test Bank", smsBody = "test sms", balanceAfter = BigDecimal("500"))
        val before = stored
        val vm = viewModel()
        vm.assignAccount(account, remember = false)
        assertEquals(before.copy(accountNumber = "1234"), written.single())
        io.mockk.coVerify(exactly = 1) { balances.reflectTransactionEdit(before, written.single()) }

        stored = before.copy(accountNumber = "9999")
        vm.assignAccount(account, remember = false)
        assertEquals(1, written.size)

        // Another bank's stated balance doesn't come along.
        stored = before
        vm.assignAccount(account.copy(bankName = "Other Bank"), remember = false)
        assertEquals(null, written.last().balanceAfter)
    }
}
