package com.pennywiseai.tracker.data.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** What the mark-as-paid sheet can offer to link, on a real Room database (in-memory, bundled SQLite). */
class RecentExpensesByMerchantTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()

    private val mar10 = LocalDate.of(2027, 3, 10)

    @After
    fun close() = db.close()

    private fun charge(hash: String, daysAgo: Long = 0, amount: String = "100") = TransactionEntity(
        amount = BigDecimal(amount), merchantName = "Synthetic Stream", category = "Entertainment",
        transactionType = TransactionType.EXPENSE, dateTime = mar10.minusDays(daysAgo).atStartOfDay(),
        transactionHash = hash, currency = "EGP",
    )

    @Test
    fun `only the merchant's unrecorded expenses since the date, newest first at any amount`() = runBlocking {
        val dao = db.transactionDao()
        listOf(
            charge("older", daysAgo = 9),
            charge("newer", daysAgo = 2, amount = "1000"),
            charge("shouting", daysAgo = 5).copy(merchantName = "SYNTHETIC STREAM", currency = "egp"),
            charge("too-old", daysAgo = 40),
            charge("recorded").copy(isRecurring = true),
            charge("deleted").copy(isDeleted = true),
            charge("refund").copy(transactionType = TransactionType.INCOME),
            charge("dollars").copy(currency = "USD"),
            charge("elsewhere").copy(merchantName = "Other Shop"),
            charge("subpay-1-2027-03-10"),
            charge("autopay-1-2027-03-10"),
        ).forEach { dao.insertTransaction(it) }

        val found = dao.findRecentExpensesByMerchant("synthetic stream", "EGP", mar10.minusDays(30).atStartOfDay())

        assertEquals(listOf("newer", "shouting", "older"), found.map { it.transactionHash })
    }
}
