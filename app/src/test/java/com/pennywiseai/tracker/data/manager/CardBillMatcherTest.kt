package com.pennywiseai.tracker.data.manager

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionType.CREDIT
import com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

/** Which bank debit a card's "payment received" SMS marks as its bill (#1888), on a real Room database. */
class CardBillMatcherTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val matcher = CardBillMatcher(db.transactionDao(), db.unrecognizedSmsDao())
    private val paidAt = LocalDateTime.of(2026, 12, 6, 12, 0)

    @After
    fun close() = db.close()

    private var next = 0
    private fun row(
        amount: String, type: TransactionType = EXPENSE, at: LocalDateTime = paidAt.minusHours(2), bank: String = "HDFC Bank",
        account: String? = "1111", merchant: String = "CRED", edit: TransactionEntity.() -> TransactionEntity = { this }
    ): Long = runBlocking {
        db.transactionDao().insertTransaction(
            TransactionEntity(
                amount = BigDecimal(amount), merchantName = merchant, category = "Others", transactionType = type, dateTime = at,
                transactionHash = "h${next++}", bankName = bank, accountNumber = account
            ).edit()
        )
    }

    private fun purchase(card: String = "9006", bank: String = "ICICI Bank", at: LocalDateTime = paidAt.minusDays(20)) =
        row("500", CREDIT, at, bank, card, "Shop")

    private fun receipt(at: LocalDateTime = paidAt) = runBlocking {
        matcher.keep("AD-ICICIT-S", "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 06-DEC-25.", at)
    }

    private fun match() = runBlocking { matcher.match(LocalDate.EPOCH.atStartOfDay()) }
    private fun paysCard(id: Long) = runBlocking { db.transactionDao().getTransactionById(id)!!.paysCard }

    @Test
    fun `the one debit of the receipt's amount is the card's bill, whichever came first`() {
        purchase()
        receipt()
        match()
        val debit = row("26266")
        row("26265")
        match()
        assertEquals("ICICI Bank_9006", paysCard(debit))
        assertEquals("the receipt isn't listed", 0, runBlocking { db.unrecognizedSmsDao().getVisibleCount().first() })
    }

    @Test
    fun `two debits that both fit are both left alone`() {
        purchase()
        receipt()
        val debits = listOf(row("26266"), row("26266", at = paidAt.minusDays(1), bank = "Canara Bank"))
        match()
        debits.forEach { assertNull(paysCard(it)) }
    }

    @Test
    fun `without the card's purchases the bill is the only record of that spending`() {
        purchase(card = "1234")
        purchase(at = paidAt.minusDays(90))
        receipt()
        val debit = row("26266")
        match()
        assertNull(paysCard(debit))
    }

    @Test
    fun `a shop, a loan, the card's own row, a transfer and a debit days away are not the bill`() {
        purchase()
        receipt()
        val others = listOf(
            row("26266", merchant = "Amazon"),
            row("26266") { copy(loanId = 1) },
            row("26266", bank = "ICICI Bank", account = "9006"),
            row("26266", TransactionType.TRANSFER),
            row("26266") { copy(currency = "USD") },
            row("26266") { copy(isDeleted = true) },
            row("26266", at = paidAt.minusDays(4)),
            row("26266", at = paidAt.plusDays(2)),
        )
        match()
        others.forEach { assertNull(paysCard(it)) }
    }

    @Test
    fun `a receipt that names no card is matched only when one card is in use`() = runBlocking {
        matcher.keep("JK-SLCBNK-T", "Repayment of Rs.2,418 received for the slice credit card. The amount has been credited to your card account - slice", paidAt)
        val debit = row("2418")
        purchase("1111", "Slice")
        purchase("2222", "Slice")
        match()
        assertNull(paysCard(debit))
    }

    @Test
    fun `matching again keeps the user's answer, and other messages are never kept`() = runBlocking {
        purchase()
        receipt()
        val debit = row("26266")
        match()
        db.transactionDao().setCountsCardBill(debit, true, paidAt)
        match()
        val row = db.transactionDao().getTransactionById(debit)!!
        assertEquals("ICICI Bank_9006" to true, row.paysCard to row.countsCardBill)
        matcher.keep("AD-ICICIT-S", "Your OTP is 123456", paidAt)
        assertEquals(1, db.unrecognizedSmsDao().getAllUnrecognizedSms().first().size)
    }
}
