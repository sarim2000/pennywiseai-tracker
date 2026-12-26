package com.pennywiseai.tracker.presentation.accounts

import com.pennywiseai.tracker.domain.model.AccountType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditLimitValidationTest {
    private fun card(limit: String) = AccountFormState(
        bankName = "Bank", accountLast4 = "1234", balance = "100", creditLimit = limit,
        accountType = AccountType.CREDIT, isValid = true
    )

    @Test
    fun `a card limit is blank or above zero, never 0`() {
        assertTrue(isCreditLimitValid(""))
        assertTrue(isCreditLimitValid("50000"))
        assertFalse(isCreditLimitValid("0"))
        assertFalse(isCreditLimitValid("0.00"))
        assertFalse(isCreditLimitValid("."))

        assertTrue(card("").canSave)
        assertTrue(card("50000").canSave)
        assertFalse(card("0").canSave)
        // Only a card has a limit: a leftover one doesn't block another type.
        assertTrue(card("0").copy(accountType = AccountType.SAVINGS).canSave)
    }
}
