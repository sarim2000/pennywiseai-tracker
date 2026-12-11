package com.pennywiseai.tracker.data.database

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.time.LocalDateTime

/** #1548: a duplicate lookup finds a row whose amount was written with other decimals. */
@RunWith(AndroidJUnit4::class)
class AmountScaleLookupTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, PennyWiseDatabase::class.java
    ).build()
    private val at = LocalDateTime.of(2026, 10, 1, 12, 0)

    @After fun close() = db.close()

    @Test fun lookupsMatchAnAmountWhateverItsScale() = runBlocking {
        val dao = db.transactionDao()
        dao.insertTransaction(
            TransactionEntity(
                id = 1, amount = BigDecimal("640.00"), merchantName = "M", category = "Food",
                transactionType = TransactionType.EXPENSE, dateTime = at, transactionHash = "h1",
                reference = "123456789012", currency = "INR", accountNumber = "1234"
            )
        )
        val from = at.minusMinutes(2)
        val to = at.plusMinutes(2)

        for (amount in listOf("640", "640.0", "640.00")) {
            val asked = BigDecimal(amount)
            assertEquals(
                amount, 1,
                dao.findPotentialDuplicatesByReference("123456789012", asked, TransactionType.EXPENSE, "INR", "1234", from, to).size
            )
            assertEquals(amount, 1, dao.getTransactionByAmountAndDate(asked, from, to).size)
            assertEquals(amount, 1, dao.getTransactionByAmountAndDateIncludingDeleted(asked, from, to).size)
        }
        assertEquals(0, dao.getTransactionByAmountAndDate(BigDecimal("640.01"), from, to).size)
        assertEquals(
            0,
            dao.findPotentialDuplicatesByReference("123456789012", BigDecimal("64"), TransactionType.EXPENSE, "INR", "1234", from, to).size
        )
    }

    /** #1629: a transfer's other leg is found when the two legs wrote the amount with different decimals. */
    @Test fun transferLegsPairWhateverTheirScale() = runBlocking {
        val dao = db.transactionDao()
        fun leg(id: Long, amount: String, bank: String, account: String) = TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "M", category = "Transfer",
            transactionType = TransactionType.TRANSFER, dateTime = at, transactionHash = "t$id",
            reference = "123456789012", currency = "INR", bankName = bank, accountNumber = account,
            fromAccount = "1234", toAccount = "5678"
        )
        dao.insertTransaction(leg(1, "640", "Bank A", "1234"))
        // Reached only by pairing with leg 1: another bank's row, no from-bank recorded.
        dao.insertTransaction(leg(2, "640.00", "Bank B", "5678"))
        dao.insertTransaction(leg(3, "640.01", "Bank B", "5678").copy(reference = "123456789012"))

        assertEquals(listOf(1L, 2L), dao.getAccountTransferLegRefIds("Bank A", "1234").sorted())
    }
}
