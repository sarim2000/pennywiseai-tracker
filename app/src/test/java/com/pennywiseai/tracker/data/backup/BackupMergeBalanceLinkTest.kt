package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** A merged balance row follows its transaction to the local id, or loses the link; never keeps the backup's id. */
class BackupMergeBalanceLinkTest {
    private fun row(transactionId: Long?) = AccountBalanceEntity(
        id = 7, bankName = "Test Bank", accountLast4 = "1111", balance = BigDecimal("10"),
        timestamp = LocalDateTime.of(2026, 1, 1, 0, 0), transactionId = transactionId
    )

    @Test
    fun `a mapped transaction link follows the local id`() {
        val merged = row(3).remappedForMerge(profileId = 2, oldToNewTransactionIdMap = mapOf(3L to 40L))
        assertEquals(40L, merged.transactionId)
        assertEquals(0L, merged.id)
        assertEquals(2L, merged.profileId)
    }

    @Test
    fun `an unmapped transaction link is dropped, not kept as another transaction's id`() {
        assertNull(row(3).remappedForMerge(profileId = 1, oldToNewTransactionIdMap = mapOf(4L to 40L)).transactionId)
    }

    @Test
    fun `a row with no transaction stays unlinked`() {
        assertNull(row(null).remappedForMerge(profileId = 1, oldToNewTransactionIdMap = mapOf(3L to 40L)).transactionId)
    }

    @Test
    fun `a row landing on the phone's own row keeps the phone's figure and takes the backup's settings`() {
        // The phone booked a 300 expense the backup had deleted: 19700 here, 20000 in the backup.
        val local = row(40).copy(id = 9, balance = BigDecimal("19700"), smsSource = "synthetic sms", sourceType = "TRANSACTION", profileId = 1)
        val merged = row(null).copy(id = 0, balance = BigDecimal("20000"), profileId = 2, accountType = "CREDIT", creditLimit = BigDecimal("50000"))
            .keepingLedgerOf(local)

        assertEquals(BigDecimal("19700"), merged.balance)
        assertEquals(40L, merged.transactionId)
        assertEquals(9L, merged.id)
        assertEquals("synthetic sms", merged.smsSource)
        assertEquals(2L, merged.profileId)
        assertEquals("CREDIT", merged.accountType)
        assertEquals(BigDecimal("50000"), merged.creditLimit) // a limit only the backup has
    }

    @Test
    fun `the phone's figure keeps the phone's currency`() {
        val local = row(null).copy(balance = BigDecimal("20"), currency = "USD")
        val merged = row(null).copy(balance = BigDecimal("1000"), currency = "INR", creditLimit = BigDecimal("5000"), cardBillAmount = BigDecimal("700"))
            .keepingLedgerOf(local)

        assertEquals(BigDecimal("20") to "USD", merged.balance to merged.currency)
        assertNull(merged.creditLimit) // an INR limit is not a USD limit
        assertNull(merged.cardBillAmount)
    }

    @Test
    fun `a row with nothing under it comes in unchanged`() {
        val incoming = row(3)
        assertEquals(incoming, incoming.keepingLedgerOf(null))
    }
}
