package com.pennywiseai.tracker.presentation.accounts

import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.ui.UiText
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal

/** Editing an unlinked card's details: refusal, failed save, and the read under the SMS lock (#1697). */
@OptIn(ExperimentalCoroutinesApi::class)
class ManageAccountsCardDetailsTest {
    private val card = CardEntity(id = 7, cardLast4 = "0000", cardType = CardType.DEBIT, bankName = "Test Bank")
    private val cards = mockk<CardRepository>(relaxed = true)
    private val balances = mockk<AccountBalanceRepository>(relaxed = true)
    private val database = mockk<PennyWiseDatabase>()

    private lateinit var viewModel: ManageAccountsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(ROOM_COMPAT)
        coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        every { cards.getAllCards() } returns flowOf(emptyList())
        every { balances.getAllLatestBalances() } returns flowOf(emptyList())
        every { balances.getUnanchoredAccounts() } returns flowOf(emptySet())
        coEvery { cards.getCardById(card.id) } returns card
        every { database.transactionDao() } returns mockk {
            every { observeMissingAccountCounts(any()) } returns flowOf(emptyList())
        }
        viewModel = ManageAccountsViewModel(
            context = mockk(relaxed = true),
            accountBalanceRepository = balances,
            cardRepository = cards,
            transactionRepository = mockk(relaxed = true),
            database = database,
            userPreferencesRepository = mockk(relaxed = true) {
                every { baseCurrency } returns flowOf("INR")
                every { selectedProfileId } returns flowOf(4L)
            },
            entitlementGate = mockk { every { isProEntitled } returns MutableStateFlow(false) },
            ignoredAccountsStore = mockk(relaxed = true) { every { keys() } returns emptySet() },
            cardBillsLoader = mockk(relaxed = true) { every { observe(any(), any()) } returns flowOf(emptyList()) },
        )
    }

    @After
    fun tearDown() {
        unmockkStatic(ROOM_COMPAT)
        Dispatchers.resetMain()
    }

    @Test
    fun `an account added while a profile is shown belongs to it`() = runTest {
        coEvery { balances.getLatestBalance(any(), any()) } returns null
        viewModel.updateBankName("Test Wallet")
        viewModel.updateAccountType(com.pennywiseai.tracker.domain.model.AccountType.WALLET)
        viewModel.updateBalance("100")

        viewModel.addAccount {}

        coVerify { balances.seedManualAccount(match { it.profileId == 4L }, any(), any()) }
    }

    @Test
    fun `switching to credit is refused when that account already exists`() = runTest {
        coEvery { balances.ensureCreditCardAccount(any(), any(), any()) } returns false

        viewModel.updateCardDetails(card.id, "Test Bank", CardType.CREDIT, null)

        coVerify(exactly = 0) { cards.updateCard(any()) }
        assertEquals(
            UiText.Res(R.string.manage_accounts_msg_card_account_exists, listOf("0000", "Test Bank")),
            viewModel.uiState.value.errorMessage
        )
    }

    @Test
    fun `a failed save reports the failure and nothing else`() = runTest {
        coEvery { cards.updateCard(any()) } throws IllegalStateException("disk full")

        viewModel.updateCardDetails(card.id, "Test Bank", CardType.DEBIT, "Renamed")

        val state = viewModel.uiState.value
        assertEquals(UiText.Res(R.string.manage_accounts_msg_update_card_failed, listOf("disk full")), state.errorMessage)
        assertEquals(null, state.successMessage)
    }

    @Test
    fun `the card is read after the lock, so an SMS saved meanwhile is kept`() = runTest {
        BankAccountMergeStore.mutationMutex.lock()
        viewModel.updateCardDetails(card.id, "Test Bank", CardType.DEBIT, "Renamed")
        // An SMS updates the card while Save waits for the lock.
        val updatedBySms = card.copy(lastBalanceSource = "sms")
        coEvery { cards.getCardById(card.id) } returns updatedBySms
        BankAccountMergeStore.mutationMutex.unlock()

        coVerify { cards.updateCard(updatedBySms.copy(nickname = "Renamed")) }
    }

    @Test
    fun `a card updated with no limit keeps no limit, not a zero one`() = runTest {
        coEvery { balances.getLatestBalance("Test Bank", "0000") } returns null

        viewModel.updateCreditCard("Test Bank", "0000", BigDecimal("500"), BigDecimal.ZERO)

        coVerify { balances.insertBalance(match { it.creditLimit == null }) }
    }

    @Test
    fun `adding a duplicate account stays on the form with the error until the next edit`() = runTest {
        coEvery { balances.getLatestBalance("Test Bank", "1234") } returns mockk()
        viewModel.updateBankName("Test Bank")
        viewModel.updateAccountLast4("1234")
        viewModel.updateBalance("100")
        var saved = false

        viewModel.addAccount(onSaved = { saved = true })

        assertEquals(false, saved)
        assertEquals(UiText.Res(R.string.manage_accounts_msg_account_exists), viewModel.formState.value.errorMessage)
        viewModel.updateAccountLast4("5678")
        assertEquals(null, viewModel.formState.value.errorMessage)
    }

    private companion object {
        const val ROOM_COMPAT = "com.pennywiseai.tracker.data.database.RoomCompatKt"
    }
}
