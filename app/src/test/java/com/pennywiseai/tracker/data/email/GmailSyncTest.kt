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

    @Test
    fun `an email that couldn't be saved is read again`() = runBlocking {
        sync.start(30)
        coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returns ProcessingResult(false, failed = true)
        sync.sync()
        assertNotNull(sync.status.first().error)

        coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returns ProcessingResult(true)
        sync.sync()
        assertEquals(after(queries[0]), after(queries[1]))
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
