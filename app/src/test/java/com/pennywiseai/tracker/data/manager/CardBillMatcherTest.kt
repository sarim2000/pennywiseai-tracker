package com.pennywiseai.tracker.data.manager

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionType.CREDIT
import com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE
import com.pennywiseai.tracker.data.mapper.toEntity
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** Which bank debit a card's "payment received" SMS marks as its bill (#1888), on a real Room database. */
class CardBillMatcherTest {
    private val db = Room.inMemoryDatabaseBuilder(
        mockk<Context>(relaxed = true).also { every { it.applicationContext } returns it },
        PennyWiseDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).build()
    private val matcher = CardBillMatcher(db.transactionDao(), db.unrecognizedSmsDao(), db.transactionSplitDao())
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

    private fun purchase(card: String = "9006", bank: String = "ICICI Bank", at: LocalDateTime = paidAt.minusDays(20), amount: String = "20000") =
        row(amount, CREDIT, at, bank, card, "Shop")

    private fun receipt(at: LocalDateTime = paidAt) = runBlocking {
        matcher.keep("AD-ICICIT-S", "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 06-DEC-25.", at)
    }

    private fun match() = runBlocking { matcher.match() }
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
    fun `a receipt that never says received still marks its debit`() {
        row("900", CREDIT, paidAt.minusDays(20), "Banque Saudi Fransi", "9999", "Shop") { copy(currency = "SAR") }
        runBlocking { matcher.keep("BSF", "Credit Card Payment\nSAR 1000.10\nCredit Card *9999\nAccount Number *1234", paidAt) }
        val debit = row("1000.10", bank = "Al Rajhi Bank") { copy(currency = "SAR") }
        match()
        assertEquals("Banque Saudi Fransi_9999", paysCard(debit))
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
    fun `a card with only a little of its spending tracked keeps its bill`() {
        purchase(amount = "13132")
        receipt()
        val debit = row("26266")
        match()
        assertNull(paysCard(debit))
        purchase(amount = "1")
        match()
        assertEquals("ICICI Bank_9006", paysCard(debit))
    }

    @Test
    fun `anything that says it was for something else is not the bill`() = runBlocking {
        purchase()
        receipt()
        val split = row("26266")
        db.transactionSplitDao().insertSplit(TransactionSplitEntity(transactionId = split, category = "Food", amount = BigDecimal("26266")))
        val others = listOf(
            split,
            row("26266", merchant = "Landlord") { copy(category = "Rent") },
            row("26266", merchant = "ATM Withdrawal") { copy(category = "Banking") },
            row("26266", merchant = "Car EMI") { copy(category = "Banking") },
            row("26266") { copy(loanId = 1) },
            row("26266", bank = "ICICI Bank", account = "9006"),
            row("26266") { copy(currency = "USD") },
            row("26266", at = paidAt.minusDays(4)),
            row("26266", at = paidAt.plusDays(2)),
        )
        match()
        others.forEach { assertNull(paysCard(it)) }
        // None of them stood in the way of the real one, the user's own category for it included.
        val debit = row("26266") { copy(category = "My card dues") }
        match()
        assertEquals("ICICI Bank_9006", paysCard(debit))
    }

    @Test
    fun `a payment already saved as a transfer is the payment, so no other debit is`() {
        purchase()
        receipt()
        val rent = row("26266", merchant = "someone@upi", at = paidAt.minusDays(1))
        row("26266", TransactionType.TRANSFER, account = null)
        match()
        assertNull(paysCard(rent))
    }

    @Test
    fun `a payment the user deleted or left out of totals is still the payment`() {
        val answers: List<TransactionEntity.() -> TransactionEntity> =
            listOf({ copy(isDeleted = true) }, { copy(excludedFromAnalytics = true, category = "Bills & Utilities") })
        answers.forEachIndexed { i, answer ->
            val at = paidAt.minusDays(i * 10L)
            purchase(at = at.minusDays(1))
            runBlocking { matcher.keep("VA-PNBCCD-S", "Thank you Rs.${i + 1}00/- has been received as payment towards your PNB credit card XX1234 via Online Payment.", at) }
            purchase("1234", "Punjab National Bank", at.minusDays(1))
            row("${i + 1}00", at = at.minusHours(1), edit = answer)
            val other = row("${i + 1}00", at = at.minusHours(2), merchant = "someone@upi")
            match()
            assertNull(paysCard(other))
        }
    }

    @Test
    fun `a duplicate's mark goes to the row that's kept`() = runBlocking {
        purchase()
        receipt()
        val duplicate = row("26266")
        match()
        db.transactionDao().setCountsCardBill(duplicate, true, paidAt)
        val kept = row("26266")
        db.transactionDao().softDeleteDuplicate(duplicate, kept)
        match()
        val row = db.transactionDao().getTransactionById(kept)!!
        assertEquals("ICICI Bank_9006" to true, row.paysCard to row.countsCardBill)
    }

    @Test
    fun `a duplicate cleaned up before the receipt was matched doesn't stand in the way`() {
        val copies: List<TransactionEntity.() -> TransactionEntity> =
            listOf({ copy(reference = "123456789012") }, { copy(smsBody = "Rs.26266 debited", smsSender = "AD-HDFCBK-S") })
        copies.forEachIndexed { i, sameSource ->
            val at = paidAt.minusDays(i * 10L)
            purchase(at = at.minusDays(1))
            runBlocking { matcher.keep("AD-ICICIT-S", "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 0${i + 1}-DEC-25.", at) }
            val kept = row("26266", at = at.minusHours(2), edit = sameSource)
            val duplicate = row("26266", at = at.minusHours(1), edit = sameSource)
            runBlocking { db.transactionDao().softDeleteDuplicate(duplicate, kept) }
            match()
            assertEquals("ICICI Bank_9006", paysCard(kept))
        }
    }

    @Test
    fun `CRED's own note about the payment doesn't hide the bank's debit`() {
        purchase()
        receipt()
        row("26266", TransactionType.TRANSFER, bank = "CRED", account = null)
        val debit = row("26266")
        match()
        assertEquals("ICICI Bank_9006", paysCard(debit))
    }

    @Test
    fun `once found, the bill doesn't move to another debit when it's retyped or deleted`() = runBlocking {
        purchase()
        receipt()
        val debit = row("26266")
        match()
        val later = row("26266", merchant = "someone@upi")
        db.transactionDao().updateTransaction(db.transactionDao().getTransactionById(debit)!!.copy(transactionType = TransactionType.TRANSFER))
        match()
        assertNull(paysCard(later))
        db.transactionDao().updateTransaction(db.transactionDao().getTransactionById(debit)!!.copy(isDeleted = true))
        match()
        assertNull(paysCard(later))
    }

    /** Each receipt we can read, after a purchase as that bank's own parser saves it. */
    @Test
    fun `every bank's receipt finds its bill`() = runBlocking {
        listOf(
            Triple(
                "AD-ICICIT-S" to "INR 30,000.00 spent using ICICI Bank Card XX9006 on 06-Sep-25 on Swiggy. Avl Limit: INR 1,50,000.00.",
                "AD-ICICIT-S" to "Payment of Rs 26,266.00 has been received on your ICICI Bank Credit Card XX9006 through Bharat Bill Payment System on 06-DEC-25.",
                "26266.00"
            ),
            Triple(
                "VA-PNBCCD-S" to "PNB Credit Card 1234 debited with Rs.1,499 [CODE:AB1234] at AMAZON INDIA on 05-10-2026 10:12 through UPI: 123456789012 Avl limit Rs. 47383.5. -PNB",
                "VA-PNBCCD-S" to "Thank you Rs.668.79/- has been received as payment towards your PNB credit card  XX1234 via Online Payment. Your available credit limit is Rs.50000. - PNB",
                "668.79"
            ),
            Triple(
                "VM-BOBCRD-S" to "ALERT: INR 1,500.00 is spent on your BOBCARD ending 2844 at AMAZON on 25-11-2024 10:30:00. Available credit limit is Rs 42,981.46 -Bank of Baroda",
                "VM-BOBCRD-S" to "Payment of Rs 1317.80 received for your BOBCARD ending 2844 on 2026-06-17.",
                "1317.80"
            ),
        ).forEach { (spend, paid, amount) ->
            val parsed = BankParserFactory.getParsers(spend.first).firstNotNullOf { it.parse(spend.second, spend.first, 0L) }
            val saved = parsed.toEntity()
            db.transactionDao().insertTransaction(saved.copy(dateTime = paidAt.minusDays(10)))
            matcher.keep(paid.first, paid.second, paidAt)
            val debit = row(amount)
            assertEquals("${saved.bankName}: $saved", 1, matcher.match())
            assertEquals("${saved.bankName}_${saved.accountNumber}", paysCard(debit))
        }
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
