package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #876: the edit screen showed "Wallet" after picking HDFC ••1155. */
class AccountMatchForTest {
    private fun acc(bank: String, last4: String, name: String) =
        TransactionDetailViewModel.AccountInfo(bankName = bank, accountLast4 = last4, displayName = name, isCreditCard = false)

    private val wallet = acc("Paytm", "1155", "Wallet")
    private val hdfc = acc("HDFC Bank", "1155", "HDFC Bank ••1155")
    private val shortNumber = acc("Cash Box", "55", "Cash Box")

    @Test
    fun `same number on two accounts is told apart by bank`() {
        assertEquals(hdfc, listOf(wallet, hdfc).matchFor("1155", "HDFC Bank"))
        assertEquals(wallet, listOf(wallet, hdfc).matchFor("1155", "Paytm"))
    }

    @Test
    fun `without a bank an ambiguous number matches nothing`() {
        assertNull(listOf(wallet, hdfc).matchFor("1155", null))
    }

    @Test
    fun `a short last-4 no longer suffix-matches other numbers`() {
        assertEquals(hdfc, listOf(shortNumber, hdfc).matchFor("1155", null))
        assertEquals(shortNumber, listOf(shortNumber, hdfc).matchFor("55", null))
    }

    @Test
    fun `a full account number still matches its last 4`() {
        assertEquals(hdfc, listOf(hdfc).matchFor("XXXXXX1155", "HDFC Bank"))
    }

    @Test
    fun `unknown bank falls back to the only account with that number`() {
        assertEquals(hdfc, listOf(hdfc).matchFor("1155", "Manual Entry"))
    }

    /** An HDFC card linked to its account isn't listed, while an SBI account ends in the same digits. */
    @Test
    fun `another bank's account with the same number is not the row's account`() {
        val sbi = acc("State Bank of India", "2222", "SBI ••2222")
        val row = row("2222", "HDFC Bank")
        assertNull(listOf(sbi).matchFor("2222", "HDFC Bank"))
        assertEquals("HDFC Bank", listOf(sbi).bankFor("2222", "HDFC Bank", row))
        assertEquals("its full number", "HDFC Bank", listOf(sbi).bankFor("XXXXXX2222", "HDFC Bank", row))
        assertEquals("picked from the list", "State Bank of India", listOf(sbi).bankFor("2222", "State Bank of India", row))
    }

    @Test
    fun `a typed number takes the bank of the only account that has it`() {
        val row = row("9999", "Paytm")
        assertEquals("HDFC Bank", listOf(hdfc).bankFor("1155", "Paytm", row))
        assertEquals("the full number", "HDFC Bank", listOf(hdfc).bankFor("XXXXXX1155", "Paytm", row))
        assertEquals("two accounts have it", "Paytm", listOf(wallet, hdfc).bankFor("1155", "Paytm", row))
        assertEquals("nobody has it", "Paytm", listOf(hdfc).bankFor("115", "Paytm", row))
        assertEquals("no known bank", "HDFC Bank", listOf(hdfc).bankFor("1155", "Manual Entry", row("1155", "Manual Entry")))
    }

    private fun row(last4: String, bank: String) = TransactionEntity(
        amount = BigDecimal.ONE, merchantName = "Store", category = "Others", transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 1, 1, 10, 0), transactionHash = "h", accountNumber = last4, bankName = bank
    )

    @Test
    fun `blank number matches nothing`() {
        assertNull(listOf(hdfc).matchFor("", "HDFC Bank"))
    }

    /** #913: a Cash account added without a number is ("Cash", ""). */
    @Test
    fun `blank number matches only the account with that bank and no number`() {
        val cash = acc("Cash", "", "Cash")
        val pettyCash = acc("Petty Cash", "", "Petty Cash")
        assertEquals(cash, listOf(hdfc, pettyCash, cash).matchFor("", "Cash"))
        assertNull(listOf(cash).matchFor("", null))
        assertNull(listOf(cash).matchFor(null, "Cash"))
    }
}
