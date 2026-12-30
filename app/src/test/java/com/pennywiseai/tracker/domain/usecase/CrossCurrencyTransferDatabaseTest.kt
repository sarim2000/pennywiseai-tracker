package com.pennywiseai.tracker.domain.usecase

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.core.AppForegroundState
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.countingTransferPairsOnce
import com.pennywiseai.tracker.data.database.rules.editPartsEnteredPair
import com.pennywiseai.tracker.data.events.TransactionEvents
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.utils.Money
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** A transfer between two currencies on a real Room database (in-memory, bundled SQLite). */
class CrossCurrencyTransferDatabaseTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val dao = db.transactionDao()
    private val balances = AccountBalanceRepository(db.accountBalanceDao(), dao, db, mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined))
    private val transactions = TransactionRepository(
        dao, mockk(relaxed = true), mockk(relaxed = true), db.categoryDao(), GoalRepository(db.goalDao(), dao, db), db.refundLinkDao()
    )
    private val add = AddTransactionUseCase(db, mockk(relaxed = true), balances, mockk(relaxed = true), TransactionEvents(AppForegroundState { true }))
    private val delete = DeleteTransactionUseCase(db, transactions, balances)
    private val restore = RestoreTransactionUseCase(db, transactions, balances)
    private val time = LocalDateTime.of(2026, 1, 10, 9, 0)

    @After
    fun close() = db.close()

    private suspend fun account(bank: String, last4: String, balance: String, currency: String, source: String, card: Boolean = false) =
        db.accountBalanceDao().insertBalance(
            AccountBalanceEntity(
                bankName = bank, accountLast4 = last4, balance = BigDecimal(balance), timestamp = time,
                currency = currency, sourceType = source, isCreditCard = card
            )
        )

    private suspend fun assertBalances(step: String, taka: String, owed: String) {
        assertEquals(step, taka, balances.getLatestBalance(BANK, "1111")!!.balance.stripTrailingZeros().toPlainString())
        assertEquals(step, owed, balances.getLatestBalance(CARD, "2222")!!.balance.stripTrailingZeros().toPlainString())
    }

    private suspend fun payBill() = add.executeTransfer(
        amount = BigDecimal("12150"), date = time.plusDays(1), currency = "BDT",
        fromBankName = BANK, fromLast4 = "1111", toBankName = CARD, toLast4 = "2222",
        received = Money(BigDecimal("100"), "USD")
    )

    private fun eachAccountMovesByItsOwnAmount(source: String) = runBlocking {
        account(BANK, "1111", "50000", "BDT", source)
        account(CARD, "2222", "250", "USD", source, card = true)

        val id = payBill()
        assertBalances("paid", "37850", "150")
        val sent = dao.getTransactionById(id)!!
        val rows = dao.getPairLegs(sent.transferPairId!!)
        assertEquals(listOf("BDT", "USD"), rows.sortedBy { it.id }.map { it.currency })
        assertTrue(rows.all { it.transactionType == TransactionType.TRANSFER && !it.countsAsSpending })
        assertEquals(listOf(id), rows.countingTransferPairsOnce { it }.map { it.id })

        // It was never two payments, so there's no "Not a transfer".
        assertFalse(transactions.canUnmarkTransferPair(sent))

        // The same entry again is refused, with nothing moved.
        assertEquals(-1L, payBill())
        assertBalances("refused twice", "37850", "150")

        // One entry: deleting or restoring either row takes the other along.
        val arrived = rows.single { it.id != id }
        delete(arrived)
        assertBalances("deleted", "50000", "250")
        assertTrue(dao.getPairLegs(sent.transferPairId!!).all { it.isDeleted })
        restore(dao.getTransactionById(id)!!)
        assertBalances("restored", "37850", "150")
        delete(listOf(sent, arrived))
        assertBalances("deleted together", "50000", "250")
    }

    @Test
    fun `hand-made accounts each move by their own amount`() = eachAccountMovesByItsOwnAmount(AccountBalanceRepository.SOURCE_MANUAL)

    @Test
    fun `accounts read from messages each move by their own amount`() = eachAccountMovesByItsOwnAmount("TRANSACTION")

    @Test
    fun `a deleted transfer brought back by a merged backup is its own pair`() = runBlocking {
        account(BANK, "1111", "50000", "BDT", AccountBalanceRepository.SOURCE_MANUAL)
        account(CARD, "2222", "250", "USD", AccountBalanceRepository.SOURCE_MANUAL, card = true)
        val sent = dao.getTransactionById(payBill())!!
        val saved = dao.getPairLegs(sent.transferPairId!!)
        delete(sent)
        // What a merge writes: the same rows under new ids, the pair id kept.
        val (sentAgain, arrivedAgain) = saved.sortedBy { it.id }.map { dao.getTransactionById(dao.insertTransaction(it.copy(id = 0)))!! }

        assertEquals(arrivedAgain.id, transactions.getRowEnteredWith(sentAgain)!!.id)
        delete(arrivedAgain)
        assertTrue(dao.getPairLegs(sent.transferPairId!!).all { it.isDeleted })
        restore(dao.getTransactionById(sentAgain.id)!!)
        assertEquals(setOf(sentAgain.id, arrivedAgain.id), dao.getPairLegs(sent.transferPairId!!).filter { !it.isDeleted }.map { it.id }.toSet())
    }

    @Test
    fun `an edit can't part the two halves, but can change the rest`() = runBlocking {
        account(BANK, "1111", "50000", "BDT", AccountBalanceRepository.SOURCE_MANUAL)
        account(CARD, "2222", "250", "USD", AccountBalanceRepository.SOURCE_MANUAL, card = true)
        val sent = dao.getTransactionById(payBill())!!
        assertTrue(sent.editPartsEnteredPair(sent.copy(toAccount = "3333")))
        assertTrue(sent.editPartsEnteredPair(sent.copy(currency = "INR")))
        assertTrue(sent.editPartsEnteredPair(sent.copy(transactionType = TransactionType.EXPENSE)))
        assertFalse(sent.editPartsEnteredPair(sent.copy(amount = BigDecimal("12200"), dateTime = time, description = "Bill")))
        // Two bank messages marked as a pair can still be edited apart.
        val marked = sent.copy(transferPairId = "pair")
        assertFalse(marked.editPartsEnteredPair(marked.copy(toAccount = "3333")))
    }

    private companion object {
        const val BANK = "Test Bank"
        const val CARD = "Test Card"
    }
}
