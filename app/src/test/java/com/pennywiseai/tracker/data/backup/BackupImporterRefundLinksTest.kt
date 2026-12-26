package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.RefundLinkDao
import com.pennywiseai.tracker.data.database.entity.RefundLinkEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

/** Restoring money-back links (#1525) onto the rows a restore put back. */
class BackupImporterRefundLinksTest {
    private val dao = mockk<RefundLinkDao>()
    private val database = mockk<PennyWiseDatabase> { every { refundLinkDao() } returns dao }
    private val importer = BackupImporter(mockk(relaxed = true), database, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    private fun link(purchase: Long, refund: Long, amount: String) =
        RefundLinkEntity(purchaseId = purchase, refundId = refund, amount = BigDecimal(amount))

    init {
        coEvery { dao.link(any(), any(), any()) } answers { secondArg<List<Pair<Long, BigDecimal?>>>().map { it.first to it.second!! } }
    }

    @Test
    fun linksGoOntoTheRemappedRowsWithTheirAmounts() = runBlocking {
        var skipped = 0

        importer.importRefundLinks(listOf(link(1, 3, "200"), link(2, 3, "50.5")), mapOf(1L to 11L, 2L to 12L, 3L to 13L), { true }) { skipped++ }

        assertEquals(0, skipped)
        coVerify { dao.link(11, listOf(13L to BigDecimal("200")), any()) }
        coVerify { dao.link(12, listOf(13L to BigDecimal("50.5")), any()) }
    }

    @Test
    fun aLinkToARowThatDidNotRestoreIsSkippedAndCounted() = runBlocking {
        var skipped = 0

        importer.importRefundLinks(listOf(link(1, 3, "200"), link(4, 3, "10")), mapOf(1L to 11L, 3L to 13L), { true }) { skipped++ }

        assertEquals(1, skipped)
        coVerify(exactly = 1) { dao.link(any(), any(), any()) }
    }

    @Test
    fun onAMergeALinkBetweenTwoMatchedLocalRowsIsLeftToTheDevice() = runBlocking {
        // Rows 1 and 3 matched rows already here; row 2 is new.
        var skipped = 0

        importer.importRefundLinks(listOf(link(1, 3, "200"), link(2, 3, "100")), mapOf(1L to 5L, 2L to 12L, 3L to 7L), { it == 2L }) { skipped++ }

        assertEquals(0, skipped)
        coVerify(exactly = 0) { dao.link(5, any(), any()) }
        coVerify { dao.link(12, listOf(7L to BigDecimal("100")), any()) }
    }

    @Test
    fun aLinkTheRulesRefuseIsSkippedAndCounted() = runBlocking {
        coEvery { dao.link(11, any(), any()) } returns emptyList()
        var skipped = 0

        importer.importRefundLinks(listOf(link(1, 3, "900")), mapOf(1L to 11L, 3L to 13L), { true }) { skipped++ }

        assertEquals(1, skipped)
    }
}
