package com.pennywiseai.tracker.domain.security

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.presentation.accounts.AccountType
import com.pennywiseai.tracker.utils.AmountPrivacy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class PrivacyLockSensitiveDataTest {

    @Test
    fun testAmountPrivacyShouldMaskIncome_whenSettingEnabledAndLocked() {
        AmountPrivacy.hidden = false
        AmountPrivacy.incomeUnlocked = false

        assertTrue(AmountPrivacy.shouldMaskIncome(isSettingEnabled = true))
        assertFalse(AmountPrivacy.shouldMaskIncome(isSettingEnabled = false))
    }

    @Test
    fun testAmountPrivacyShouldMaskIncome_whenSettingEnabledAndUnlocked() {
        AmountPrivacy.hidden = false
        AmountPrivacy.incomeUnlocked = true

        assertFalse(AmountPrivacy.shouldMaskIncome(isSettingEnabled = true))
    }

    @Test
    fun testAmountPrivacyShouldMaskIncome_whenHiddenEverywhere() {
        AmountPrivacy.hidden = true
        AmountPrivacy.incomeUnlocked = true

        assertTrue(AmountPrivacy.shouldMaskIncome(isSettingEnabled = false))
    }

    @Test
    fun testAccountFilteringInLockedMode() {
        val cashAccount = AccountBalanceEntity(
            id = 1,
            bankName = "Cash",
            accountLast4 = "",
            balance = BigDecimal("500"),
            timestamp = LocalDateTime.now(),
            accountType = "CASH"
        )
        val savingsAccount = AccountBalanceEntity(
            id = 2,
            bankName = "HDFC Bank",
            accountLast4 = "1234",
            balance = BigDecimal("50000"),
            timestamp = LocalDateTime.now(),
            accountType = "SAVINGS"
        )
        val accounts = listOf(cashAccount, savingsAccount)

        val isPrivacyLocked = true
        val visibleAccounts = if (isPrivacyLocked) {
            accounts.filter { it.getAccountType() == AccountType.CASH }
        } else {
            accounts
        }

        assertEquals(1, visibleAccounts.size)
        assertEquals("Cash", visibleAccounts.first().bankName)
    }

    @Test
    fun testSensitiveTransactionTypes() {
        val incomeTx = TransactionEntity(
            merchantName = "Employer Corp",
            category = "Income",
            amount = BigDecimal("10000"),
            transactionType = TransactionType.INCOME,
            dateTime = LocalDateTime.now(),
            transactionHash = "hash1"
        )
        val investTx = TransactionEntity(
            merchantName = "Mutual Fund XYZ",
            category = "Investment",
            amount = BigDecimal("5000"),
            transactionType = TransactionType.INVESTMENT,
            dateTime = LocalDateTime.now(),
            transactionHash = "hash2"
        )
        val expenseTx = TransactionEntity(
            merchantName = "Grocery Store",
            category = "Shopping",
            amount = BigDecimal("150"),
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.now(),
            transactionHash = "hash3"
        )

        fun isSensitive(tx: TransactionEntity): Boolean =
            tx.transactionType == TransactionType.INCOME || tx.transactionType == TransactionType.INVESTMENT

        assertTrue(isSensitive(incomeTx))
        assertTrue(isSensitive(investTx))
        assertFalse(isSensitive(expenseTx))
    }
}
