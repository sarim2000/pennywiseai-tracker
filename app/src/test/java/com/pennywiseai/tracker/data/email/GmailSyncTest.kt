package com.pennywiseai.tracker.data.email

import android.content.Context
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor
import com.pennywiseai.tracker.data.manager.SmsTransactionProcessor.ProcessingResult
import io.ktor.client.plugins.ClientRequestException
import io.ktor.http.HttpStatusCode
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class GmailSyncTest {
    // One DataStore per process, so the tests share its file and each starts reading anew.
    companion object {
        @ClassRule @JvmField
        val folder = TemporaryFolder()
        private val context by lazy {
            mockk<Context> {
                every { applicationContext } returns this@mockk
                every { filesDir } returns folder.root
            }
        }
    }

    private val auth = mockk<GmailAuth>(relaxed = true) { coEvery { authorize() } returns GmailAuthResult.Token("one") }
    private val queries = mutableListOf<String>()
    private val client = mockk<GmailClient> {
        coEvery { address(any()) } returns "someone@example.com"
        coEvery { listIds(any(), capture(queries)) } returns listOf("b", "a")
    }
    private val processor = mockk<SmsTransactionProcessor> {
        coEvery { processAndSaveTransaction(any(), any(), any()) } returns ProcessingResult(true)
    }
    private val sync by lazy { GmailSync(context, auth, client, processor, mockk(relaxed = true), mockk(relaxed = true)) }

    @Before
    fun setUp() = runBlocking<Unit> {
        coEvery { client.message(any(), any()) } answers { mail(secondArg()) }
        sync.disconnect()
        clearMocks(auth, answers = false)
    }

    private fun mail(id: String) = GmailMessage(
        id, System.currentTimeMillis().toString(),
        GmailMessage.Part(
            "text/plain", listOf(GmailMessage.Header("From", "alerts@hdfcbank.net")),
            GmailMessage.Body(Base64.getUrlEncoder().encodeToString("Rs.10 debited $id".toByteArray()))
        )
    )

    private fun after(query: String) = Regex("after:(\\d+)").find(query)!!.groupValues[1].toLong()

    @Test
    fun `only new emails means none from before connecting`() = runBlocking {
        val now = System.currentTimeMillis() / 1000
        sync.start(0)
        sync.sync()
        assertTrue(after(queries.single()) >= now)
    }

    /** Fails once with [failure], then checks that only the failed email is read again, though it's no longer listed. */
    private fun retriesOnlyA(failure: () -> Unit, recovery: () -> Unit) = runBlocking {
        sync.start(30)
        failure()
        sync.sync()
        assertNotNull(sync.status.first().error)

        recovery()
        clearMocks(client, answers = false)
        coEvery { client.listIds(any(), capture(queries)) } returns emptyList()
        sync.sync()
        coVerify(exactly = 1) { client.message(any(), "a") }
        coVerify(exactly = 0) { client.message(any(), "b") }
        assertTrue(after(queries.last()) > after(queries.first()))
        assertNull(sync.status.first().error)

        sync.sync()
        coVerify(exactly = 1) { client.message(any(), "a") }
    }

    @Test
    fun `an email that couldn't be saved is read again, and only that one`() = retriesOnlyA(
        { coEvery { processor.processAndSaveTransaction(any(), match { "debited a" in it }, any()) } returns ProcessingResult(false, failed = true) },
        { coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returns ProcessingResult(true) },
    )

    @Test
    fun `an email whose saving threw is read again`() = retriesOnlyA(
        { coEvery { processor.processAndSaveTransaction(any(), match { "debited a" in it }, any()) } throws IllegalStateException("closed") },
        { coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returns ProcessingResult(true) },
    )

    @Test
    fun `an email that didn't download is read again, and only that one`() = retriesOnlyA(
        { coEvery { client.message(any(), "a") } throws java.io.IOException("offline") },
        { coEvery { client.message(any(), any()) } answers { mail(secondArg()) } },
    )

    @Test
    fun `an email deleted before it was read is let go`() = runBlocking {
        val gone = mockk<ClientRequestException>(relaxed = true) { every { response.status } returns HttpStatusCode.NotFound }
        coEvery { client.message(any(), "a") } throws gone
        sync.start(30)
        sync.sync()
        assertNull(sync.status.first().error)
    }

    @Test
    fun `a token refused part way is replaced and the read finishes`() = runBlocking {
        val refused = mockk<ClientRequestException>(relaxed = true) { every { response.status } returns HttpStatusCode.Unauthorized }
        coEvery { client.message("one", "b") } throws refused
        coEvery { auth.authorize() } returnsMany listOf(GmailAuthResult.Token("one"), GmailAuthResult.Token("two"))
        sync.start(30)
        sync.sync()
        coVerify(exactly = 1) { auth.forget("one") }
        coVerify(exactly = 1) { client.message("two", "b") }
        assertNull(sync.status.first().error)
    }
}
