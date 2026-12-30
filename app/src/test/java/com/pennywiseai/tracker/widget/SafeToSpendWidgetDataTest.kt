package com.pennywiseai.tracker.widget

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.domain.spending.safeToSpendState
import com.pennywiseai.tracker.utils.Money
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class SafeToSpendWidgetDataTest {
    private val today = LocalDate.of(2026, 12, 22)
    private val periodEnd = LocalDate.of(2026, 12, 31) // 10 days, today included

    private fun account(balance: String, currency: String = "INR") = AccountBalanceEntity(
        bankName = "Bank $currency",
        accountLast4 = "1234",
        balance = BigDecimal(balance),
        timestamp = LocalDateTime.of(2026, 12, 22, 9, 0),
        currency = currency,
    )

    /** 1 USD = 80 INR; no other pair has a rate. */
    private suspend fun snapshot(vararg accounts: AccountBalanceEntity, budgetLeft: Money? = null, unified: Boolean = false) =
        safeToSpendSnapshot(
            safeToSpendState(accounts.toList(), emptyList(), emptyList(), emptySet(), periodEnd, today, budgetLeft, "INR", unified) { amount, from, _ ->
                if (from == "USD") amount * BigDecimal(80) else null
            },
            today,
        )

    @Test fun `shows an even share of what's left per day`() = runTest {
        val s = snapshot(account("5000"))
        assertEquals("500", s.perDay)
        assertEquals("INR", s.currency)
        assertEquals(periodEnd.toEpochDay(), s.periodEndEpochDay)
    }

    @Test fun `the budget caps it`() = runTest {
        val s = snapshot(account("5000"), budgetLeft = Money(BigDecimal(1000), "INR"))
        assertEquals("100", s.perDay)
        assertTrue(s.isCapped)
        assertNull(snapshot(account("5000"), budgetLeft = Money(BigDecimal(-50), "INR")).perDay)
    }

    @Test fun `another currency is never added in, only converted`() = runTest {
        assertEquals("500", snapshot(account("5000"), account("10", "USD")).perDay)
        assertEquals("580", snapshot(account("5000"), account("10", "USD"), unified = true).perDay)
        assertEquals("500", snapshot(account("5000"), account("10", "EUR"), unified = true).perDay)
    }

    @Test fun `no account is not the same as nothing left`() = runTest {
        val none = snapshot()
        assertTrue(none.isBuilt)
        assertFalse(none.hasAccounts)
        assertFalse(SafeToSpendWidgetDataStore.decode(null).isBuilt)
        assertFalse(SafeToSpendWidgetDataStore.decode("{broken").isBuilt)
    }

    @Test fun `a snapshot survives storage`() = runTest {
        val s = snapshot(account("5000"))
        assertEquals(s, SafeToSpendWidgetDataStore.decode(SafeToSpendWidgetDataStore.encode(s)))
    }
}
