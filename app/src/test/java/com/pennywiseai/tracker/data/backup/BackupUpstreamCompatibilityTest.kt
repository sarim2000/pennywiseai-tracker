package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class BackupUpstreamCompatibilityTest {

    private val importer = BackupImporter(
        mockk(relaxed = true),
        mockk<PennyWiseDatabase>(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true)
    )

    @Test
    fun decodesUpstreamBackupWithRefundLinksAndUnknownFields() {
        val rawUpstreamJson = """
            {
              "_format": "PennyWise Backup v1.0",
              "database": {
                "transactions": [
                  {
                    "id": 10,
                    "amount": "1200.00",
                    "merchantName": "Amazon",
                    "category": "Shopping",
                    "transactionType": "EXPENSE",
                    "currency": "INR",
                    "dateTime": "2026-12-01T10:00:00",
                    "transactionHash": "h1",
                    "createdAt": "2026-12-01T10:00:00",
                    "updatedAt": "2026-12-01T10:00:00",
                    "reimbursementStatus": "REIMBURSED",
                    "refundedTotal": "500.00"
                  }
                ],
                "refund_links": [
                  {
                    "id": 1,
                    "purchaseId": 10,
                    "refundId": 20,
                    "amount": "500.00",
                    "createdAt": "2026-12-02T11:30:00"
                  }
                ],
                "trip_exclusions": [
                  { "groupId": 1, "transactionId": 10 }
                ]
              },
              "preferences": {
                "app": {
                  "taught_templates": []
                }
              }
            }
        """.trimIndent()

        val decoded = backupJson.decodeFromString<PennyWiseBackup>(rawUpstreamJson)
        assertEquals(1, decoded.database.transactions.size)
        assertEquals(1, decoded.database.refundLinks.size)
        val link = decoded.database.refundLinks.single()
        assertEquals(10L, link.purchaseId)
        assertEquals(20L, link.refundId)
        assertEquals(0, BigDecimal("500.00").compareTo(link.amount))
    }

    @Test
    fun mergeLinksWithUpstreamRefundsTranslatesAndDeduplicatesPairs() {
        val t1 = LocalDateTime.of(2026, 12, 1, 10, 0)
        val t2 = LocalDateTime.of(2026, 12, 2, 11, 30)
        val existing = listOf(
            TransactionLinkEntity(
                id = 5,
                expenseId = 10L,
                incomeId = 20L,
                expenseAmount = BigDecimal("300.00"),
                incomeAmount = BigDecimal("300.00"),
                createdAt = t1
            )
        )
        val upstreamRefunds = listOf(
            // Duplicate of existing (10, 20) — must not double-add
            UpstreamRefundLinkSnapshot(id = 1, purchaseId = 10L, refundId = 20L, amount = BigDecimal("300.00"), createdAt = t1),
            // New upstream refund link (30, 40)
            UpstreamRefundLinkSnapshot(id = 2, purchaseId = 30L, refundId = 40L, amount = BigDecimal("250.50"), createdAt = t2)
        )

        val merged = importer.mergeLinksWithUpstreamRefunds(existing, upstreamRefunds)
        assertEquals(2, merged.size)
        assertEquals(existing[0], merged[0])
        val translated = merged[1]
        assertEquals(30L, translated.expenseId)
        assertEquals(40L, translated.incomeId)
        assertEquals(0, BigDecimal("250.50").compareTo(translated.expenseAmount))
        assertEquals(0, BigDecimal("250.50").compareTo(translated.incomeAmount))
        assertEquals(t2, translated.createdAt)
    }
}
