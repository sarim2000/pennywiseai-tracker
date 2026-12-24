package com.pennywiseai.tracker.presentation.subscriptions

import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.usecase.TrackRepeatChargeUseCase
import com.pennywiseai.tracker.ui.UiText
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Which charges the Subscriptions screen offers a bill: in its menu, and in the mark-as-paid sheet. */
@OptIn(ExperimentalCoroutinesApi::class)
class SubscriptionsViewModelPriceTest {
    private val today = LocalDate.now()
    private val small = SubscriptionEntity(
        id = 1, merchantName = "Synthetic Telecom", amount = BigDecimal("130"), currency = "EGP",
        nextPaymentDate = today, billingCycle = "Monthly",
    )
    private val big = small.copy(id = 2, amount = BigDecimal("200"))
    private val stream = small.copy(id = 3, merchantName = "Synthetic Stream", amount = BigDecimal("240"))

    private val subscriptions = mockk<SubscriptionRepository>(relaxed = true)
    private val transactions = mockk<TransactionRepository>(relaxed = true)
    private val trackRepeatCharge = mockk<TrackRepeatChargeUseCase>()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    private val models = mutableListOf<SubscriptionsViewModel>()

    // The new-price flow runs on Dispatchers.Default: left running, it resumes on a Main that's gone and fails a later test.
    @After fun tearDown() {
        runBlocking { models.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        Dispatchers.resetMain()
    }

    private fun charge(id: Long, amount: String, merchant: String = "Synthetic Telecom", on: LocalDate = today) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = merchant, category = "Bills",
        transactionType = TransactionType.EXPENSE, dateTime = on.atStartOfDay(), transactionHash = "h$id", currency = "EGP",
    )

    private fun viewModel(charges: List<TransactionEntity> = emptyList()): SubscriptionsViewModel {
        every { subscriptions.getActiveSubscriptions() } returns flowOf(listOf(small, big, stream))
        coEvery { subscriptions.activeExpenseSubscriptionsFor("Synthetic Telecom", "EGP") } returns listOf(small, big)
        every { subscriptions.getEndedSubscriptions() } returns flowOf(emptyList())
        every { transactions.getTransactionsBetweenDates(any<java.time.LocalDateTime>(), any()) } returns flowOf(charges)
        val currencies = mockk<CurrencyPreferences> {
            every { unifiedCurrencyMode } returns flowOf(false)
            every { displayCurrency } returns flowOf("EGP")
            every { baseCurrency } returns flowOf("EGP")
        }
        return SubscriptionsViewModel(
            mockk(relaxed = true), subscriptions, currencies, mockk(relaxed = true), mockk(relaxed = true), transactions,
            mockk(relaxed = true) { every { suggestions } returns flowOf(emptyList()) },
            trackRepeatCharge, mockk(relaxed = true), mockk(relaxed = true),
        ).also { models += it }
    }

    @Test
    fun `the menu offers a bill's new price, never another bill's payment`() = runBlocking {
        val newPrice = charge(12, "300", merchant = "Synthetic Stream")
        val model = viewModel(listOf(charge(11, "200"), newPrice))

        val offered = withTimeout(5_000) { model.uiState.first { it.newPrices.isNotEmpty() }.newPrices }

        assertEquals(mapOf(3L to newPrice), offered)
    }

    @Test
    fun `the sheet reads from after the last payment and leaves mid-cycle purchases out`() = runBlocking {
        val own = charge(21, "130", on = today.minusDays(14))
        val purchase = charge(22, "80", on = today.minusDays(14))
        coEvery { transactions.findRecentExpensesByMerchant(any(), any(), any()) } returns listOf(own, purchase)
        val model = viewModel()

        assertEquals(listOf(own), model.candidatesFor(small.copy(lastPaidAt = today.minusDays(20))))
        coVerify { transactions.findRecentExpensesByMerchant("Synthetic Telecom", "EGP", today.minusDays(19).atStartOfDay()) }
        model.candidatesFor(small)
        coVerify { transactions.findRecentExpensesByMerchant("Synthetic Telecom", "EGP", today.minusDays(30).atStartOfDay()) }
    }

    @Test
    fun `the sheet leaves another bill's payment out`() = runBlocking {
        val newPrice = charge(23, "160")
        coEvery { transactions.findRecentExpensesByMerchant(any(), any(), any()) } returns listOf(charge(24, "200"), newPrice)

        assertEquals(listOf(newPrice), viewModel().candidatesFor(small))
    }

    @Test
    fun `an income subscription is offered no expenses`() = runBlocking {
        coEvery { transactions.findRecentExpensesByMerchant(any(), any(), any()) } returns listOf(charge(31, "130"))

        assertEquals(emptyList<TransactionEntity>(), viewModel().candidatesFor(small.copy(direction = SubscriptionDirection.INCOME)))
    }

    @Test
    fun `a plan's last payment at a new price says the plan is done`() = runBlocking {
        val model = viewModel()
        coEvery { trackRepeatCharge.applyPriceChangeTo(1, 41) } returns
            small.copy(totalPayments = 12, paymentsMade = 12, state = SubscriptionState.ENDED)

        model.updatePrice(1, 41)

        assertEquals(
            UiText.Res(R.string.subscriptions_msg_plan_done, listOf("Synthetic Telecom", 12)),
            model.uiState.value.markPaidMessage,
        )
    }
}
