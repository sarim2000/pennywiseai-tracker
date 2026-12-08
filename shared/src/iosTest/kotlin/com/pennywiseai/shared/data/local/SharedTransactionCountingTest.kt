package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** How a row counts, set on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class SharedTransactionCountingTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()

    @AfterTest
    fun close() = db.close()

    private val june1 = 1_780_272_000_000L
    private val july1 = 1_782_864_000_000L

    @Test
    fun countingSticksOnlyOnALiveRowAndARefundOnlyOnIncome() = runTest {
        val transactions = db.transactionDao()
        val income = transactions.insert(
            SharedTransactionEntity(amountMinor = 10_005, merchantName = "Test Shop", category = "Shopping", transactionType = "INCOME", occurredAtEpochMillis = june1)
        )
        val expense = transactions.insert(
            SharedTransactionEntity(amountMinor = 2_500, merchantName = "Test Cafe", category = "Food", transactionType = "EXPENSE", occurredAtEpochMillis = june1)
        )

        assertEquals(1, transactions.setCounting(income, isRefund = true, excludedFromAnalytics = false, updatedAtEpochMillis = july1))
        assertEquals(1, transactions.setCounting(expense, isRefund = true, excludedFromAnalytics = true, updatedAtEpochMillis = july1))
        // Setting it again is harmless.
        assertEquals(1, transactions.setCounting(income, isRefund = true, excludedFromAnalytics = false, updatedAtEpochMillis = july1))

        assertEquals(true, transactions.getById(income)?.isRefund)
        assertEquals(false, transactions.getById(expense)?.isRefund)
        assertEquals(true, transactions.getById(expense)?.excludedFromAnalytics)

        transactions.softDelete(expense, updatedAtEpochMillis = july1)
        assertEquals(0, transactions.setCounting(expense, isRefund = false, excludedFromAnalytics = false, updatedAtEpochMillis = july1))
        assertEquals(true, transactions.getById(expense)?.excludedFromAnalytics)
    }
}
