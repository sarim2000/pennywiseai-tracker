package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Which saved rows a hand-typed one may repeat: only those a bank message recorded, moving money the same way. */
class RecordedFromMessageTest {
    private val day = LocalDate.of(2026, 1, 2)
    private val amount = BigDecimal("250")

    private fun row(type: TransactionType, sms: String? = "Sent Rs.250", currency: String = "INR") = TransactionEntity(
        amount = amount, merchantName = "Test Store", category = "Others", transactionType = type,
        dateTime = day.atTime(10, 0), transactionHash = "x", currency = currency, smsBody = sms
    )

    private fun found(entered: TransactionType, saved: TransactionEntity): Boolean {
        val dao = mockk<TransactionDao> { coEvery { getTransactionByAmountAndDate(any(), any(), any()) } returns listOf(saved) }
        val repository = TransactionRepository(dao, mockk(), mockk(), mockk(), mockk(), mockk())
        var match: TransactionEntity? = null
        runTest { match = repository.recordedFromMessage(amount, "INR", entered, day) }
        return match != null
    }

    @Test
    fun `a bank message's row moving money the same way is found`() {
        assertEquals(true, found(TransactionType.EXPENSE, row(TransactionType.EXPENSE)))
        assertEquals(true, found(TransactionType.EXPENSE, row(TransactionType.CREDIT)))
        assertEquals(true, found(TransactionType.INCOME, row(TransactionType.INCOME)))
        // The bank writes a transfer's sides as a plain debit and credit.
        assertEquals(true, found(TransactionType.TRANSFER, row(TransactionType.EXPENSE)))
        assertEquals(true, found(TransactionType.TRANSFER, row(TransactionType.INCOME)))
    }

    @Test
    fun `one typed by hand, in another currency or moving the other way is not`() {
        assertEquals(false, found(TransactionType.EXPENSE, row(TransactionType.EXPENSE, sms = null)))
        assertEquals(false, found(TransactionType.EXPENSE, row(TransactionType.EXPENSE, currency = "USD")))
        assertEquals(false, found(TransactionType.EXPENSE, row(TransactionType.INCOME)))
        // An imported statement isn't a bank message.
        assertEquals(false, found(TransactionType.EXPENSE, row(TransactionType.EXPENSE).copy(smsSender = "GPay PDF")))
        // The credit side of a linked transfer isn't a spend.
        val credit = row(TransactionType.TRANSFER).copy(accountNumber = "2222", fromAccount = "1111", toAccount = "2222", transferPairId = "p")
        assertEquals(false, found(TransactionType.EXPENSE, credit))
        assertEquals(true, found(TransactionType.INCOME, credit))
    }
}
