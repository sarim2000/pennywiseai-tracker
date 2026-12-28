package com.pennywiseai.tracker.data.repository

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** "Not a transfer" (#801) on a real Room database (in-memory, bundled SQLite): both rows change, or neither. */
class UnmarkTransferPairDatabaseTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val dao = spyk(db.transactionDao())
    private val repo = TransactionRepository(
        dao, mockk(relaxed = true), mockk(relaxed = true), db.categoryDao(), GoalRepository(db.goalDao(), dao, db), db.refundLinkDao()
    )

    @After
    fun close() = db.close()

    private suspend fun row(account: String, type: TransactionType): TransactionEntity {
        val id = dao.insertTransaction(
            TransactionEntity(
                amount = BigDecimal("100"), merchantName = "Synthetic", category = "Others", transactionType = type,
                dateTime = LocalDateTime.of(2026, 10, 1, 20, 0), transactionHash = "h$account", bankName = "Bank", accountNumber = account
            )
        )
        return dao.getTransactionById(id)!!
    }

    private suspend fun pair(): List<Long> {
        val (out, inn) = row("1111", TransactionType.EXPENSE) to row("2222", TransactionType.INCOME)
        assertTrue(repo.markAsTransferPair(out, inn))
        return listOf(out.id, inn.id)
    }

    private suspend fun types(ids: List<Long>) = ids.map { dao.getTransactionById(it)!!.transactionType }
    private suspend fun pairIds(ids: List<Long>) = ids.mapNotNull { dao.getTransactionById(it)!!.transferPairId }

    @Test
    fun `both rows go back to what they were`() = runBlocking {
        val ids = pair()
        assertEquals(listOf(TransactionType.TRANSFER, TransactionType.TRANSFER), types(ids))
        assertTrue(repo.unmarkTransferPair(ids.last()))
        assertEquals(listOf(TransactionType.EXPENSE, TransactionType.INCOME), types(ids))
        assertTrue(pairIds(ids).isEmpty())
    }

    @Test
    fun `a failed second write leaves the pair whole`() = runBlocking {
        val ids = pair()
        coEvery { dao.updateTransaction(match { it.id == ids.last() }) } throws IllegalStateException("disk full")
        assertTrue(runCatching { repo.unmarkTransferPair(ids.first()) }.exceptionOrNull() is IllegalStateException)
        assertEquals(listOf(TransactionType.TRANSFER, TransactionType.TRANSFER), types(ids))
        assertEquals(1, pairIds(ids).also { assertEquals(2, it.size) }.distinct().size)
    }
}
