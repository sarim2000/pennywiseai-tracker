package com.pennywiseai.tracker.presentation.add

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

/** The Add form fills its category from the user's rules, never over a category the user picked. */
@OptIn(ExperimentalCoroutinesApi::class)
class AddViewModelRulesTest {
    private fun rule(field: TransactionField, operator: ConditionOperator, value: String, category: String) =
        TransactionRule(
            name = "r",
            conditions = listOf(RuleCondition(field, operator, value)),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, category)),
        )

    private val cafeRule = rule(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "TESTCAFE", "Food & Dining")

    private fun withForm(
        rules: List<TransactionRule>,
        draft: Map<String, Any> = emptyMap(),
        sender: String = "TESTBK",
        addTransaction: AddTransactionUseCase = mockk(relaxed = true),
        handle: SavedStateHandle = SavedStateHandle(draft),
        block: (AddViewModel, () -> Unit) -> Unit,
    ) {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            val currency = mockk<CurrencyPreferences> { every { baseCurrency } returns flowOf("USD") }
            val ruleRepository = mockk<RuleRepository>()
            coEvery { ruleRepository.getActiveRulesByType(any()) } returns rules
            coEvery { ruleRepository.getMerchantAliases() } returns emptyMap()
            val smsRepository = mockk<UnrecognizedSmsRepository>()
            coEvery { smsRepository.getById(7L) } returns UnrecognizedSmsEntity(
                id = 7L, sender = sender, smsBody = "Paid 12 to TESTCAFE", receivedAt = LocalDateTime.now(),
            )
            val viewModel = AddViewModel(
                appContext = mockk(relaxed = true),
                addTransactionUseCase = addTransaction,
                addSubscriptionUseCase = mockk(relaxed = true),
                categoryRepository = mockk(relaxed = true),
                accountBalanceRepository = mockk(relaxed = true),
                budgetGroupRepository = mockk(relaxed = true),
                userPreferencesRepository = currency,
                transactionRepository = mockk(relaxed = true),
                merchantMappingRepository = mockk { coEvery { getCategoryForMerchant(any()) } returns null },
                tagRepository = mockk(relaxed = true),
                transactionGroupRepository = mockk(relaxed = true),
                receiptManager = mockk(relaxed = true),
                receiptTextRecognizer = mockk(relaxed = true),
                unrecognizedSmsRepository = smsRepository,
                learnedSendersStore = mockk(relaxed = true),
                profilePreferences = mockk(relaxed = true),
                mascotMoments = mockk(relaxed = true),
                ruleRepository = ruleRepository,
                ruleEngine = RuleEngine(),
                currencyConversion = mockk(relaxed = true),
                savedStateHandle = handle,
            )
            try {
                block(viewModel) { dispatcher.scheduler.advanceUntilIdle() }
            } finally {
                viewModel.viewModelScope.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a suggestion prefill takes the matching rule's category`() = withForm(
        listOf(cafeRule),
        mapOf(
            "type" to TransactionType.EXPENSE.name, "amount" to "12", "merchant" to "TESTCAFE",
            "category" to "Others", "unrecognizedSmsId" to 7L,
        ),
    ) { vm, settle ->
        settle()
        assertEquals("Food & Dining", vm.transactionUiState.value.category)
    }

    @Test
    fun `a rule on the SMS text matches a suggestion's message`() = withForm(
        listOf(rule(TransactionField.SMS_TEXT, ConditionOperator.CONTAINS, "TESTCAFE", "Food & Dining")),
        mapOf("type" to TransactionType.EXPENSE.name, "amount" to "12", "merchant" to "Cafe", "unrecognizedSmsId" to 7L),
    ) { vm, settle ->
        settle()
        assertEquals("Food & Dining", vm.transactionUiState.value.category)
    }

    @Test
    fun `a typed merchant gets the matching rule's category`() = withForm(listOf(cafeRule)) { vm, settle ->
        vm.updateTransactionAmount("12")
        vm.updateTransactionMerchant("TESTCAFE Downtown")
        settle()
        assertEquals("Food & Dining", vm.transactionUiState.value.category)
    }

    @Test
    fun `a category the user picked stays when the merchant changes`() = withForm(listOf(cafeRule)) { vm, settle ->
        vm.updateTransactionAmount("12")
        vm.updateTransactionCategory("Travel")
        vm.updateTransactionMerchant("TESTCAFE")
        settle()
        assertEquals("Travel", vm.transactionUiState.value.category)
    }

    @Test
    fun `no matching rule leaves the category alone`() = withForm(listOf(cafeRule)) { vm, settle ->
        vm.updateTransactionAmount("12")
        vm.updateTransactionMerchant("Somewhere else")
        settle()
        assertEquals("Others", vm.transactionUiState.value.category)
    }

    // AI access leaves email's rows out by their sender, so one added by hand has to keep it.
    @Test
    fun `an email suggestion keeps its sender and an SMS one stays manual`() {
        for ((sender, kept) in listOf("HDFC EMAIL" to "HDFC EMAIL", "TESTBK" to null)) {
            val add = mockk<AddTransactionUseCase>(relaxed = true)
            withForm(
                emptyList(),
                mapOf("type" to TransactionType.EXPENSE.name, "amount" to "12", "merchant" to "Cafe", "category" to "Others", "unrecognizedSmsId" to 7L),
                sender, add,
            ) { vm, settle ->
                settle()
                vm.saveTransaction {}
                settle()
            }
            coVerify(exactly = 1) {
                add.execute(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), kept, any())
            }
        }
    }

    @Test
    fun `a restored form finishes its category lookup, never over a picked one`() {
        fun restored(fill: (AddViewModel) -> Unit): String {
            val handle = SavedStateHandle()
            // Closed before the rules ran.
            withForm(listOf(cafeRule), handle = handle) { vm, _ ->
                vm.updateTransactionAmount("12")
                vm.updateTransactionMerchant("TESTCAFE")
                fill(vm)
            }
            var category = ""
            withForm(listOf(cafeRule), handle = SavedStateHandle(handle.keys().associateWith { handle.get<Any>(it) })) { vm, settle ->
                settle()
                category = vm.transactionUiState.value.category
            }
            return category
        }
        assertEquals("Food & Dining", restored { })
        assertEquals("Travel", restored { it.updateTransactionCategory("Travel") })
    }
}
