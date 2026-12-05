package com.pennywiseai.tracker.worker.smsscan

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import io.mockk.coEvery
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * An inbox scan saves a transfer SMS with its own side marked, moves the own account by
 * direction, and leaves the far account to the link that runs once the scan ends.
 */
class ScanTransferBalanceTest {
    private lateinit var h: ScanHarness

    @Before
    fun setUp() {
        h = ScanHarness()
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun scan(body: String, sender: String = BM) = runBlocking { h.scan(listOf(scannedSms(sender, body))) }

    private fun ownBalance() = h.builtBalances.single().balance

    private fun existing(acct: String, card: Boolean = false, loan: Boolean = false) {
        coEvery { h.balances.getLatestBalance(BM, acct) } returns AccountBalanceEntity(
            bankName = BM, accountLast4 = acct, balance = BigDecimal.ZERO, timestamp = LocalDateTime.of(2025, 1, 1, 0, 0),
            isCreditCard = card, accountType = if (loan) AccountBalanceEntity.LOAN_TYPE else null, currency = "EGP"
        )
    }

    @Test
    fun `a transfer between two accounts takes its amount out of the own account and waits to link the other`() {
        scan(BM_TRANSFER)

        assertEquals(BigDecimal("-15000.75"), ownBalance())
        val row = h.store.all.single()
        assertEquals(listOf(BM, "1111", null, "2222"), listOf(row.fromBankName, row.fromAccount, row.toBankName, row.toAccount))
        assertEquals(setOf(row.id), h.transfersToLink)
    }

    @Test
    fun `a card payment reversal puts the money back into the own account`() {
        scan(BM_CARD_REVERSAL)

        assertEquals(BigDecimal("4000"), ownBalance())
        assertEquals(BM, h.store.all.single().toBankName)
    }

    @Test
    fun `a transfer out of a card or a loan raises what's owed`() {
        for (loan in listOf(false, true)) {
            setUp()
            existing("1111", card = !loan, loan = loan)

            scan(BM_TRANSFER)

            assertEquals("loan=$loan", BigDecimal("15000.75"), ownBalance())
            tearDown()
        }
    }

    @Test
    fun `an SMS that isn't a transfer is left out of the link`() {
        scan(BM_INSTAPAY_CREDIT)

        assertEquals(BigDecimal("2500"), ownBalance())
        assertTrue(h.transfersToLink.isEmpty())
    }

    @Test
    fun `a transfer an interrupted scan saved is queued again when a later scan finds it booked`() {
        scan(BM_TRANSFER)
        val row = h.store.all.single()
        h.transfersToLink.clear() // the scan stopped before its link step
        val balanceWrites = h.builtBalances.size

        scan(BM_TRANSFER)

        assertEquals(listOf(row), h.store.all) // not saved twice
        assertEquals(balanceWrites, h.builtBalances.size) // the own account isn't moved again
        assertEquals(setOf(row.id), h.transfersToLink)
    }

    @Test
    fun `a booked row that isn't a live marked transfer isn't queued again`() {
        scan(BM_INSTAPAY_CREDIT)
        scan(BM_TRANSFER)
        h.store.updateAll { if (it.transactionType == com.pennywiseai.tracker.data.database.entity.TransactionType.TRANSFER) it.copy(isDeleted = true) else it }
        h.transfersToLink.clear()

        scan(BM_INSTAPAY_CREDIT)
        scan(BM_TRANSFER)

        assertTrue(h.transfersToLink.isEmpty())
    }

    private companion object {
        const val BM = "Banque Misr"

        // Synthetic samples, as in the parser's own tests.
        const val BM_TRANSFER =
            "تم تحويل مبلغ 15000.75EGP  من حساب رقم xxx1111      الى حساب رقم xxx2222      فى 01-FEB-2026"
        const val BM_INSTAPAY_CREDIT =
            "تم اضافة مبلغ 2500EGP      الى حساب رقم xxx1234      فى 29-SEP-2026  عن طريق التحويل اللحظي"
        const val BM_CARD_REVERSAL =
            "تم الغاء تحويل مبلغ 4000EGP      من حساب رقم xxx5678      الى كارت ائتمان / مسبق الدفع فى 03-SEP-2025"
    }
}
