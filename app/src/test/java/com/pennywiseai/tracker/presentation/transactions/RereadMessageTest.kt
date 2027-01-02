package com.pennywiseai.tracker.presentation.transactions

import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** "Read message again": only what the message says differently is offered. */
@OptIn(ExperimentalCoroutinesApi::class)
class RereadMessageTest {
    private val stored = TransactionEntity(
        id = 1, amount = BigDecimal("250"), merchantName = "Test Shop", category = "Shopping",
        transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 1, 10, 9, 0), transactionHash = "h",
        smsBody = "Sent Rs.250.00 From HDFC Bank A/C *1234 To TEST SHOP On 10/01/26 Ref 000000000000",
        smsSender = "AX-HDFCBK-S", bankName = "HDFC Bank", accountNumber = "1234",
    )

    private fun changes(row: TransactionEntity) = row.changesIn(row.readAgain()!!)

    @Test
    fun `a row that reads the same has nothing to update`() {
        assertTrue(stored.canReread())
        assertEquals(emptySet<RereadField>(), changes(stored))
    }

    @Test
    fun `each field read differently is offered`() {
        assertEquals(setOf(RereadField.MERCHANT), changes(stored.copy(merchantName = "At 09:00 Test Shop")))
        assertEquals(setOf(RereadField.AMOUNT), changes(stored.copy(amount = BigDecimal("25"))))
        assertEquals(setOf(RereadField.AMOUNT), changes(stored.copy(currency = "USD")))
        assertEquals(setOf(RereadField.TYPE), changes(stored.copy(transactionType = TransactionType.INCOME)))
    }

    @Test
    fun `a transfer's type is left to the editor`() {
        assertEquals(emptySet<RereadField>(), changes(stored.copy(transactionType = TransactionType.TRANSFER)))
    }

    @Test
    fun `a message that isn't a transaction now reads as none`() {
        assertNull(stored.copy(smsBody = "Your parcel is on its way").readAgain())
    }

    @Test
    fun `a row without a bank message can't be read again`() {
        assertFalse(stored.copy(smsBody = null).canReread())
        assertFalse(stored.copy(smsSender = null).canReread())
        assertFalse(stored.copy(smsSender = "XX-NOBODY").canReread())
    }

    private fun reread(
        row: TransactionEntity,
        rules: List<TransactionRule> = emptyList(),
        learned: String? = null,
        split: Boolean = false,
    ): Set<RereadField> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val transactions = mockk<TransactionRepository>(relaxed = true) {
                coEvery { getTransactionById(1) } returns row
                every { observeTransaction(1) } returns flowOf(row)
                coEvery { hasSplits(1) } returns split
            }
            val viewModel = TransactionDetailViewModel(
                transactions, mockk { coEvery { getCategoryForMerchant(any()) } returns learned }, mockk(relaxed = true),
                mockk(relaxed = true) { coEvery { getCategoryByName(any()) } returns null },
                mockk(relaxed = true) { every { profileAccountKeys() } returns flowOf(emptyMap()) }, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), mockk(relaxed = true),
                mockk<UserPreferencesRepository>(relaxed = true) { every { unifiedCurrencyMode } returns flowOf(false) },
                mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true) {
                    coEvery { getActiveRulesByType(any()) } returns rules
                    coEvery { getMerchantAliases() } returns emptyMap()
                },
                mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
            )
            viewModel.loadTransaction(1)
            viewModel.rereadMessage()
            return runBlocking { withTimeout(10_000) { viewModel.reread.filterNotNull().first() } }.changes
                .also { viewModel.viewModelScope.cancel() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `what the user's rules and learned categories did isn't offered back`() {
        val rule = TransactionRule(
            name = "r",
            conditions = listOf(RuleCondition(TransactionField.CATEGORY, ConditionOperator.EQUALS, "Funds")),
            actions = listOf(RuleAction(TransactionField.TYPE, ActionType.SET, "INVESTMENT")),
        )
        val invested = stored.copy(transactionType = TransactionType.INVESTMENT, category = "Funds")
        assertEquals(emptySet<RereadField>(), reread(invested, listOf(rule), learned = "Funds"))
        assertEquals(setOf(RereadField.TYPE), reread(invested))
    }

    @Test
    fun `a message that names no shop doesn't replace the row's`() {
        // This bank's parser calls it "UPI Payment"; a statement import named the real shop.
        val read = stored.copy(
            smsBody = "Your A/c XX1234 is debited for Rs.250.00 on 10-01-26 via UPI. Ref 000000000000", smsSender = "AX-WBSCBL-S"
        )
        assertEquals("UPI Payment", read.readAgain()!!.merchantName.replace("Upi", "UPI"))
        assertEquals(emptySet<RereadField>(), reread(read))
        // Unless the user's own rule names it.
        val rule = TransactionRule(
            name = "r",
            conditions = listOf(RuleCondition(TransactionField.SMS_TEXT, ConditionOperator.CONTAINS, "UPI")),
            actions = listOf(RuleAction(TransactionField.MERCHANT, ActionType.SET, "Corner Shop")),
        )
        assertEquals(setOf(RereadField.MERCHANT), reread(read, listOf(rule)))
    }

    @Test
    fun `a row with category splits keeps its kind`() {
        val income = stored.copy(transactionType = TransactionType.INCOME)
        assertEquals(setOf(RereadField.TYPE), reread(income))
        assertEquals(emptySet<RereadField>(), reread(income, split = true))
        // Bank or card spending alike: the splits still fit.
        assertEquals(setOf(RereadField.TYPE), reread(stored.copy(transactionType = TransactionType.CREDIT), split = true))
    }
}
