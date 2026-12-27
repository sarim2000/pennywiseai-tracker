package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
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
import java.time.LocalDateTime

/** Back asks before discarding an edit only while the edit differs from how it opened. */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailUnsavedEditsTest {
    private val stored = TransactionEntity(
        id = 1, amount = BigDecimal("40"), merchantName = "Store A", category = "Others",
        transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 1, 1, 10, 0),
        transactionHash = "h"
    )
    private val transactions = mockk<TransactionRepository>(relaxed = true) {
        coEvery { getTransactionById(1) } returns stored
        coEvery { hasSplits(1) } returns false
    }
    private val prefs = mockk<com.pennywiseai.tracker.data.preferences.UserPreferencesRepository>(relaxed = true) {
        every { unifiedCurrencyMode } returns flowOf(false)
    }

    private val accounts = mockk<com.pennywiseai.tracker.data.repository.AccountBalanceRepository>(relaxed = true) {
        every { profileAccountKeys() } returns flowOf(emptyMap())
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun openedVm() = TransactionDetailViewModel(
        transactions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        accounts, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), prefs, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
    ).apply { loadTransaction(1) }

    @Test
    fun `typing the number back after picking another account restores its bank`() {
        coEvery { transactions.getTransactionById(1) } returns stored.copy(accountNumber = "2222", bankName = "HDFC Bank")
        val vm = openedVm()
        vm.enterEditMode()
        vm.selectAccount("9999", "Axis Bank")
        assertEquals("Axis Bank", vm.resolvedBankName(vm.editableTransaction.value!!))
        vm.updateAccountNumber(null)
        vm.updateAccountNumber("2222")
        assertEquals("HDFC Bank", vm.resolvedBankName(vm.editableTransaction.value!!))
        assertFalse(vm.hasUnsavedEdits.value)
    }

    @Test
    fun `an edit is unsaved only while it differs from the opened transaction`() {
        val vm = openedVm()
        vm.enterEditMode()
        assertFalse("opening the editor changes nothing", vm.hasUnsavedEdits.value)
        vm.updateAmount("55")
        assertTrue(vm.hasUnsavedEdits.value)
        vm.updateAmount("40")
        assertFalse("typing the amount back is no change", vm.hasUnsavedEdits.value)
        vm.updateAmount("55")
        vm.cancelEdit()
        assertFalse(vm.hasUnsavedEdits.value)
    }
}
