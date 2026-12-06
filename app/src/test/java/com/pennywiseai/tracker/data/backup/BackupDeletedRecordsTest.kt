package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** #1690: a restore writes a deleted SMS row back as deleted, so a rescan skips that SMS. */
class BackupDeletedRecordsTest {
    private val inserted = mutableListOf<TransactionEntity>()
    private val dao = mockk<TransactionDao> {
        coEvery { insertTransaction(any()) } answers { inserted += firstArg<TransactionEntity>(); 1L }
        coEvery { getAnyBySmsBetween(any(), any(), any(), any()) } returns null
    }
    private val database = mockk<PennyWiseDatabase> { every { transactionDao() } returns dao }
    private val importer = BackupImporter(mockk(relaxed = true), database, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    private val deleted = TransactionEntity(id = 12, amount = BigDecimal("250.00"), merchantName = "Example store",
        category = "Shopping", transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 1, 1, 9, 30), transactionHash = "DELETED_12_synthetic-hash",
        smsBody = "Synthetic debit of 250.00 at Example store", smsSender = "EXMPLBNK", isDeleted = true,
        profileId = 5, loanId = 3, groupId = 4, reimbursedById = 9)

    @Test
    fun fullRestoreKeepsTheRowDeletedWithItsIdAndNoLinks() = runBlocking {
        var skipped = 0
        importer.restoreDeletedRecords(listOf(deleted), keepIds = true, { if (it == 5L) 1L else null }) { skipped++ }

        assertEquals(listOf(deleted.copy(profileId = 1, loanId = null, groupId = null, reimbursedById = null)), inserted)
        assertEquals(0, skipped)
    }

    @Test
    fun mergeKeepsTheRowDeletedUnderANewId() = runBlocking {
        importer.restoreDeletedRecords(listOf(deleted), keepIds = false, { null }) { }

        val row = inserted.single()
        assertEquals(0L, row.id)
        assertEquals(true, row.isDeleted)
        assertEquals("MERGED_DELETED_12_synthetic-hash", row.transactionHash) // never the hash a local delete writes
        assertEquals(deleted.smsBody to deleted.smsSender, row.smsBody to row.smsSender)
    }

    @Test
    fun mergeSkipsAnSmsThisPhoneAlreadyHas() = runBlocking {
        // A rescan before the merge booked the SMS again under the same id: its later delete would write this hash.
        coEvery { dao.getAnyBySmsBetween(deleted.smsBody!!, deleted.smsSender, deleted.dateTime, deleted.dateTime) } returns
            deleted.copy(isDeleted = false, transactionHash = "synthetic-hash")

        importer.restoreDeletedRecords(listOf(deleted), keepIds = false, { null }) { }

        assertEquals(emptyList<TransactionEntity>(), inserted)
    }
}
