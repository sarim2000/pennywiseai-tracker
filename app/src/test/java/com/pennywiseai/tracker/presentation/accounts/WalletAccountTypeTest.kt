package com.pennywiseai.tracker.presentation.accounts

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.domain.model.toAccountType
import com.pennywiseai.tracker.domain.model.toDatabaseString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class WalletAccountTypeTest {
    @Test
    fun `wallet with no identifier saves under the marker SMS wallets use`() {
        assertEquals(AccountBalanceEntity.WALLET_ACCOUNT_MARKER, accountIdentifier(AccountType.WALLET, ""))
        assertTrue(isAccountFormValid("PhonePe Wallet", "", "100", AccountType.WALLET))
    }

    @Test
    fun `wallet keeps a typed identifier`() {
        assertEquals("UPILITE", accountIdentifier(AccountType.WALLET, "UPILITE"))
        assertTrue(isAccountFormValid("PhonePe Wallet", "UPILITE", "100", AccountType.WALLET))
    }

    @Test
    fun `cash still falls back to CASH`() {
        assertEquals("CASH", accountIdentifier(AccountType.CASH, ""))
    }

    @Test
    fun `savings current and credit still need exactly 4 digits`() {
        listOf(AccountType.SAVINGS, AccountType.CURRENT, AccountType.CREDIT).forEach {
            assertFalse(isAccountFormValid("Bank", "", "100", it))
            assertFalse(isAccountFormValid("Bank", "123", "100", it))
            assertTrue(isAccountFormValid("Bank", "1234", "100", it))
        }
    }

    @Test
    fun `validity depends on the type, so switching type must recompute it`() {
        assertFalse(isAccountFormValid("Bank", "", "100", AccountType.SAVINGS))
        assertTrue(isAccountFormValid("Bank", "", "100", AccountType.WALLET))
    }

    @Test
    fun `wallet round-trips through the stored string and an unknown value falls back to savings`() {
        assertEquals("WALLET", AccountType.WALLET.toDatabaseString())
        assertEquals(AccountType.WALLET, "WALLET".toAccountType())
        assertEquals(AccountType.SAVINGS, "SOMETHING_NEW".toAccountType())
    }

    @Test
    fun `wallet entity maps cleanly to WALLET AccountType`() {
        val acct = AccountBalanceEntity(
            bankName = "PhonePe Wallet", accountLast4 = "WALLET", balance = BigDecimal("100"),
            timestamp = LocalDateTime.of(2026, 11, 1, 9, 0), accountType = "WALLET",
        )
        assertEquals(AccountType.WALLET, acct.getAccountType())
    }

    @Test
    fun `changing type drops a filled-in default and an identifier too long for 4 digits`() {
        assertEquals("", identifierAfterTypeChange(AccountType.CASH, AccountType.WALLET, "CASH"))
        assertEquals("", identifierAfterTypeChange(AccountType.WALLET, AccountType.SAVINGS, "WALLET"))
        assertEquals("", identifierAfterTypeChange(AccountType.WALLET, AccountType.SAVINGS, "UPILITE"))
        assertEquals("UPILITE", identifierAfterTypeChange(AccountType.WALLET, AccountType.CASH, "UPILITE"))
        assertEquals("1234", identifierAfterTypeChange(AccountType.SAVINGS, AccountType.CREDIT, "1234"))
        assertEquals("1234", identifierAfterTypeChange(AccountType.SAVINGS, AccountType.WALLET, "1234"))
    }
}
