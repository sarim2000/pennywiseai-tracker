package com.pennywiseai.tracker.email.sync

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.tracker.data.manager.EmailChannelTag
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.email.model.EmailSourceChannel
import com.pennywiseai.tracker.email.model.FetchedEmail
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class EmailTransactionIngestionSinkTest {

    @Test
    fun `parses HDFC transaction emails, tags EMAIL sender, and routes through processor`() = runTest {
        val processor = mockk<SmsTransactionProcessor>()
        val parsedSlot = slot<ParsedTransaction>()
        val dateOnlySlot = slot<Boolean>()
        coEvery {
            processor.saveParsedTransaction(
                parsedInput = capture(parsedSlot),
                smsBody = any(),
                dateOnlyPrecision = capture(dateOnlySlot),
                bypassConflictCheck = false,
                restoreDeleted = false
            )
        } returns SmsTransactionProcessor.ProcessingResult(success = true, transactionId = 101L)

        val sink = EmailTransactionIngestionSink(processor)
        val accepted = sink.onEmailsFetched(
            listOf(
                FetchedEmail(
                    externalId = "msg-1",
                    sourceChannel = EmailSourceChannel.GMAIL_OAUTH,
                    sender = "alerts@hdfcbank.bank.in",
                    subject = "Transaction Alert: Check details now!",
                    bodyText = "We note that a transaction for Rs 97.80, on your Demo Bank Debit Card ending 0987 at CLOUD SERVICE on 20-01-2026 01:40:41 is reversed.",
                    receivedAtMillis = 1768873241000L
                ),
                FetchedEmail(
                    externalId = "msg-2",
                    sourceChannel = EmailSourceChannel.GMAIL_OAUTH,
                    sender = "news@hdfcbank.bank.in",
                    subject = "Your monthly credit score tip",
                    bodyText = "No transaction occurred here.",
                    receivedAtMillis = 1768873242000L
                )
            )
        )

        assertEquals("4+ workers concurrency default was 4 -> now 8 threads", 8, EmailTransactionIngestionSink.MIN_PARSE_WORKERS)
        assertEquals(1, accepted)
        assertEquals(BigDecimal("97.80"), parsedSlot.captured.amount)
        assertTrue(EmailChannelTag.isEmailSender(parsedSlot.captured.sender))
        assertEquals(false, dateOnlySlot.captured)
        coVerify(exactly = 1) {
            processor.saveParsedTransaction(any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `parses batch of 6 emails across multi-threaded workers in chronological save order`() = runTest {
        val processor = mockk<SmsTransactionProcessor>()
        val savedTimestamps = mutableListOf<Long>()
        coEvery {
            processor.saveParsedTransaction(
                parsedInput = any(),
                smsBody = any(),
                dateOnlyPrecision = any(),
                bypassConflictCheck = false,
                restoreDeleted = false
            )
        } answers {
            val parsed = firstArg<ParsedTransaction>()
            savedTimestamps.add(parsed.timestamp)
            SmsTransactionProcessor.ProcessingResult(success = true, transactionId = parsed.timestamp)
        }

        val sink = EmailTransactionIngestionSink(processor)
        val emails = (6 downTo 1).map { i ->
            FetchedEmail(
                externalId = "msg-$i",
                sourceChannel = EmailSourceChannel.GMAIL_OAUTH,
                sender = "alerts@hdfcbank.bank.in",
                subject = "Transaction Alert",
                bodyText = "We note that a transaction for Rs ${100 + i}.00, on your Demo Bank Debit Card ending 0987 at CLOUD SERVICE on 20-01-2026 01:40:41 is reversed.",
                receivedAtMillis = 1768873200000L + i * 60_000L
            )
        }

        val accepted = sink.onEmailsFetched(emails)
        assertEquals(6, accepted)
        assertEquals(savedTimestamps.sorted(), savedTimestamps)
    }

    @Test
    fun `captures unrecognized financial candidate emails with EMAIL tag and discards promos`() = runTest {
        val processor = mockk<SmsTransactionProcessor>()
        val unrecRepo = mockk<com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository>(relaxed = true)
        val unrecSlot = slot<com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity>()
        coEvery { unrecRepo.insertOrRevive(capture(unrecSlot)) } returns 1L

        val sink = EmailTransactionIngestionSink(
            smsTransactionProcessor = processor,
            unrecognizedSmsRepository = unrecRepo,
            taughtMessageBooker = null,
            transactionRepository = null
        )

        val summary = sink.onEmailsFetchedDetailed(
            listOf(
                FetchedEmail(
                    externalId = "msg-unrec",
                    sourceChannel = EmailSourceChannel.IMAP,
                    sender = "Custom Bank <alerts@custombank.example>",
                    subject = "Debit Alert",
                    bodyText = "Your account A/C XX1234 was debited for Rs. 450.00 at Coffee Shop.",
                    receivedAtMillis = 1768873241000L
                ),
                FetchedEmail(
                    externalId = "msg-promo",
                    sourceChannel = EmailSourceChannel.IMAP,
                    sender = "Offers <promo@shop.example>",
                    subject = "Weekend sale",
                    bodyText = "Sign up today for exciting rewards!",
                    receivedAtMillis = 1768873242000L
                )
            )
        )

        assertEquals(2, summary.counts.examined)
        assertEquals(1, summary.counts.unrecognised)
        assertEquals(1, summary.counts.discarded)
        assertEquals("EMAIL:Custom Bank <alerts@custombank.example>", unrecSlot.captured.sender)
        assertTrue(unrecSlot.captured.smsBody.contains("Debit Alert"))
        assertTrue(unrecSlot.captured.smsBody.contains("450.00"))
    }
}
