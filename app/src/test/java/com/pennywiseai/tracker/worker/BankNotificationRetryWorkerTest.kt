package com.pennywiseai.tracker.worker

import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.data.database.entity.BankNotificationEntity
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor.ProcessingResult
import com.pennywiseai.tracker.data.repository.BankNotificationRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class BankNotificationRetryWorkerTest {
    private val processor = mockk<SmsTransactionProcessor>()
    private val notifications = mockk<BankNotificationRepository>(relaxed = true)

    /** The notification text whose charge is already saved, from an SMS or a second post. */
    private var booked: String? = null

    private fun run(attempt: Int, vararg results: ProcessingResult): Result = runBlocking {
        coEvery { notifications.getUnprocessed() } returns results.indices.map { notification(it + 1L) }
        coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returnsMany results.toList()
        coEvery { processor.isNotificationBooked(any(), any(), any()) } answers { secondArg<String>() == booked }
        worker(attempt).doWork()
    }

    private fun notification(id: Long) = BankNotificationEntity(
        id = id, packageName = "com.example.bank", senderAlias = "BANK",
        messageBody = "m$id", messageHash = "h$id", postedAt = LocalDateTime.of(2026, 1, 1, 9, 0),
    )

    private fun worker(attempt: Int): BankNotificationRetryWorker {
        val params = mockk<WorkerParameters>(relaxed = true) { every { runAttemptCount } returns attempt }
        return BankNotificationRetryWorker(mockk(relaxed = true), params, processor, notifications)
    }

    @Test
    fun `a failed save is tried again, up to the limit`() {
        val failed = ProcessingResult(false, failed = true)
        assertEquals(Result.retry(), run(0, failed, ProcessingResult(true, transactionId = 7)))
        coVerify(exactly = 0) { notifications.markProcessed(1, any()) }
        coVerify(exactly = 1) { notifications.markProcessed(2, 7) }
        assertEquals(Result.success(), run(4, failed))
    }

    @Test
    fun `one that arrived during the run gets another`() {
        val ok = ProcessingResult(true, transactionId = 7)
        assertEquals(Result.success(), run(0, ok))
        val late = notification(2)
        coEvery { notifications.getUnprocessed() } returnsMany listOf(listOf(notification(1)), listOf(late))
        coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returns ok
        assertEquals(Result.retry(), runBlocking { worker(0).doWork() })
    }

    @Test
    fun `a charge saved since from another message isn't booked again`() {
        booked = "m1"
        assertEquals(Result.success(), run(0, ProcessingResult(true, transactionId = 7)))
        coVerify(exactly = 0) { processor.processAndSaveTransaction(any(), any(), any()) }
        coVerify(exactly = 1) { notifications.markProcessed(1, null) }
    }

    @Test
    fun `what the user doesn't want or no parser reads isn't tried again`() {
        assertEquals(
            Result.success(),
            run(0, ProcessingResult(false, blockedByRule = true), ProcessingResult(false, intentionallySkipped = true), ProcessingResult(false))
        )
        coVerify(exactly = 1) { notifications.markProcessed(1, null) }
        coVerify(exactly = 1) { notifications.markProcessed(2, null) }
        coVerify(exactly = 0) { notifications.markProcessed(3, any()) }
    }
}
