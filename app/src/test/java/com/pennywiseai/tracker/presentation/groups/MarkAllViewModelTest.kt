package com.pennywiseai.tracker.presentation.groups

import androidx.lifecycle.SavedStateHandle
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class MarkAllViewModelTest {
    private val rows = MutableStateFlow(listOf(txn(1), txn(2), txn(3)))
    private val repository = mockk<TransactionGroupRepository>(relaxed = true)

    private fun txn(id: Long) = TransactionEntity(
        id = id,
        amount = BigDecimal("10"),
        merchantName = "Synthetic shop",
        category = "Others",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 12, 2, 10, 0),
        transactionHash = "h$id",
        groupId = 9
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { repository.getGroupById(9) } returns TransactionGroupEntity(id = 9, name = "Synthetic group")
        every { repository.getTransactionsForGroup(9) } returns rows
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(): TransactionGroupDetailViewModel {
        val gate = mockk<EntitlementGate>()
        every { gate.isProEntitled } returns MutableStateFlow(false)
        return TransactionGroupDetailViewModel(repository, gate, SavedStateHandle(mapOf("groupId" to 9L)))
    }

    @Test
    fun aRowThatJoinedWhileTheDialogWasOpenIsNotMarked() {
        val vm = viewModel()
        vm.requestMarkAll()
        assertEquals(listOf(1L, 2L, 3L), vm.uiState.value.markAllIds)

        rows.value = rows.value + txn(4)
        coEvery { repository.markGroupReimbursable(9, listOf(1L, 2L, 3L)) } returns listOf(1L, 2L, 3L)
        vm.confirmMarkAll()

        coVerify(exactly = 1) { repository.markGroupReimbursable(9, listOf(1L, 2L, 3L)) }
        assertEquals(listOf(1L, 2L, 3L), vm.uiState.value.marked!!.ids)
        assertNull(vm.uiState.value.markAllIds)
    }

    @Test
    fun aFailedMarkSaysSoAndLeavesTheActionAvailable() {
        val vm = viewModel()
        coEvery { repository.markGroupReimbursable(any(), any()) } throws IllegalStateException("db")
        vm.requestMarkAll()
        vm.confirmMarkAll()

        assertEquals(MarkError.MARK, vm.uiState.value.markError)
        assertNull(vm.uiState.value.marked)
        vm.requestMarkAll()
        assertNotNull(vm.uiState.value.markAllIds)
    }

    @Test
    fun aFailedUndoKeepsTheBatchForRetryAndSaysSo() {
        val vm = viewModel()
        coEvery { repository.markGroupReimbursable(any(), any()) } returns listOf(1L, 2L)
        vm.requestMarkAll()
        vm.confirmMarkAll()
        val batch = vm.uiState.value.marked!!

        coEvery { repository.undoGroupReimbursable(any()) } throws IllegalStateException("db")
        vm.undoMarkAll(batch)

        assertEquals(MarkError.UNDO, vm.uiState.value.markError)
        assertEquals(listOf(1L, 2L), vm.uiState.value.marked!!.ids)
    }
}
