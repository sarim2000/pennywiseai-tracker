package com.pennywiseai.tracker.presentation.common

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class ExportOrderTest {
    private val day = LocalDateTime.of(2026, 3, 1, 12, 0)
    private fun txn(id: Long, amount: String, daysAgo: Long) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = "Shop", category = "Food",
        transactionType = TransactionType.EXPENSE, dateTime = day.minusDays(daysAgo), transactionHash = "h$id", currency = "INR"
    )

    @Test
    fun `export is newest first whatever the list's sort, so the free tier keeps the latest rows`() {
        // As the list shows them sorted by amount, largest first.
        val byAmount = listOf(txn(1, "900", 30), txn(2, "500", 0), txn(3, "100", 10))
        val ordered = exportOrder(byAmount)
        assertEquals(listOf(2L, 3L, 1L), ordered.map { it.id })
        assertEquals(listOf(2L, 3L), ordered.take(2).map { it.id })
    }
}
