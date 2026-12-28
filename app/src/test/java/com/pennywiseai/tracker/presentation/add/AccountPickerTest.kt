package com.pennywiseai.tracker.presentation.add

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class AccountPickerTest {
    private fun account(bank: String, last4: String, alias: String? = null) = AccountBalanceEntity(
        bankName = bank, accountLast4 = last4, balance = BigDecimal.ONE, timestamp = LocalDateTime.of(2026, 12, 1, 9, 0), alias = alias
    )

    private val accounts = listOf(account("Zed Bank", "1111"), account("abc Bank", "2222"), account("Zed Bank", "3333", alias = "Rent"))

    @Test
    fun `accounts are listed by the name shown, whatever its case`() {
        assertEquals(listOf("2222", "3333", "1111"), accounts.byName().map { it.accountLast4 })
    }

    @Test
    fun `a search finds an account by its name, bank or number`() {
        fun found(query: String) = accounts.matching(query).map { it.accountLast4 }
        assertEquals(listOf("3333"), found("rent"))
        assertEquals(listOf("1111", "3333"), found(" zed"))
        assertEquals(listOf("2222"), found("222"))
        assertEquals(3, found("").size)
        assertEquals(emptyList<String>(), found("nothing"))
    }
}
