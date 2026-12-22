package com.pennywiseai.tracker.presentation.insights

import androidx.lifecycle.SavedStateHandle
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.domain.insights.InsightAction
import com.pennywiseai.tracker.domain.insights.InsightsLoader
import com.pennywiseai.tracker.domain.insights.PaydayProjectionLoader
import com.pennywiseai.tracker.domain.usecase.TrackRepeatChargeUseCase
import com.pennywiseai.tracker.utils.Money
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `insights are worked out off the main thread`() = runTest {
        val background = StandardTestDispatcher(testScheduler)
        var ranOn: CoroutineContext.Element? = null
        val loader = mockk<InsightsLoader>()
        every { loader.observe(any()) } returns flow {
            ranOn = currentCoroutineContext()[ContinuationInterceptor]
            awaitCancellation()
        }
        val payday = mockk<PaydayProjectionLoader>()
        every { payday.observe(any()) } returns flowOf(emptyMap())
        val viewModel = InsightsViewModel(loader, payday, mockk(relaxed = true), SavedStateHandle(), background, mockk())

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.state.collect {} }
        advanceUntilIdle()

        assertSame(background, ranOn)
    }

    @Test
    fun `a plan's last payment at a new price says it's done, not when the next one is`() = runTest {
        val plan = SubscriptionEntity(
            id = 1, merchantName = "Synthetic Plan", amount = BigDecimal("300"), currency = "EGP",
            nextPaymentDate = LocalDate.of(2027, 1, 10), totalPayments = 12, paymentsMade = 12, state = SubscriptionState.ENDED,
        )
        val useCase = mockk<TrackRepeatChargeUseCase>()
        val viewModel = InsightsViewModel(
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), SavedStateHandle(),
            StandardTestDispatcher(testScheduler), useCase,
        )
        coEvery { useCase.applyPriceChangeTo(1, 2) } returns plan
        viewModel.updatePrice(InsightAction.UpdatePrice(1, 2), "Synthetic Plan")
        advanceUntilIdle()
        assertEquals(PriceUpdateOutcome.PlanDone("Synthetic Plan", 12), viewModel.priceUpdate.value)

        coEvery { useCase.applyPriceChangeTo(1, 2) } returns plan.copy(state = SubscriptionState.ACTIVE, paymentsMade = 11)
        viewModel.updatePrice(InsightAction.UpdatePrice(1, 2), "Synthetic Plan")
        advanceUntilIdle()
        assertEquals(
            PriceUpdateOutcome.Updated("Synthetic Plan", Money(BigDecimal("300"), "EGP"), LocalDate.of(2027, 1, 10)),
            viewModel.priceUpdate.value,
        )
    }

    @Test
    fun `a price that failed to save says so, not that the bill changed`() = runTest {
        val useCase = mockk<TrackRepeatChargeUseCase>()
        val viewModel = InsightsViewModel(
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), SavedStateHandle(),
            StandardTestDispatcher(testScheduler), useCase,
        )
        coEvery { useCase.applyPriceChangeTo(1, 2) } throws IllegalStateException("disk full")
        viewModel.updatePrice(InsightAction.UpdatePrice(1, 2), "Synthetic Plan")
        advanceUntilIdle()
        assertEquals(PriceUpdateOutcome.Failed("Synthetic Plan"), viewModel.priceUpdate.value)

        coEvery { useCase.applyPriceChangeTo(1, 2) } returns null
        viewModel.updatePrice(InsightAction.UpdatePrice(1, 2), "Synthetic Plan")
        advanceUntilIdle()
        assertEquals(PriceUpdateOutcome.Unchanged("Synthetic Plan"), viewModel.priceUpdate.value)
    }
}
