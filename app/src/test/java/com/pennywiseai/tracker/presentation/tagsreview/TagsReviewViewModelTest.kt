package com.pennywiseai.tracker.presentation.tagsreview

import android.app.NotificationManager
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class TagsReviewViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var transactionRepository: TransactionRepository
    private lateinit var tagRepository: TagRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var ignoredAccountsStore: IgnoredAccountsStore

    private val tx1 = TransactionEntity(
        id = 1L,
        amount = BigDecimal("250.00"),
        merchantName = "Swiggy",
        category = "Food & Dining",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 12, 5, 13, 0),
        bankName = "HDFC",
        accountNumber = "1234",
        transactionHash = "h1",
        isTagReviewed = false
    )

    private val tx2 = TransactionEntity(
        id = 2L,
        amount = BigDecimal("900.00"),
        merchantName = "BigBasket",
        category = "Groceries",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 12, 5, 10, 0),
        bankName = "HDFC",
        accountNumber = "1234",
        transactionHash = "h2",
        isTagReviewed = false
    )

    private val ignoredTx = TransactionEntity(
        id = 3L,
        amount = BigDecimal("100.00"),
        merchantName = "Other",
        category = "Shopping",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 12, 5, 9, 0),
        bankName = "ICICI",
        accountNumber = "9999",
        transactionHash = "h3",
        isTagReviewed = false
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = mockk(relaxed = true)
        every { context.getSystemService(Context.NOTIFICATION_SERVICE) } returns mockk<NotificationManager>(relaxed = true)
        transactionRepository = mockk(relaxed = true)
        tagRepository = mockk(relaxed = true)
        categoryRepository = mockk(relaxed = true)
        ignoredAccountsStore = mockk(relaxed = true)

        every { ignoredAccountsStore.keys() } returns setOf("ICICI_9999")
        every { categoryRepository.getAllCategories() } returns flowOf(
            listOf(
                CategoryEntity(id = 1L, name = "Food & Dining", color = "#FF0000", defaultTag = "WANTS"),
                CategoryEntity(id = 2L, name = "Groceries", color = "#00FF00", defaultTag = "NEEDS")
            )
        )
        every { tagRepository.observeTransactionTagNames() } returns flowOf(
            mapOf(1L to listOf("WANTS")) // tx2 has no explicit cross-ref, falls back to category default NEEDS
        )
        every { transactionRepository.observeUnreviewedTagTransactions() } returns flowOf(listOf(tx1, tx2, ignoredTx))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `loads unreviewed items filtering ignored accounts and resolving default tags`() = runTest {
        val vm = TagsReviewViewModel(
            context = context,
            savedStateHandle = SavedStateHandle(),
            transactionRepository = transactionRepository,
            tagRepository = tagRepository,
            categoryRepository = categoryRepository,
            ignoredAccountsStore = ignoredAccountsStore
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertFalse(state.hasPendingChanges)
        assertEquals(2, state.items.size)
        assertEquals(ReviewClassification.WANTS, state.items[0].currentClassification)
        assertEquals(ReviewClassification.NEEDS, state.items[1].currentClassification)
    }

    @Test
    fun `toggle and undo work in draft without writing to repositories until save`() = runTest {
        val vm = TagsReviewViewModel(
            context = context,
            savedStateHandle = SavedStateHandle(),
            transactionRepository = transactionRepository,
            tagRepository = tagRepository,
            categoryRepository = categoryRepository,
            ignoredAccountsStore = ignoredAccountsStore
        )
        advanceUntilIdle()

        vm.toggleTransactionTag(1L)
        assertTrue(vm.uiState.value.hasPendingChanges)
        assertEquals(ReviewClassification.NEEDS, vm.uiState.value.items.first { it.transaction.id == 1L }.currentClassification)
        assertTrue(vm.uiState.value.items.first { it.transaction.id == 1L }.isEdited)

        // Nothing written before SAVE
        coVerify(exactly = 0) { tagRepository.applyTagChanges(any(), any(), any()) }
        coVerify(exactly = 0) { transactionRepository.markTagsReviewed(any(), any()) }

        vm.undoLastChange()
        assertFalse(vm.uiState.value.hasPendingChanges)
        assertEquals(ReviewClassification.WANTS, vm.uiState.value.items.first { it.transaction.id == 1L }.currentClassification)
    }

    @Test
    fun `saveAndMarkReviewed persists only edited tags and marks all displayed rows reviewed`() = runTest {
        val vm = TagsReviewViewModel(
            context = context,
            savedStateHandle = SavedStateHandle(),
            transactionRepository = transactionRepository,
            tagRepository = tagRepository,
            categoryRepository = categoryRepository,
            ignoredAccountsStore = ignoredAccountsStore
        )
        advanceUntilIdle()

        vm.toggleTransactionTag(1L)
        var completed = false
        vm.saveAndMarkReviewed { completed = true }
        advanceUntilIdle()

        assertTrue(completed)
        coVerify(exactly = 1) { tagRepository.applyTagChanges(1L, listOf("NEEDS"), listOf("WANTS")) }
        coVerify(exactly = 0) { tagRepository.applyTagChanges(2L, any(), any()) }
        coVerify(exactly = 1) { transactionRepository.markTagsReviewed(listOf(1L, 2L), false) }
    }

    @Test
    fun `markAllReviewedWithoutEdits marks all reviewed without modifying tags`() = runTest {
        val vm = TagsReviewViewModel(
            context = context,
            savedStateHandle = SavedStateHandle(),
            transactionRepository = transactionRepository,
            tagRepository = tagRepository,
            categoryRepository = categoryRepository,
            ignoredAccountsStore = ignoredAccountsStore
        )
        advanceUntilIdle()

        var completed = false
        vm.markAllReviewedWithoutEdits { completed = true }
        advanceUntilIdle()

        assertTrue(completed)
        coVerify(exactly = 0) { tagRepository.applyTagChanges(any(), any(), any()) }
        coVerify(exactly = 1) { transactionRepository.markTagsReviewed(listOf(1L, 2L), false) }
    }

    @Test
    fun `window arguments query bounded transactions`() = runTest {
        val zone = ZoneId.systemDefault()
        val startMillis = LocalDateTime.of(2026, 12, 4, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val endMillis = LocalDateTime.of(2026, 12, 5, 0, 0).atZone(zone).toInstant().toEpochMilli()
        coEvery { transactionRepository.getUnreviewedTagTransactionsBetween(any(), any()) } returns listOf(tx1)

        val vm = TagsReviewViewModel(
            context = context,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "windowStartMillis" to startMillis,
                    "windowEndMillis" to endMillis
                )
            ),
            transactionRepository = transactionRepository,
            tagRepository = tagRepository,
            categoryRepository = categoryRepository,
            ignoredAccountsStore = ignoredAccountsStore
        )
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.items.size)
        assertEquals(1L, vm.uiState.value.items[0].transaction.id)
        coVerify(exactly = 1) { transactionRepository.getUnreviewedTagTransactionsBetween(any(), any()) }
    }
}
