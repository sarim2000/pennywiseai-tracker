package com.pennywiseai.tracker.presentation.budgetgroups

import androidx.lifecycle.SavedStateHandle
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.widget.BudgetWidgetUpdateWorker
import io.mockk.coEvery
import io.mockk.coVerify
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
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Renaming a savings target or fixed-cost budget must not turn it into a spending limit. */
@OptIn(ExperimentalCoroutinesApi::class)
class BudgetGroupEditKeepsTypeTest {

    private val target = BudgetEntity(
        id = 5, name = "Investments", limitAmount = BigDecimal("1000"), periodType = BudgetPeriodType.MONTHLY,
        startDate = LocalDate.of(2026, 12, 1), endDate = LocalDate.of(2026, 12, 31), currency = "INR",
        groupType = BudgetGroupType.TARGET
    )

    private val budgets = mockk<BudgetGroupRepository>(relaxed = true) {
        every { getActiveGroups() } returns flowOf(listOf(BudgetWithCategories(target, emptyList())))
    }
    private val prefs = mockk<UserPreferencesRepository>(relaxed = true) {
        every { baseCurrency } returns flowOf("INR")
        every { unifiedCurrencyMode } returns flowOf(false)
        coEvery { getBudgetCycleStartDay() } returns 1
    }
    private val transactions = mockk<TransactionRepository> {
        every { getTransactionsWithSplitsFiltered(any(), any(), any()) } returns flowOf(emptyList())
    }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(BudgetWidgetUpdateWorker.Companion)
        every { BudgetWidgetUpdateWorker.enqueueOneShot(any()) } just runs
    }

    @After fun tearDown() {
        unmockkObject(BudgetWidgetUpdateWorker.Companion)
        Dispatchers.resetMain()
    }

    @Test
    fun `renaming a target keeps it a target`() {
        val vm = BudgetGroupEditViewModel(
            mockk(relaxed = true), SavedStateHandle(mapOf("groupId" to 5L)), budgets,
            mockk(relaxed = true), prefs, transactions, mockk(relaxed = true)
        )
        vm.updateName("Savings")
        vm.save()

        coVerify {
            budgets.updateGroup(
                budgetId = 5, name = "Savings", groupType = BudgetGroupType.TARGET,
                color = any(), buckets = any(), currency = any(), limitAmount = any(), periodType = any(),
                weekStartDay = any(), monthStartDay = any(), startDate = any(), endDate = any(), rollover = any()
            )
        }
    }
}
