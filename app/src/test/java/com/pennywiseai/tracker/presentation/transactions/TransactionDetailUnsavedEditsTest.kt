package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.TransactionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
    fun `a number typed on a row without a bank drops the bank picked before it`() {
        coEvery { transactions.getTransactionById(1) } returns stored.copy(accountNumber = "2222", bankName = null)
        val vm = openedVm()
        vm.enterEditMode()
        vm.selectAccount("9999", "Axis Bank")
        vm.updateAccountNumber("2222")
        assertEquals(null, vm.editableTransaction.value!!.bankName)
    }

    @Test
    fun `a full number typed out is saved as the listed account it names`() = runTest(UnconfinedTestDispatcher()) {
        coEvery { transactions.getTransactionById(1) } returns stored.copy(accountNumber = "2222", bankName = "HDFC Bank")
        every { accounts.getAllLatestBalances() } returns flowOf(
            listOf(AccountBalanceEntity(bankName = "ICICI Bank", accountLast4 = "3333", balance = BigDecimal.TEN, timestamp = stored.dateTime))
        )
        val vm = openedVm()
        backgroundScope.launch { vm.availableAccounts.collect {} }
        vm.enterEditMode()
        vm.updateAccountNumber("XXXXXX3333")
        val saved = vm.withResolvedAccount(vm.editableTransaction.value!!)
        assertEquals("ICICI Bank" to "3333", saved.bankName to saved.accountNumber)

        vm.updateTransactionType(TransactionType.TRANSFER)
        vm.updateFromAccount("4444", "Axis Bank")
        val moved = vm.editableTransaction.value!!
        assertEquals("the row follows its own leg", "Axis Bank" to "4444", moved.bankName to moved.accountNumber)

        // Out of Transfer and back with a number typed in the leg: still one account.
        vm.updateFromAccount("XXXXXX3333")
        vm.updateTransactionType(TransactionType.EXPENSE)
        vm.updateTransactionType(TransactionType.TRANSFER)
        vm.updateFromAccount("5555", "Kotak Bank")
        val back = vm.editableTransaction.value!!
        assertEquals("Kotak Bank" to "5555", back.bankName to back.accountNumber)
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
