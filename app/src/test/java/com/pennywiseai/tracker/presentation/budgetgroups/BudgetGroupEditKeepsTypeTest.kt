package com.pennywiseai.tracker.presentation.budgetgroups

import androidx.lifecycle.SavedStateHandle
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.BudgetScopes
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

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
        every { scopes() } returns flowOf(
            BudgetScopes(
                balances = listOf(
                    AccountBalanceEntity(
                        bankName = "Test Bank", accountLast4 = "0001", balance = BigDecimal.TEN, timestamp = LocalDateTime.now()
                    )
                )
            )
        )
    }
    private val prefs = mockk<UserPreferencesRepository>(relaxed = true) {
        every { baseCurrency } returns flowOf("INR")
        every { unifiedCurrencyMode } returns flowOf(false)
        coEvery { getBudgetCycleStartDay() } returns 1
    }
    private val transactions = mockk<TransactionRepository> {
        every { getTransactionsWithSplitsFiltered(any(), any(), any()) } returns flowOf(listOf(spend(1, "30", "0001"), spend(2, "500", "0002")))
    }

    private fun spend(id: Long, amount: String, account: String) = TransactionWithSplits(
        TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "Shop", category = "Food",
            transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.now(), currency = "INR",
            transactionHash = "h$id", bankName = "Test Bank", accountNumber = account
        ),
        emptyList()
    )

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
    fun `the Spent hints follow the chosen accounts, and they're saved`() {
        val vm = BudgetGroupEditViewModel(
            mockk(relaxed = true), SavedStateHandle(mapOf("groupId" to 5L)), budgets,
            mockk(relaxed = true), prefs, transactions, mockk(relaxed = true)
        )
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        vm.updateScope(BudgetScope(profileId = 2))
        assertTrue(vm.uiState.value.hasUnsavedChanges)
        vm.updateScope(BudgetScope())
        assertFalse(vm.uiState.value.hasUnsavedChanges)

        vm.addCategory("Food")
        fun spent() = vm.uiState.value.categories.single().currentSpending
        assertEquals(BigDecimal("530"), spent())

        val scope = BudgetScope(accountKeys = setOf("Test Bank_0001"))
        vm.updateScope(scope)
        assertEquals(BigDecimal("30"), spent())
        vm.save()

        coVerify {
            budgets.updateGroup(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), scope = scope
            )
        }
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
                weekStartDay = any(), monthStartDay = any(), startDate = any(), endDate = any(), rollover = any(), scope = BudgetScope()
            )
        }
    }
}
