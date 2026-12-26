package com.pennywiseai.tracker.receiver

import android.content.Context
import android.provider.Telephony
import com.pennywiseai.parser.core.GenericTransactionExtractor
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.manager.TaughtMessageBooker
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import dagger.hilt.android.EntryPointAccessors
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** What happens to a notification from an app the user picked in Track Other Apps. */
class TrackedAppSuggestionTest {
    private val app = "com.example.bank"
    private val smsApp = "com.example.sms"
    private val kept = mutableListOf<UnrecognizedSmsEntity>()
    private val context = mockk<Context>(relaxed = true)
    private val transactions = mockk<TransactionRepository> {
        coEvery { getTransactionByAmountAndDateIncludingDeleted(any(), any(), any()) } returns emptyList()
    }
    private var taughtAnother = false
    private var learnedApp = false

    /** -1, as for a row already offered, stops before the alert is built. */
    private var rowId = -1L

    @Before
    fun setUp() {
        val repository = mockk<UnrecognizedSmsRepository> {
            coEvery { insertOrRevive(capture(kept)) } answers { rowId }
        }
        val booker = mockk<TaughtMessageBooker> {
            every { read(any(), any(), any()) } returns null
            every { formatChanged(any(), any(), any()) } answers { taughtAnother }
        }
        val learned = mockk<LearnedSendersStore> {
            every { isLearned(any()) } answers { learnedApp }
            every { accountFor(any()) } returns null
        }
        val entryPoint = mockk<SmsBroadcastReceiver.SmsBroadcastReceiverEntryPoint>(relaxed = true) {
            every { unrecognizedSmsRepository() } returns repository
            every { taughtMessageBooker() } returns booker
            every { learnedSendersStore() } returns learned
            every { transactionRepository() } returns transactions
        }
        mockkStatic(EntryPointAccessors::class)
        every {
            EntryPointAccessors.fromApplication(any(), SmsBroadcastReceiver.SmsBroadcastReceiverEntryPoint::class.java)
        } returns entryPoint
        mockkStatic(Telephony.Sms::class)
        every { Telephony.Sms.getDefaultSmsPackage(any()) } returns smsApp
    }

    @After
    fun tearDown() = unmockkAll()

    private fun keeps(body: String, sender: String = app, trackedApp: Boolean = true): Boolean {
        kept.clear()
        runTest { SmsBroadcastReceiver.suggestFromLearnedSender(context, sender, body, 0L, fromTrackedApp = trackedApp) }
        return kept.isNotEmpty()
    }

    @Test
    fun `a payment it can't read is kept to be taught`() {
        val body = "Kartenzahlung EUR 12.50 Test Laden"
        assertEquals(null, GenericTransactionExtractor.extract(app, body))
        assertTrue(keeps(body))
    }

    @Test
    fun `codes, promos, failures and messages with no amount are not kept`() {
        assertFalse(keeps("123456 is your OTP for EUR 12.50"))
        assertFalse(keeps("Special offer: EUR 12.50 for you"))
        assertFalse(keeps("Card declined: EUR 12.50 at Test Store"))
        assertFalse(keeps("Your statement is ready"))
    }

    @Test
    fun `an unreadable SMS, or its copy in the SMS app's notification, is not kept here`() {
        val body = "Kartenzahlung EUR 12.50 Test Laden"
        assertFalse(keeps(body, sender = smsApp))
        assertFalse(keeps(body, trackedApp = false))
    }

    @Test
    fun `teaching one message from an app leaves its other payments alerting`() {
        taughtAnother = true
        rowId = 1L
        // The alert itself needs Android; looking for a booked copy is the last step before it.
        runCatching { keeps("Paid EUR 12.50 at Test Store") }
        coVerify(exactly = 1) { transactions.getTransactionByAmountAndDateIncludingDeleted(any(), any(), any()) }
    }

    @Test
    fun `an app a suggestion was added from still checks for the SMS's copy`() {
        learnedApp = true
        rowId = 1L
        runCatching { keeps("Paid EUR 12.50 at Test Store") }
        coVerify(exactly = 1) { transactions.getTransactionByAmountAndDateIncludingDeleted(any(), any(), any()) }
    }

    @Test
    fun `a payment its SMS already recorded is not alerted on again`() = runTest {
        val at = LocalDateTime.of(2026, 1, 2, 10, 0)
        val tx = GenericTransactionExtractor.extract(app, "Paid EUR 12.50 at Test Store")!!.transaction
        fun booked(currency: String, type: TransactionType) = mockk<TransactionRepository> {
            coEvery { getTransactionByAmountAndDateIncludingDeleted(any(), at.minusMinutes(2), at.plusMinutes(2)) } returns listOf(
                TransactionEntity(
                    amount = BigDecimal("12.50"), merchantName = "Test Store", category = "Others",
                    transactionType = type, dateTime = at, transactionHash = "x", currency = currency
                )
            )
        }
        assertTrue(SmsBroadcastReceiver.alreadyBooked(booked("EUR", TransactionType.EXPENSE), tx, at))
        assertTrue(SmsBroadcastReceiver.alreadyBooked(booked("EUR", TransactionType.CREDIT), tx, at))
        assertFalse(SmsBroadcastReceiver.alreadyBooked(booked("USD", TransactionType.EXPENSE), tx, at))
        assertFalse(SmsBroadcastReceiver.alreadyBooked(booked("EUR", TransactionType.INCOME), tx, at))
    }
}
