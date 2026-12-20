package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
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
}
