package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.widget.WidgetRefresher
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
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailUndoAutoApplyTest {

    private val tx1 = TransactionEntity(
        id = 1L,
        amount = BigDecimal("500.00"),
        merchantName = "Acme Broker",
        category = "Others",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 12, 1, 10, 0),
        transactionHash = "h1"
    )
    private val tx2 = TransactionEntity(
        id = 2L,
        amount = BigDecimal("750.00"),
        merchantName = "Acme Broker",
        category = "Others",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 11, 15, 10, 0),
        transactionHash = "h2"
    )

    private val transactionRepo = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(1L) } returns tx1
        coEvery { hasSplits(1L) } returns false
        coEvery { getActiveTransactionsForMerchant("Acme Broker") } returns listOf(tx1, tx2)
    }
    private val merchantMappingRepo = mockk<MerchantMappingRepository>(relaxed = true)
    private val categoryRepo = mockk<CategoryRepository>(relaxed = true) {
        every { getVisibleCategories() } returns flowOf(
            listOf(CategoryEntity(id = 10L, name = "Mutual Funds", color = "#4CAF50", isIncome = false))
        )
    }
    private val accountBalanceRepo = mockk<AccountBalanceRepository>(relaxed = true)
    private val tagRepo = mockk<TagRepository>(relaxed = true) {
        coEvery { getTagNamesForTransaction(1L) } returns listOf("WANTS")
        every { observeTagNamesForTransaction(1L) } returns flowOf(listOf("WANTS"))
    }
    private val prefs = mockk<UserPreferencesRepository>(relaxed = true) {
        every { unifiedCurrencyMode } returns flowOf(false)
    }

    private fun createViewModel() = TransactionDetailViewModel(
        transactionRepo,
        merchantMappingRepo,
        mockk(relaxed = true),
        categoryRepo,
        accountBalanceRepo,
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        tagRepo,
        mockk(relaxed = true),
        prefs,
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true)
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkObject(WidgetRefresher)
        every { WidgetRefresher.refreshTransactionWidgets(any()) } just runs
    }

    @After
    fun tearDown() {
        unmockkObject(WidgetRefresher)
        Dispatchers.resetMain()
    }

    @Test
    fun `undo after type-category auto-apply leaves sibling transactions and mappings untouched`() = runTest {
        val vm = createViewModel()
        vm.loadTransaction(1L)

        vm.changeTypeWithCategory(
            newType = TransactionType.INVESTMENT,
            newCategory = "Mutual Funds",
            autoApplyToAll = true
        )

        assertEquals(TransactionType.INVESTMENT, vm.transaction.value?.transactionType)
        assertEquals("Mutual Funds", vm.transaction.value?.category)
        coVerify(exactly = 0) { merchantMappingRepo.setMapping(any(), any()) }
        coVerify(exactly = 0) { transactionRepo.updateTransaction(match { it.id == 2L }) }

        vm.undoChanges()

        assertEquals(TransactionType.EXPENSE, vm.transaction.value?.transactionType)
        assertEquals("Others", vm.transaction.value?.category)
        coVerify(exactly = 0) { merchantMappingRepo.setMapping(any(), any()) }
        coVerify(exactly = 0) { transactionRepo.updateTransaction(match { it.id == 2L }) }
        coVerify(exactly = 2) { accountBalanceRepo.applyTransactionBalanceShift(any(), any()) }
    }

    @Test
    fun `committing staged type-category auto-apply updates siblings and merchant mapping`() = runTest {
        val vm = createViewModel()
        vm.loadTransaction(1L)

        vm.changeTypeWithCategory(
            newType = TransactionType.INVESTMENT,
            newCategory = "Mutual Funds",
            autoApplyToAll = true
        )
        vm.commitPendingAutoApplySuspend()

        coVerify(exactly = 1) { merchantMappingRepo.setMapping("acme broker", "Mutual Funds", any()) }
        coVerify(exactly = 1) {
            transactionRepo.updateTransaction(
                match {
                    it.id == 2L &&
                        it.transactionType == TransactionType.INVESTMENT &&
                        it.category == "Mutual Funds"
                }
            )
        }
        coVerify(exactly = 1) { transactionRepo.stripMandatoryBudgetTags(listOf(2L)) }
    }
}
