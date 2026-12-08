package com.pennywiseai.tracker.worker.smsscan

import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * An inbox scan leaves every row it saved for the settle that runs once the scan ends, and
 * queues a transfer again when a later scan finds it already booked, so a scan stopped
 * before its settle still moves the other account.
 */
class ScanTransferBalanceTest {
    private lateinit var h: ScanHarness

    @Before
    fun setUp() {
        h = ScanHarness()
    }

    @After
    fun tearDown() = unmockkStatic(ROOM_COMPAT)

    private fun scan(body: String) = runBlocking { h.scan(listOf(scannedSms(BM, body))) }

    @Test
    fun `each saved row waits for the settle`() {
        scan(BM_TRANSFER)
        scan(BM_INSTAPAY_CREDIT)

        assertEquals(h.store.all.map { it.id }.toSet(), h.rowsToSettle)
    }

    @Test
    fun `a transfer an interrupted scan saved is queued again when a later scan finds it booked`() {
        scan(BM_TRANSFER)
        val row = h.store.all.single()
        h.rowsToSettle.clear() // the scan stopped before its settle
        val balanceWrites = h.builtBalances.size

        scan(BM_TRANSFER)

        assertEquals(listOf(row), h.store.all) // not saved twice
        assertEquals(balanceWrites, h.builtBalances.size) // the own account isn't moved again
        assertEquals(setOf(row.id), h.rowsToSettle)
    }

    @Test
    fun `a receiving SMS an interrupted scan saved is queued again too`() {
        scan(BM_INSTAPAY_CREDIT)
        val row = h.store.all.single()
        h.rowsToSettle.clear()

        scan(BM_INSTAPAY_CREDIT)

        assertEquals(setOf(row.id), h.rowsToSettle)
    }

    @Test
    fun `a booked row that was deleted isn't queued again`() {
        scan(BM_INSTAPAY_CREDIT)
        scan(BM_TRANSFER)
        h.store.updateAll { it.copy(isDeleted = true) }
        h.rowsToSettle.clear()

        scan(BM_INSTAPAY_CREDIT)
        scan(BM_TRANSFER)

        assertTrue(h.rowsToSettle.isEmpty())
    }

    private companion object {
        const val BM = "Banque Misr"

        // Synthetic samples, as in the parser's own tests.
        const val BM_TRANSFER =
            "تم تحويل مبلغ 15000.75EGP  من حساب رقم xxx1111      الى حساب رقم xxx2222      فى 01-FEB-2026"
        const val BM_INSTAPAY_CREDIT =
            "تم اضافة مبلغ 2500EGP      الى حساب رقم xxx1234      فى 29-SEP-2026  عن طريق التحويل اللحظي"
    }
}
