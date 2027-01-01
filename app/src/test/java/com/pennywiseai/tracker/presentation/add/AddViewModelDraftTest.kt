package com.pennywiseai.tracker.presentation.add

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase
import com.pennywiseai.tracker.utils.Money
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDateTime

/**
 * The quick add sheet's "More details" draft. The base currency is ready at once,
 * as on a device with it cached, so init runs inside the constructor: an Income
 * draft used to read [AddViewModel.categories] before it was set and crash.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AddViewModelDraftTest {
    private val groupRepository = mockk<TransactionGroupRepository>(relaxed = true)
    private val addTransaction = mockk<AddTransactionUseCase>(relaxed = true)

    private val conversion = mockk<CurrencyConversionService> {
        coEvery { convertAmountOrNull(any(), any(), any(), any()) } returns null
        coEvery { convertAmountOrNull(any(), "BDT", "USD", any()) } answers { firstArg<BigDecimal>().divide(BigDecimal("120"), 2, RoundingMode.HALF_UP) }
    }

    private fun withDraft(
        type: TransactionType,
        vararg draft: Pair<String, String> = arrayOf("amount" to "12", "note" to "Lunch with team"),
        balances: List<AccountBalanceEntity> = emptyList(),
        handle: SavedStateHandle = SavedStateHandle(mapOf("type" to type.name, *draft)),
        block: (AddViewModel) -> Unit,
    ) {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val currency = mockk<CurrencyPreferences> { every { baseCurrency } returns flowOf("USD") }
            val viewModel = AddViewModel(
                appContext = mockk(relaxed = true),
                addTransactionUseCase = addTransaction,
                addSubscriptionUseCase = mockk(relaxed = true),
                categoryRepository = mockk(relaxed = true),
                accountBalanceRepository = mockk(relaxed = true) { every { getAllLatestBalances() } returns flowOf(balances) },
                budgetGroupRepository = mockk(relaxed = true),
                userPreferencesRepository = currency,
                transactionRepository = mockk(relaxed = true),
                merchantMappingRepository = mockk(relaxed = true),
                tagRepository = mockk(relaxed = true),
                transactionGroupRepository = groupRepository,
                receiptManager = mockk(relaxed = true),
                receiptTextRecognizer = mockk(relaxed = true),
                unrecognizedSmsRepository = mockk(relaxed = true),
                learnedSendersStore = mockk(relaxed = true),
                profilePreferences = mockk(relaxed = true),
                mascotMoments = mockk(relaxed = true),
                ruleRepository = mockk(relaxed = true),
                ruleEngine = RuleEngine(),
                currencyConversion = conversion,
                savedStateHandle = handle,
            )
            try {
                block(viewModel)
            } finally {
                viewModel.viewModelScope.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `an income draft opens both forms as income`() = withDraft(TransactionType.INCOME) { vm ->
        val transaction = vm.transactionUiState.value
        assertEquals(TransactionType.INCOME, transaction.transactionType)
        assertEquals("12", transaction.amount)
        assertEquals("USD", transaction.currency)
        assertEquals("Lunch with team", transaction.notes)
        val subscription = vm.subscriptionUiState.value
        assertEquals(SubscriptionDirection.INCOME, subscription.direction)
        assertEquals("Income", subscription.category)
        assertEquals("12", subscription.amount)
        assertEquals("Lunch with team", subscription.notes)
    }

    @Test
    fun `a transfer draft fills both accounts`() {
        fun account(id: Long, last4: String) = AccountBalanceEntity(
            id = id, bankName = "Test Bank", accountLast4 = last4, balance = BigDecimal.TEN,
            timestamp = LocalDateTime.of(2026, 1, 10, 9, 0), currency = "USD", sourceType = "MANUAL"
        )
        withDraft(
            TransactionType.TRANSFER, "amount" to "12",
            "bankName" to "Test Bank", "accountLast4" to "1111", "toBankName" to "Test Bank", "toAccountLast4" to "2222",
            balances = listOf(account(1, "1111"), account(2, "2222"))
        ) { vm ->
            assertEquals("1111", vm.transactionUiState.value.selectedAccount?.accountLast4)
            assertEquals("2222", vm.transactionUiState.value.toAccount?.accountLast4)
        }
    }

    @Test
    fun `a transfer to another currency takes what arrived, from today's rate until it's typed`() {
        fun account(id: Long, last4: String, code: String) = AccountBalanceEntity(
            id = id, bankName = "Test Bank", accountLast4 = last4, balance = BigDecimal.TEN,
            timestamp = LocalDateTime.of(2026, 1, 10, 9, 0), currency = code, sourceType = "MANUAL"
        )
        val (taka, dollars) = account(1, "1111", "BDT") to account(2, "2222", "USD")
        coEvery {
            addTransaction.executeTransfer(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns 1L
        withDraft(TransactionType.TRANSFER, "amount" to "", balances = listOf(taka, dollars)) { vm ->
            vm.updateSelectedAccount(taka)
            vm.updateToAccount(dollars)
            assertFalse(vm.transactionUiState.value.isValid)
            vm.updateTransactionAmount("12000")
            assertEquals("100.00", vm.transactionUiState.value.receivedAmount)
            vm.updateReceivedAmount("100.00") // the field echoing it back
            vm.updateTransactionAmount("6000")
            assertEquals("50.00", vm.transactionUiState.value.receivedAmount)

            // While a slow lookup runs, the last amount's figure can't be saved.
            val rate = kotlinx.coroutines.CompletableDeferred<BigDecimal?>()
            coEvery { conversion.convertAmountOrNull(BigDecimal("9000"), "BDT", "USD", any()) } coAnswers { rate.await() }
            vm.updateTransactionAmount("9000")
            assertFalse(vm.transactionUiState.value.isValid)
            rate.complete(BigDecimal("75.00"))
            assertEquals("75.00", vm.transactionUiState.value.receivedAmount)

            vm.updateReceivedAmount("48")
            vm.updateTransactionAmount("6100")
            assertEquals("48", vm.transactionUiState.value.receivedAmount)
            assertTrue(vm.transactionUiState.value.isValid)

            vm.saveTransaction {}
            coVerify {
                addTransaction.executeTransfer(
                    amount = BigDecimal("6100"), date = any(), notes = any(), reference = any(), tags = any(), currency = "BDT",
                    fromBankName = "Test Bank", fromLast4 = "1111", toBankName = "Test Bank", toLast4 = "2222",
                    category = any(), merchant = any(), received = Money(BigDecimal("48"), "USD")
                )
            }

            // Another currency on either side: the typed amount no longer says anything.
            vm.updateToAccount(account(3, "3333", "BDT"))
            assertEquals("", vm.transactionUiState.value.receivedAmount)
            assertTrue(vm.transactionUiState.value.isValid)
        }
    }

    @Test
    fun `a form Android closed in the background comes back as it was`() {
        val account = AccountBalanceEntity(
            id = 1, bankName = "Test Bank", accountLast4 = "1111", balance = BigDecimal.TEN,
            timestamp = LocalDateTime.of(2026, 1, 10, 9, 0), currency = "EUR", sourceType = "MANUAL"
        )
        // What "More details" opened the form with: the restored form must win over it.
        val handle = SavedStateHandle(mapOf("type" to TransactionType.EXPENSE.name, "amount" to "12"))
        lateinit var transaction: TransactionUiState
        lateinit var subscription: SubscriptionUiState
        withDraft(TransactionType.EXPENSE, handle = handle) { vm ->
            vm.updateTransactionType(TransactionType.INCOME)
            vm.updateSelectedAccount(account)
            vm.updateTransactionAmount("45.50")
            vm.updateTransactionMerchant("Corner Shop")
            vm.updateTransactionCategory("Groceries")
            vm.updateTransactionDate(LocalDateTime.of(2026, 1, 9, 0, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli())
            vm.updateTransactionNotes("Milk")
            vm.addTransactionTag("home")
            vm.updateTransactionGroup(TransactionGroupEntity(name = "Trip"))
            vm.updateSubscriptionService("Gym")
            vm.updateSubscriptionTotalPayments("6")
            transaction = vm.transactionUiState.value
            subscription = vm.subscriptionUiState.value
        }
        val saved = SavedStateHandle(handle.keys().associateWith { handle.get<Any>(it) })
        withDraft(TransactionType.EXPENSE, handle = saved) { vm ->
            assertEquals(transaction, vm.transactionUiState.value)
            assertEquals(subscription, vm.subscriptionUiState.value)
            assertTrue(vm.hasUnsavedChanges.value)
            // The picked category still isn't up for a guess.
            vm.updateTransactionMerchant("Another Shop")
            assertEquals("Groceries", vm.transactionUiState.value.category)
        }
    }

    @Test
    fun `a restored form put back to how it opened has nothing to discard`() {
        val handle = SavedStateHandle(mapOf("type" to TransactionType.EXPENSE.name, "amount" to "12"))
        withDraft(TransactionType.EXPENSE, handle = handle) { it.updateTransactionAmount("15") }
        withDraft(TransactionType.EXPENSE, handle = SavedStateHandle(handle.keys().associateWith { handle.get<Any>(it) })) { vm ->
            assertEquals("15", vm.transactionUiState.value.amount)
            assertTrue(vm.hasUnsavedChanges.value)
            vm.updateTransactionAmount("12")
            assertFalse(vm.hasUnsavedChanges.value)
        }
    }

    @Test
    fun `the rate reads from the stronger currency`() {
        assertEquals(transferRate("6000", "BDT", "50", "USD"), transferRate("50", "USD", "6000", "BDT"))
        assertTrue(transferRate("6000", "BDT", "50", "USD")!!.contains("120"))
        assertEquals(null, transferRate("6000", "BDT", "", "USD"))
    }

    @Test
    fun `an expense draft keeps the subscription form on expense`() = withDraft(TransactionType.EXPENSE) { vm ->
        val transaction = vm.transactionUiState.value
        assertEquals(TransactionType.EXPENSE, transaction.transactionType)
        assertEquals(SubscriptionDirection.EXPENSE, vm.subscriptionUiState.value.direction)
    }

    @Test
    fun `a draft amount finer than the base currency's minor units is dropped`() =
        withDraft(TransactionType.EXPENSE, "amount" to "0.004") { vm ->
            assertEquals("", vm.transactionUiState.value.amount)
            assertEquals("", vm.subscriptionUiState.value.amount)
        }

    @Test
    fun `a draft amount finer than its own currency's minor units is dropped`() =
        withDraft(TransactionType.EXPENSE, "amount" to "1.235", "currency" to "EUR") { vm ->
            assertEquals("", vm.transactionUiState.value.amount)
        }

    @Test
    fun `a draft amount the currency can hold is kept`() {
        withDraft(TransactionType.EXPENSE, "amount" to "1.235", "currency" to "KWD") { vm ->
            assertEquals("1.235", vm.transactionUiState.value.amount)
        }
        withDraft(TransactionType.EXPENSE, "amount" to "12.500") { vm ->
            assertEquals("12.500", vm.transactionUiState.value.amount)
        }
    }

    @Test
    fun `a transfer from an account storing the INR default uses the currency it really holds`() {
        fun account(id: Long, bank: String, last4: String, stored: String) = AccountBalanceEntity(
            id = id, bankName = bank, accountLast4 = last4, balance = BigDecimal.TEN,
            timestamp = LocalDateTime.of(2026, 1, 10, 9, 0), currency = stored, sourceType = "SMS_BALANCE"
        )
        val stale = account(1, "Abu Dhabi Commercial Bank", "1111", "INR")
        val dirhams = account(2, "Abu Dhabi Commercial Bank", "2222", "AED")
        val rupees = account(3, "HDFC Bank", "3333", "INR")
        withDraft(TransactionType.TRANSFER, "amount" to "12", balances = listOf(stale, dirhams, rupees)) { vm ->
            val offered = runBlocking { vm.accounts.first { it.isNotEmpty() } }.associateBy { it.id }
            assertEquals(listOf("AED", "AED", "INR"), listOf(1L, 2L, 3L).map { offered.getValue(it).currency })
            vm.updateSelectedAccount(offered.getValue(1))
            vm.updateToAccount(offered.getValue(3))
            assertFalse(vm.transactionUiState.value.isValid)
            vm.updateToAccount(offered.getValue(2))
            assertTrue(vm.transactionUiState.value.isValid)
            vm.saveTransaction {}
            coVerify(exactly = 1) {
                addTransaction.executeTransfer(any(), any(), any(), any(), any(), "AED", "Abu Dhabi Commercial Bank", "1111", "Abu Dhabi Commercial Bank", "2222", any(), any())
            }
        }
    }

    @Test
    fun `a saved transaction joins the group picked on the form`() {
        coEvery {
            addTransaction.execute(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns 7L
        withDraft(TransactionType.EXPENSE, "amount" to "12", "merchant" to "Shop") { vm ->
            vm.updateTransactionCategory("Others")
            vm.updateTransactionGroup(TransactionGroupEntity(id = 3, name = "Trip"))
            vm.saveTransaction {}
            coVerify(exactly = 1) { groupRepository.addTransactionToGroup(7L, 3L) }
        }
        withDraft(TransactionType.EXPENSE, "amount" to "12", "merchant" to "Shop") { vm ->
            vm.updateTransactionCategory("Others")
            vm.updateTransactionGroup(TransactionGroupEntity(name = "New trip"))
            vm.saveTransaction {}
            coVerify(exactly = 1) { groupRepository.createGroupWithTransaction("New trip", null, 7L) }
        }
    }

    @Test
    fun `removing the group keeps the entry out of a running trip, and leaving asks first`() {
        withDraft(TransactionType.EXPENSE) { vm ->
            assertTrue(vm.transactionUiState.value.joinTrip)
            vm.updateTransactionGroup(TransactionGroupEntity(name = "New trip"))
            assertTrue(vm.hasUnsavedChanges.value)
            vm.updateTransactionGroup(null)
            assertFalse(vm.transactionUiState.value.joinTrip)
            vm.updateTransactionGroup(TransactionGroupEntity(id = 3, name = "Trip"))
            assertTrue(vm.transactionUiState.value.joinTrip)
        }
    }
}
