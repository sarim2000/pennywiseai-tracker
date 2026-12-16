package com.pennywiseai.tracker.receiver

import android.content.Intent
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class AutomationBroadcastReceiverTest {

    private val addTransactionUseCase: AddTransactionUseCase = mockk(relaxed = true)
    private val deleteTransactionUseCase: DeleteTransactionUseCase = mockk(relaxed = true)
    private val transactionRepository: TransactionRepository = mockk(relaxed = true)
    private val accountBalanceRepository: AccountBalanceRepository = mockk(relaxed = true)
    private val tagRepository: TagRepository = mockk(relaxed = true)
    private val categoryRepository: CategoryRepository = mockk(relaxed = true)
    private val userPreferencesRepository: UserPreferencesRepository = mockk(relaxed = true)
    private val transactionLocationRepository: com.pennywiseai.tracker.data.repository.TransactionLocationRepository = mockk(relaxed = true)
    private val financialBrainRealtimeEvaluator: com.pennywiseai.tracker.worker.FinancialBrainRealtimeEvaluator = mockk(relaxed = true)
    private val budgetThresholdAlertEvaluator: com.pennywiseai.tracker.worker.BudgetThresholdAlertEvaluator = mockk(relaxed = true)

    private val entryPoint = object : AutomationBroadcastReceiver.AutomationEntryPoint {
        override fun addTransactionUseCase(): AddTransactionUseCase = this@AutomationBroadcastReceiverTest.addTransactionUseCase
        override fun deleteTransactionUseCase(): DeleteTransactionUseCase = this@AutomationBroadcastReceiverTest.deleteTransactionUseCase
        override fun transactionRepository(): TransactionRepository = this@AutomationBroadcastReceiverTest.transactionRepository
        override fun accountBalanceRepository(): AccountBalanceRepository = this@AutomationBroadcastReceiverTest.accountBalanceRepository
        override fun tagRepository(): TagRepository = this@AutomationBroadcastReceiverTest.tagRepository
        override fun categoryRepository(): CategoryRepository = this@AutomationBroadcastReceiverTest.categoryRepository
        override fun userPreferencesRepository(): UserPreferencesRepository = this@AutomationBroadcastReceiverTest.userPreferencesRepository
        override fun transactionLocationRepository(): com.pennywiseai.tracker.data.repository.TransactionLocationRepository = this@AutomationBroadcastReceiverTest.transactionLocationRepository
        override fun financialBrainRealtimeEvaluator(): com.pennywiseai.tracker.worker.FinancialBrainRealtimeEvaluator = this@AutomationBroadcastReceiverTest.financialBrainRealtimeEvaluator
        override fun budgetThresholdAlertEvaluator(): com.pennywiseai.tracker.worker.BudgetThresholdAlertEvaluator = this@AutomationBroadcastReceiverTest.budgetThresholdAlertEvaluator
    }

    private val sampleCategories = listOf(
        CategoryEntity(id = 1L, name = "Food & Dining", color = "#4CAF50", isIncome = false, isInvestment = false, isHidden = false),
        CategoryEntity(id = 2L, name = "Shopping", color = "#FF9800", isIncome = false, isInvestment = false, isHidden = false),
        CategoryEntity(id = 3L, name = "Salary", color = "#2196F3", isIncome = true, isInvestment = false, isHidden = false),
        CategoryEntity(id = 4L, name = "Mutual Funds", color = "#9C27B0", isIncome = false, isInvestment = true, isHidden = false),
        CategoryEntity(id = 5L, name = "Others", color = "#757575", isIncome = false, isInvestment = false, isHidden = false)
    )

    private val sampleTags = listOf("NEEDS", "WANTS", "TRIP")

    @Before
    fun setup() {
        every { userPreferencesRepository.isAutomationIntegrationEnabled } returns flowOf(true)
        every { userPreferencesRepository.automationSecretKey } returns flowOf("")
        every { userPreferencesRepository.baseCurrency } returns flowOf("INR")
        every { categoryRepository.getAllCategories() } returns flowOf(sampleCategories)
        every { tagRepository.observeAllTagNames() } returns flowOf(sampleTags)
        coEvery { accountBalanceRepository.getAllLatestBalancesOnce(bypassDemo = true) } returns emptyList()
        coEvery { accountBalanceRepository.ensureDefaultCashAccount(any()) } returns AccountBalanceEntity(
            bankName = "Cash",
            accountLast4 = "CASH",
            accountType = "CASH",
            balance = BigDecimal.ZERO,
            currency = "INR",
            timestamp = LocalDateTime.now()
        )
    }

    @Test
    fun disabledIntegration_returnsFailure() = runTest {
        every { userPreferencesRepository.isAutomationIntegrationEnabled } returns flowOf(false)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertEquals("CREATE", result.action)
        assertEquals(0, result.affectedCount)
        assertTrue(result.errorMessage?.contains("disabled in Settings") == true)
    }

    @Test
    fun secretKeyCheck_rejectsMissingOrWrongSecret_acceptsCorrectSecret() = runTest {
        every { userPreferencesRepository.automationSecretKey } returns flowOf("secret-12345")

        // 1. Missing secret
        val intentMissing = mockk<Intent>(relaxed = true)
        every { intentMissing.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intentMissing.getStringExtra("secret") } returns null
        every { intentMissing.getStringExtra("api_key") } returns null
        every { intentMissing.getStringExtra("key") } returns null

        val result1 = AutomationBroadcastReceiver.processIntent(null, intentMissing, entryPoint)
        assertFalse(result1.success)
        assertTrue(result1.errorMessage?.contains("secret key") == true)

        // 2. Wrong secret
        val intentWrong = mockk<Intent>(relaxed = true)
        every { intentWrong.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intentWrong.getStringExtra("secret") } returns "wrong-key"

        val result2 = AutomationBroadcastReceiver.processIntent(null, intentWrong, entryPoint)
        assertFalse(result2.success)
        assertTrue(result2.errorMessage?.contains("secret key") == true)

        // 3. Matching secret
        val intentCorrect = mockk<Intent>(relaxed = true)
        every { intentCorrect.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intentCorrect.getStringExtra("secret") } returns "secret-12345"
        every { intentCorrect.hasExtra("amount") } returns true
        every { intentCorrect.getDoubleExtra("amount", any()) } returns 250.0
        every { intentCorrect.getStringExtra("merchant") } returns "Supermarket"
        every { intentCorrect.getStringExtra("category") } returns "Food & Dining"
        every { intentCorrect.getStringExtra("type") } returns "EXPENSE"

        coEvery { addTransactionUseCase.execute(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), bypassDemo = true, isTagReviewed = any()) } returns 42L

        val result3 = AutomationBroadcastReceiver.processIntent(null, intentCorrect, entryPoint)
        assertTrue(result3.success)
        assertEquals(42L, result3.transactionId)
    }

    @Test
    fun create_invalidAmount_fails() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 0.0

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("positive 'amount'") == true)
    }

    @Test
    fun create_unknownCategory_failsWithoutCreating() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 100.0
        every { intent.getStringExtra("merchant") } returns "Store"
        every { intent.getStringExtra("category") } returns "NonExistentCategory"

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("does not exist in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}") == true)
        coVerify(exactly = 0) { addTransactionUseCase.execute(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun create_incompatibleCategoryType_fails() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 100.0
        every { intent.getStringExtra("merchant") } returns "Employer"
        every { intent.getStringExtra("type") } returns "EXPENSE"
        every { intent.getStringExtra("category") } returns "Salary" // Salary is Income

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("not compatible with transaction type EXPENSE") == true)
        coVerify(exactly = 0) { addTransactionUseCase.execute(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun create_unknownTag_failsWithoutCreating() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 100.0
        every { intent.getStringExtra("merchant") } returns "Store"
        every { intent.getStringExtra("category") } returns "Shopping"
        every { intent.getStringExtra("tags") } returns "NEEDS,RANDOM_TAG_123"

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("Tag 'RANDOM_TAG_123' does not exist") == true)
        coVerify(exactly = 0) { addTransactionUseCase.execute(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun create_validExpense_callsUseCaseWithBypassDemo() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 150.0
        every { intent.getStringExtra("merchant") } returns "Coffee Shop"
        every { intent.getStringExtra("category") } returns "Food & Dining"
        every { intent.getStringExtra("tags") } returns "NEEDS"
        every { intent.getStringExtra("bank") } returns "HDFC"
        every { intent.getStringExtra("account") } returns "1234"

        coEvery {
            addTransactionUseCase.execute(
                amount = any(),
                merchant = "Coffee Shop",
                category = "Food & Dining",
                type = TransactionType.EXPENSE,
                date = any(),
                notes = any(),
                reference = any(),
                tags = listOf("NEEDS"),
                isRecurring = false,
                bankName = "HDFC",
                accountLast4 = "1234",
                currency = "INR",
                receiptPath = any(),
                budgetCategory = any(),
                budgetImpactType = any(),
                excludedFromAnalytics = false,
                bypassDemo = true
            )
        } returns 101L

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        assertEquals("CREATE", result.action)
        assertEquals(1, result.affectedCount)
        assertEquals(101L, result.transactionId)

        coVerify(exactly = 1) {
            addTransactionUseCase.execute(
                amount = BigDecimal.valueOf(150.0),
                merchant = "Coffee Shop",
                category = "Food & Dining",
                type = TransactionType.EXPENSE,
                date = any(),
                notes = null,
                reference = null,
                tags = listOf("NEEDS"),
                isRecurring = false,
                bankName = "HDFC",
                accountLast4 = "1234",
                currency = "INR",
                receiptPath = null,
                budgetCategory = null,
                budgetImpactType = null,
                excludedFromAnalytics = false,
                bypassDemo = true
            )
        }
    }

    @Test
    fun create_transferMissingLegs_fails() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 500.0
        every { intent.getStringExtra("merchant") } returns "Transfer"
        every { intent.getStringExtra("type") } returns "TRANSFER"
        every { intent.getStringExtra("category") } returns "Food & Dining"
        every { intent.getStringExtra("from_bank") } returns "HDFC"
        every { intent.getStringExtra("from_account") } returns "1111"
        // missing to_bank and to_account

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("TRANSFER requires") == true)
        coVerify(exactly = 0) { addTransactionUseCase.executeTransfer(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun create_transferWithCashAutoResolves() = runTest {
        val existingAccount = AccountBalanceEntity(
            bankName = "XYZ Bank",
            accountLast4 = "9999",
            accountType = "SAVINGS",
            balance = BigDecimal("10000.00"),
            currency = "INR",
            timestamp = LocalDateTime.now()
        )
        coEvery { accountBalanceRepository.getAllLatestBalancesOnce(bypassDemo = true) } returns listOf(existingAccount)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 500.0
        every { intent.getStringExtra("type") } returns "TRANSFER"
        // No merchant or category provided -> should default to Transfer and Others
        every { intent.getStringExtra("from_bank") } returns "XYZ Bank"
        // No from_account provided -> should auto-resolve to 9999 since XYZ Bank has only 1 account
        every { intent.getStringExtra("to_bank") } returns "Cash"
        // No to_account provided -> should auto-resolve to CASH

        coEvery {
            addTransactionUseCase.executeTransfer(
                amount = any(),
                date = any(),
                notes = any(),
                reference = any(),
                tags = any(),
                currency = any(),
                fromBankName = "XYZ Bank",
                fromLast4 = "9999",
                toBankName = "Cash",
                toLast4 = "CASH",
                bypassDemo = true
            )
        } returns 201L

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        assertEquals("CREATE", result.action)
        assertEquals(201L, result.transactionId)

        coVerify(exactly = 1) {
            addTransactionUseCase.executeTransfer(
                amount = BigDecimal.valueOf(500.0),
                date = any(),
                notes = null,
                reference = null,
                tags = emptyList(),
                currency = "INR",
                fromBankName = "XYZ Bank",
                fromLast4 = "9999",
                toBankName = "Cash",
                toLast4 = "CASH",
                bypassDemo = true
            )
        }
    }

    @Test
    fun edit_missingSearchFilter_fails() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_EDIT
        every { intent.getStringExtra("new_notes") } returns "Updated notes"

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("At least one search/filter criterion is required") == true)
    }

    @Test
    fun edit_matchingTransaction_updatesWithBypassDemo() = runTest {
        val existingTx = TransactionEntity(
            id = 55L,
            amount = BigDecimal("200.00"),
            merchantName = "Old Merchant",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            bankName = "HDFC",
            accountNumber = "1234",
            currency = "INR",
            transactionHash = "hash55",
            isDeleted = false
        )
        coEvery { transactionRepository.getAllTransactionsList(bypassDemo = true) } returns listOf(existingTx)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_EDIT
        every { intent.hasExtra("filter_id") } returns true
        every { intent.getLongExtra("filter_id", any()) } returns 55L
        every { intent.hasExtra("new_amount") } returns true
        every { intent.getDoubleExtra("new_amount", any()) } returns 250.0
        every { intent.getStringExtra("new_notes") } returns "Revised amount"

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        assertEquals("EDIT", result.action)
        assertEquals(1, result.affectedCount)

        coVerify {
            accountBalanceRepository.applyTransactionBalanceShift(
                original = existingTx,
                updated = match { it.amount.compareTo(BigDecimal.valueOf(250.0)) == 0 && it.description == "Revised amount" },
                bypassDemo = true
            )
            transactionRepository.updateTransaction(
                transaction = match { it.id == 55L && it.amount.compareTo(BigDecimal.valueOf(250.0)) == 0 && it.description == "Revised amount" },
                bypassDemo = true
            )
        }
    }

    @Test
    fun edit_incompatibleTypeAndCategory_failsWithoutUpdating() = runTest {
        val existingTx = TransactionEntity(
            id = 60L,
            amount = BigDecimal("100.00"),
            merchantName = "Grocery",
            category = "Food & Dining", // Expense category
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            currency = "INR",
            transactionHash = "hash60",
            isDeleted = false
        )
        coEvery { transactionRepository.getAllTransactionsList(bypassDemo = true) } returns listOf(existingTx)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_EDIT
        every { intent.hasExtra("filter_id") } returns true
        every { intent.getLongExtra("filter_id", any()) } returns 60L
        every { intent.getStringExtra("new_type") } returns "INCOME" // Incompatible with Food & Dining

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("incompatible with new type INCOME") == true)
        coVerify(exactly = 0) { transactionRepository.updateTransaction(any(), any()) }
    }

    @Test
    fun delete_missingSearchFilter_fails() = runTest {
        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_DELETE

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("At least one search/filter criterion is required") == true)
    }

    @Test
    fun delete_matchingTransactions_callsUseCaseWithBypassDemo() = runTest {
        val existingTx = TransactionEntity(
            id = 77L,
            amount = BigDecimal("50.00"),
            merchantName = "Snack Bar",
            category = "Food & Dining",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            currency = "INR",
            transactionHash = "hash77",
            isDeleted = false
        )
        coEvery { transactionRepository.getAllTransactionsList(bypassDemo = true) } returns listOf(existingTx)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_DELETE
        every { intent.hasExtra("filter_merchant") } returns false
        every { intent.getStringExtra("filter_merchant") } returns "Snack"

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        assertEquals("DELETE", result.action)
        assertEquals(1, result.affectedCount)

        coVerify(exactly = 1) {
            deleteTransactionUseCase.invoke(
                transactions = listOf(existingTx),
                hardDelete = false,
                bypassDemo = true
            )
        }
    }

    @Test
    fun create_withValidLocation_savesLocation() = runTest {
        coEvery {
            addTransactionUseCase.execute(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), bypassDemo = true, isTagReviewed = any()
            )
        } returns 101L

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_CREATE
        every { intent.hasExtra("amount") } returns true
        every { intent.getDoubleExtra("amount", any()) } returns 250.0
        every { intent.getStringExtra("merchant") } returns "Coffee Shop"
        every { intent.getStringExtra("category") } returns "Food & Dining"
        every { intent.hasExtra("latitude") } returns true
        every { intent.getDoubleExtra("latitude", any()) } returns 12.9716
        every { intent.hasExtra("longitude") } returns true
        every { intent.getDoubleExtra("longitude", any()) } returns 77.5946

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        coVerify(exactly = 1) {
            transactionLocationRepository.saveLocation(101L, 12.9716, 77.5946, null)
        }
    }

    @Test
    fun edit_manualTransaction_newLocation_updatesLocation() = runTest {
        val manualTx = TransactionEntity(
            id = 202L,
            amount = BigDecimal("150.00"),
            merchantName = "Book Store",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            currency = "INR",
            transactionHash = "hash202",
            smsBody = null,
            isDeleted = false
        )
        coEvery { transactionRepository.getAllTransactionsList(bypassDemo = true) } returns listOf(manualTx)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_EDIT
        every { intent.hasExtra("filter_id") } returns true
        every { intent.getLongExtra("filter_id", any()) } returns 202L
        every { intent.hasExtra("new_latitude") } returns true
        every { intent.getDoubleExtra("new_latitude", any()) } returns 13.0827
        every { intent.hasExtra("new_longitude") } returns true
        every { intent.getDoubleExtra("new_longitude", any()) } returns 80.2707

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        coVerify(exactly = 1) {
            transactionLocationRepository.saveLocation(202L, 13.0827, 80.2707, null)
        }
    }

    @Test
    fun edit_smsTransaction_locationEditIgnored() = runTest {
        val smsTx = TransactionEntity(
            id = 303L,
            amount = BigDecimal("500.00"),
            merchantName = "Supermarket",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            currency = "INR",
            transactionHash = "hash303",
            smsBody = "Spent Rs 500 at Supermarket",
            isDeleted = false
        )
        coEvery { transactionRepository.getAllTransactionsList(bypassDemo = true) } returns listOf(smsTx)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_EDIT
        every { intent.hasExtra("filter_id") } returns true
        every { intent.getLongExtra("filter_id", any()) } returns 303L
        every { intent.hasExtra("new_latitude") } returns true
        every { intent.getDoubleExtra("new_latitude", any()) } returns 13.0827
        every { intent.hasExtra("new_longitude") } returns true
        every { intent.getDoubleExtra("new_longitude", any()) } returns 80.2707

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        // Should NOT save or modify location for SMS transactions
        coVerify(exactly = 0) {
            transactionLocationRepository.saveLocation(any(), any(), any(), any())
            transactionLocationRepository.deleteLocation(any())
        }
    }

    @Test
    fun edit_manualTransaction_removeLocation_deletesLocation() = runTest {
        val manualTx = TransactionEntity(
            id = 404L,
            amount = BigDecimal("150.00"),
            merchantName = "Book Store",
            category = "Shopping",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            currency = "INR",
            transactionHash = "hash404",
            smsBody = null,
            isDeleted = false
        )
        coEvery { transactionRepository.getAllTransactionsList(bypassDemo = true) } returns listOf(manualTx)

        val intent = mockk<Intent>(relaxed = true)
        every { intent.action } returns AutomationBroadcastReceiver.ACTION_EDIT
        every { intent.hasExtra("filter_id") } returns true
        every { intent.getLongExtra("filter_id", any()) } returns 404L
        every { intent.hasExtra("remove_location") } returns true
        every { intent.getBooleanExtra("remove_location", any()) } returns true

        val result = AutomationBroadcastReceiver.processIntent(null, intent, entryPoint)
        assertTrue(result.success)
        coVerify(exactly = 1) {
            transactionLocationRepository.deleteLocation(404L)
        }
    }
}
