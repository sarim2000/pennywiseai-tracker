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
}
