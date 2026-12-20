package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** A card added by hand in USD under an Indian bank's name stays USD (#1865). */
class CurrencyChosenTest {
    private val time = LocalDateTime.of(2026, 12, 1, 12, 0)

    // Its first spend made a TRANSACTION row the newest.
    private val card = AccountBalanceEntity(
        id = 2, bankName = "HDFC Bank", accountLast4 = "1111", balance = BigDecimal("40"), timestamp = time,
        isCreditCard = true, accountType = "CREDIT", currency = "USD", sourceType = "TRANSACTION", currencyChosen = true
    )

    @Test
    fun `a row built for the account carries the chosen currency, unless it is in another currency`() {
        val next = card.copy(id = 0, currencyChosen = false, sourceType = "TRANSACTION")
        assertTrue(next.withAccountFieldsOf(card).currencyChosen)
        assertFalse(next.copy(currency = "INR").withAccountFieldsOf(card).currencyChosen)
    }

    @Test
    fun `Update balance keeps the chosen currency`() = runBlocking {
        val inserted = slot<AccountBalanceEntity>()
        val dao = mockk<AccountBalanceDao>(relaxed = true) {
            coEvery { getOpeningRow(any(), any()) } returns null
            coEvery { getLatestBalance("HDFC Bank", "1111") } returns card
            coEvery { insertBalance(capture(inserted)) } returns 3L
        }
        val repo = AccountBalanceRepository(dao, mockk(relaxed = true), mockk(), mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined))

        repo.setCurrentBalance("HDFC Bank", "1111", BigDecimal("55"), time.plusDays(1))

        assertEquals("USD", inserted.captured.currency)
        assertTrue(inserted.captured.currencyChosen)
        assertEquals("MANUAL", inserted.captured.sourceType)
    }

    @Test
    fun `deleting a purchase booked before the flag takes it back off the card`() = runBlocking {
        // Before currency_chosen the card resolved to HDFC's INR, so an INR purchase went on
        // this row; the upgrade then flagged it USD. Deleting it must still take it back.
        val dao = mockk<AccountBalanceDao>(relaxed = true) {
            coEvery { getOpeningRow(any(), any()) } returns null
            coEvery { getLatestBalance("HDFC Bank", "1111") } returns card.copy(transactionId = 7)
            coEvery { getOwnBalanceRow("HDFC Bank", "1111", 7) } returns card.copy(transactionId = 7)
            coEvery { getBalanceRowsAfterPage(any(), any(), any(), any(), any()) } returns emptyList()
        }
        val database = mockk<PennyWiseDatabase>()
        mockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        try {
            coEvery { database.withTransaction(any<suspend () -> Any?>()) } coAnswers {
                secondArg<suspend () -> Any?>().invoke()
            }
            val repo = AccountBalanceRepository(dao, mockk(relaxed = true), database, mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined))
            val purchase = TransactionEntity(
                id = 7, amount = BigDecimal("10"), merchantName = "m", category = "c",
                transactionType = TransactionType.EXPENSE, dateTime = time, transactionHash = "h7",
                bankName = "HDFC Bank", accountNumber = "1111", currency = "INR"
            )

            repo.applyDeleteBalanceShift(purchase)

            coVerify { dao.updateBalanceById(2, BigDecimal("30")) }
        } finally {
            unmockkStatic("com.pennywiseai.tracker.data.database.RoomCompatKt")
        }
    }
}
