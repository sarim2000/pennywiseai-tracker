package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.domain.money.InvalidSplitException
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.toItem
import com.pennywiseai.shared.domain.usecase.ManualTransactionInput
import com.pennywiseai.shared.domain.usecase.TransactionMutationResult
import com.pennywiseai.shared.domain.usecase.UpdateManualTransactionUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Split parts on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class TransactionSplitLedgerTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val transactions = RoomSharedTransactionRepository(db.transactionDao(), db.ledgerDao())
    private val update = UpdateManualTransactionUseCase(transactions)

    @AfterTest
    fun close() = db.close()

    private val thirtySeventy = listOf(SharedTransactionSplit("Groceries", 3_001), SharedTransactionSplit("Household", 7_004))

    private suspend fun purchase(amountMinor: Long = 10_005): Long = transactions.insert(
        SharedTransaction(
            amountMinor = amountMinor, merchantName = "Test Market", category = "Shopping",
            transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1_000L, currency = "JOD"
        )
    )

    private suspend fun storedParts(id: Long) = db.transactionSplitDao().observeForTransaction(id).first()

    private suspend fun categoryFigures() = PeriodSpending.categoryRows(transactions.observeTransactions().first().map { it.toItem() })
        .groupBy { it.category }.mapValues { (_, rows) -> rows.sumOf { PeriodSpending.spendMinor(it) ?: 0L } }

    @Test
    fun aSplitIsReadBackInOrderAndReplacedWhole() = runTest {
        val id = purchase()
        transactions.replaceSplits(id, thirtySeventy)

        assertEquals(thirtySeventy, transactions.getById(id)?.splits)
        assertEquals(mapOf("Groceries" to 3_001L, "Household" to 7_004L), categoryFigures())

        val other = listOf(SharedTransactionSplit("Fuel", 5_000), SharedTransactionSplit("Groceries", 5_005))
        transactions.replaceSplits(id, other)
        assertEquals(other, transactions.getById(id)?.splits)

        transactions.replaceSplits(id, emptyList())
        assertEquals(emptyList(), transactions.getById(id)?.splits)
        assertEquals(mapOf("Shopping" to 10_005L), categoryFigures())
    }

    @Test
    fun aSplitThatDoesntAddUpWritesNothing() = runTest {
        val id = purchase()
        transactions.replaceSplits(id, thirtySeventy)

        assertFailsWith<InvalidSplitException> {
            transactions.replaceSplits(id, listOf(SharedTransactionSplit("Groceries", 3_001), SharedTransactionSplit("Household", 7_003)))
        }
        assertEquals(thirtySeventy, transactions.getById(id)?.splits)
    }

    @Test
    fun deletingTheRowDeletesItsPartsAndItsFigures() = runTest {
        val id = purchase()
        transactions.replaceSplits(id, thirtySeventy)

        transactions.softDelete(id, 2_000L)
        // The row stays as a deleted marker, so the cascade never ran: the parts went in the same write.
        assertEquals(emptyList(), storedParts(id))
        assertEquals(emptyMap(), categoryFigures())
        // Again is harmless, and a deleted row can't be split.
        transactions.softDelete(id, 3_000L)
        assertFailsWith<TransactionGoneException> { transactions.replaceSplits(id, thirtySeventy) }
        assertEquals(emptyList(), storedParts(id))
    }

    @Test
    fun aSplitRowsAmountAndCurrencyStayPutButTheRestCanChange() = runTest {
        val id = purchase()
        transactions.replaceSplits(id, thirtySeventy)
        fun input(amountMinor: Long = 10_005, currency: String = "JOD", merchant: String = "Test Market") = ManualTransactionInput(
            amountMinor = amountMinor, merchantName = merchant, category = "Shopping", currency = currency,
            transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1_000L
        )

        // Same digits, other currency: the parts would read as 10.01 USD, so it's refused.
        assertIs<TransactionMutationResult.ValidationError>(update.execute(id, input(currency = "USD")))
        assertIs<TransactionMutationResult.ValidationError>(update.execute(id, input(amountMinor = 12_000)))
        val kept = transactions.getById(id)!!
        assertEquals(10_005L, kept.amountMinor)
        assertEquals("JOD", kept.currency)
        assertEquals(thirtySeventy, kept.splits)

        assertIs<TransactionMutationResult.Success>(update.execute(id, input(merchant = "Test Store")))
        assertEquals("Test Store", transactions.getById(id)?.merchantName)
        assertEquals(thirtySeventy, transactions.getById(id)?.splits)

        // Once the split is removed, the amount can change.
        transactions.replaceSplits(id, emptyList())
        assertIs<TransactionMutationResult.Success>(update.execute(id, input(amountMinor = 12_000)))
        assertTrue(transactions.getById(id)!!.splits.isEmpty())
    }
}
