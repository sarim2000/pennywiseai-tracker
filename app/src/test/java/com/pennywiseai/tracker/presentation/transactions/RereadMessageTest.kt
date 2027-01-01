package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** "Read message again": only what the message says differently is offered. */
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
}
