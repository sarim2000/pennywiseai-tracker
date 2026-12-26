package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** The screen closes when the row it shows is deleted, unless an edit is open (its save reports it, #1629). */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailRowGoneTest {
    private val stored = TransactionEntity(
        id = 1, amount = BigDecimal("40"), merchantName = "Store A", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 1, 1, 10, 0),
        transactionHash = "h"
    )
    private val row = MutableStateFlow<TransactionEntity?>(stored)
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(1) } returns stored
        coEvery { getTransactionById(2) } returns null
        coEvery { getTransactionById(3) } returns stored.copy(id = 3, isDeleted = true)
        coEvery { hasSplits(any()) } returns false
        every { observeTransaction(1) } returns row
    }
    private val prefs = mockk<com.pennywiseai.tracker.data.preferences.UserPreferencesRepository>(relaxed = true) {
        every { unifiedCurrencyMode } returns flowOf(false)
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = TransactionDetailViewModel(
        transactions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), prefs, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
    )

    @Test
    fun `opening a missing or deleted row closes the screen`() {
        assertTrue(viewModel().apply { loadTransaction(2) }.deleteSuccess.value)
        assertTrue(viewModel().apply { loadTransaction(3) }.deleteSuccess.value)
    }

    @Test
    fun `a row deleted elsewhere closes the screen while viewing`() {
        val vm = viewModel().apply { loadTransaction(1) }
        assertFalse(vm.deleteSuccess.value)
        row.value = null
        assertTrue(vm.deleteSuccess.value)
    }

    @Test
    fun `a row deleted elsewhere leaves an open edit alone`() {
        val vm = viewModel().apply { loadTransaction(1) }
        vm.enterEditMode()
        row.value = null
        assertFalse(vm.deleteSuccess.value)
    }
}
