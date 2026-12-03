package com.pennywiseai.tracker.data.notification

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The SMS app's alert may only go when PennyWise alerted on every message in it. */
class AlertedBankSmsTest {

    private val purchase = "Card ending 1234: You made a \$9.17 transaction with SAMPLE CAFE."
    private val refund = "Card ending 1234: A refund of \$4.00 from SAMPLE SHOP was posted."
    private val code = "Your verification code is 000000. Do not share it."

    @After
    fun tearDown() = AlertedBankSms.clear()

    @Test
    fun `an alert with only alerted messages may go, with the alerts that stand for it`() {
        AlertedBankSms.record(purchase, notificationId = 1, now = 1_000)
        AlertedBankSms.record(refund, notificationId = 2, now = 2_000)

        assertEquals(listOf(1), AlertedBankSms.match(listOf(purchase), now = 3_000)?.map { it.notificationId })
        assertEquals(listOf(1, 2), AlertedBankSms.match(listOf(purchase, refund), now = 3_000)?.map { it.notificationId })
    }

    @Test
    fun `a code from the same sender keeps the whole alert`() {
        AlertedBankSms.record(purchase, notificationId = 1, now = 1_000)

        assertNull(AlertedBankSms.match(listOf(code, purchase), now = 2_000))
    }

    @Test
    fun `an empty or unreadable alert stays`() {
        AlertedBankSms.record(purchase, notificationId = 1, now = 1_000)

        assertNull(AlertedBankSms.match(emptyList(), now = 2_000))
        assertNull(AlertedBankSms.match(listOf(purchase, null), now = 2_000))
    }

    @Test
    fun `one alert stands for one SMS, not every SMS with its text`() {
        AlertedBankSms.record(purchase, notificationId = 1, now = 1_000)

        assertNull(AlertedBankSms.match(listOf(purchase, purchase), now = 2_000))
    }

    @Test
    fun `a spent entry can't hide a later SMS with the same text`() {
        AlertedBankSms.record(purchase, notificationId = 1, now = 1_000)
        AlertedBankSms.consume(AlertedBankSms.match(listOf(purchase), now = 2_000)!!)

        assertNull(AlertedBankSms.match(listOf(purchase), now = 3_000))
        assertTrue(AlertedBankSms.isEmpty(now = 3_000))
    }

    @Test
    fun `line endings and outer spaces don't matter, the text does`() {
        AlertedBankSms.record("$purchase\r\nAvl bal 10.00 ", notificationId = 1, now = 1_000)

        assertNotNull(AlertedBankSms.match(listOf("$purchase\nAvl bal 10.00"), now = 2_000))
        assertNull(AlertedBankSms.match(listOf("$purchase\nAvl bal 11.00"), now = 2_000))
    }

    @Test
    fun `entries expire`() {
        AlertedBankSms.record(purchase, notificationId = 1, now = 1_000)

        assertNotNull(AlertedBankSms.match(listOf(purchase), now = 1_000 + AlertedBankSms.TTL_MS))
        assertNull(AlertedBankSms.match(listOf(purchase), now = 1_001 + AlertedBankSms.TTL_MS))
        assertTrue(AlertedBankSms.isEmpty(now = 1_001 + AlertedBankSms.TTL_MS))
    }

    @Test
    fun `only the newest entries are kept`() {
        repeat(AlertedBankSms.MAX_ENTRIES + 1) { AlertedBankSms.record("SMS $it", notificationId = it, now = 1_000) }

        assertNull(AlertedBankSms.match(listOf("SMS 0"), now = 1_000))
        assertNotNull(AlertedBankSms.match(listOf("SMS 1"), now = 1_000))
        assertFalse(AlertedBankSms.isEmpty(now = 1_000))
    }
}
