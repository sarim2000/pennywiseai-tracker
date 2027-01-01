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
    private val suggestions = mockk<EmailSuggestions>(relaxed = true)
    private val sync by lazy { GmailSync(context, ApiGmailSource(auth, client), processor, suggestions, mockk(relaxed = true)) }

    @Before
    fun setUp() = runBlocking<Unit> {
        coEvery { client.message(any(), any()) } answers { mail(secondArg()) }
        sync.disconnect()
        clearMocks(auth, answers = false)
    }

    private fun authResults(domain: String, dmarc: String) = "mx.google.com; spf=pass smtp.mailfrom=x@$domain; dmarc=$dmarc (p=REJECT) header.from=$domain"

    private fun mail(id: String, domain: String = "hdfcbank.net", auth: String? = authResults(domain, "pass")) = GmailMessage(
        id, System.currentTimeMillis().toString(),
        GmailMessage.Part(
            "text/plain",
            listOfNotNull(GmailMessage.Header("From", "alerts@$domain"), auth?.let { GmailMessage.Header("Authentication-Results", it) }),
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

    private fun read(mail: GmailMessage) = runBlocking {
        coEvery { client.listIds(any(), any()) } returns listOf(mail.id)
        coEvery { client.message(any(), any()) } returns mail
        sync.start(30)
        sync.sync()
        sync.sync() // the overlap reads it again: still one
        sync.status.first()
    }

    @Test
    fun `mail from a bank's address that Gmail doesn't confirm touches nothing, and is counted once`() {
        for (auth in listOf(null, authResults("hdfcbank.net", "fail"), authResults("evil.example", "pass"))) {
            assertEquals(1, read(mail("a", auth = auth)).unverified)
            runBlocking { sync.disconnect() }
        }
        coVerify(exactly = 0) { processor.processAndSaveTransaction(any(), any(), any()) }
        coVerify(exactly = 0) { processor.saveBalanceAlert(any(), any(), any()) }
        coVerify(exactly = 0) { suggestions.offer(any(), any(), any(), any()) }
    }

    @Test
    fun `a bank whose emails aren't proven yet is offered, never saved`() {
        assertEquals(0, read(mail("a", "icicibank.com")).unverified)
        coVerify { suggestions.offer("ICICI EMAIL", any(), any(), verified = true) }
        coVerify(exactly = 0) { processor.processAndSaveTransaction(any(), any(), any()) }
        coVerify(exactly = 0) { processor.saveBalanceAlert(any(), any(), any()) }
    }

    @Test
    fun `a sender the user added is offered as unconfirmed without a pass, and dropped on a fail`() = runBlocking {
        coEvery { processor.processAndSaveTransaction(any(), any(), any()) } returns ProcessingResult(false)
        coEvery { processor.saveBalanceAlert(any(), any(), any()) } returns false
        sync.addSender("alerts@bank.example")
        assertEquals(1, read(mail("a", "bank.example", authResults("bank.example", "fail"))).unverified)
        coVerify(exactly = 0) { suggestions.offer(any(), any(), any(), any()) }
        read(mail("b", "bank.example", auth = null))
        coVerify { suggestions.offer("alerts@bank.example", any(), any(), verified = false) }
        sync.removeSender("alerts@bank.example")
    }

    @Test
    fun `an email deleted before it was read is let go`() = runBlocking {
        val gone = mockk<ClientRequestException>(relaxed = true) { every { response.status } returns HttpStatusCode.NotFound }
        coEvery { client.message(any(), "a") } throws gone
        sync.start(30)
        sync.sync()
        assertNull(sync.status.first().error)
    }

    @Test
    fun `a new sender's past mail doesn't move the resume point past mail not read yet`() = runBlocking {
        val refused = mockk<ClientRequestException>(relaxed = true) { every { response.status } returns HttpStatusCode.Unauthorized }
        sync.start(30)
        sync.addSender("alerts@bank.example")
        coEvery { client.listIds(any(), capture(queries)) } answers {
            if ("hdfcbank" in secondArg<String>()) listOf("p5", "unread") else listOf("p5", "p4", "p3", "p2", "p1", "p0")
        }
        coEvery { client.message(any(), "unread") } throws refused
        runCatching { sync.sync() }
        coVerify { client.message(any(), "p0") }

        coEvery { client.message(any(), "unread") } answers { mail("unread") }
        sync.sync()
        val everyones = queries.filter { "hdfcbank" in it }
        assertEquals(3, everyones.size)
        assertEquals(1, everyones.map(::after).distinct().size)
        sync.removeSender("alerts@bank.example")
    }

    @Test
    fun `a refused app password stops the checks until the same account reconnects, which goes on where it was`() = runBlocking {
        var works = true
        val source = mockk<GmailSource>(relaxed = true) {
            every { usesAppPassword } returns true
            coEvery { connect(any(), any()) } returns AppPasswordResult.CONNECTED
            coEvery { read(any()) } coAnswers {
                if (!works) throw GmailStopped.Refused()
                firstArg<suspend (GmailMailbox) -> Unit>()(mockk { coEvery { address() } returns "someone@example.com"; coEvery { listIds(any()) } returns emptyList() })
                true
            }
        }
        val sync = GmailSync(context, source, processor, suggestions, mockk(relaxed = true))
        assertEquals(AppPasswordResult.CONNECTED to false, sync.connect("someone@example.com", "x"))
        sync.start(30)
        sync.sync()

        works = false
        runCatching { sync.sync() }
        sync.sync()
        coVerify(exactly = 2) { source.read(any()) }
        assertTrue(sync.status.first().needsReconnect)

        works = true
        assertEquals(AppPasswordResult.CONNECTED to true, sync.connect("Someone@example.com ", "y"))
        assertNull(sync.status.first().error)
        sync.sync()
        coVerify(exactly = 3) { source.read(any()) }
        sync.disconnect()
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
