package com.pennywiseai.tracker.data.email

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/** The IMAP route against a small Gmail-like server on this machine. All mail is made up. */
class ImapGmailSourceTest {
    private val password = "abcdefghijklmnop"
    private val passwords = mockk<AppPasswordStore>(relaxed = true) {
        coEvery { load() } returns AppPasswordStore.Login("someone@example.com", "abcdefghijklmnop")
    }
    private val server = FakeGmail(password, tls)
    private val source = ImapGmailSource(passwords).apply {
        host = "127.0.0.1"
        port = server.port
        trusted = tls.socketFactory
    }

    @After
    fun tearDown() = server.close()

    private fun <T> reading(block: suspend (GmailMailbox) -> T): T = runBlocking {
        var result: T? = null
        source.read { result = block(it) }
        result!!
    }

    @Test
    fun `lists newest first with the API's ids, from All Mail whatever it is called, without a write`() {
        server.mails[1] = plain("old")
        server.mails[2] = plain("new")
        assertEquals(listOf("f2", "f1"), reading { it.listIds("from:(hdfcbank.net) after:1700000000") })
        val said = server.received.joinToString("\n")
        assertTrue(said, "X-GM-RAW \"from:(hdfcbank.net) after:1700000000\"" in said)
        assertTrue(said, "EXAMINE [Gmail]/Alle" in said)
        for (write in listOf("SELECT", "STORE", "APPEND", "COPY", "MOVE", "EXPUNGE", "CREATE", "DELETE")) {
            assertFalse(write, server.received.any { Regex("""^\S+ (UID )?$write\b""").containsMatchIn(it) })
        }
    }

    @Test
    fun `reading never marks mail as read`() {
        server.mails[1] = plain("Rs.10")
        reading { box -> box.listIds("x").map { box.message(it) } }
        val bodies = server.received.filter { "BODY" in it }
        assertTrue(bodies.isNotEmpty())
        assertTrue(bodies.toString(), bodies.all { "BODY.PEEK[" in it })
    }

    @Test
    fun `every shape of mail gives the text, sender and proof the API route gives`() {
        val text = "Rs.50.00 debited at Caf\u00E9"
        fun b64(s: String, charset: java.nio.charset.Charset) = Base64.getMimeEncoder().encodeToString(s.toByteArray(charset))
        val bodies = listOf(
            "Content-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n${b64(text, Charsets.UTF_8)}",
            "Content-Type: text/plain; charset=\"ISO-8859-1\"\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\nRs.50.00 deb=\r\nited at Caf=E9",
            "Content-Type: text/html; charset=windows-1252\r\nContent-Transfer-Encoding: base64\r\n\r\n${b64("<p>$text</p>", charset("windows-1252"))}",
            "Content-Type: multipart/mixed; boundary=a\r\n\r\n--a\r\nContent-Type: multipart/alternative; boundary=b\r\n\r\n" +
                "--b\r\nContent-Type: text/html\r\n\r\n<p>not this</p>\r\n--b\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" +
                "${b64(text, Charsets.UTF_8)}\r\n--b--\r\n--a\r\nContent-Type: text/plain; name=note.txt\r\nContent-Disposition: attachment; filename=note.txt\r\n\r\nfile\r\n--a--\r\n",
        )
        bodies.forEachIndexed { i, body -> server.mails[i + 1] = HEADERS + body }
        val mails = reading { box -> box.listIds("x").map { box.message(it)!! } }
        assertEquals(bodies.size, mails.size)
        for (mail in mails) {
            assertEquals(text, mail.text { html -> html.replace(Regex("<[^>]+>"), "") })
            assertEquals("HDFC EMAIL", BankEmailSenders.aliasFor(mail.from))
            assertEquals(SenderProof.PASS, mail.senderProof)
            assertEquals(1_798_693_200_000, mail.receivedAtMillis)
        }
    }

    @Test
    fun `only the topmost sender check is believed`() {
        server.mails[1] = "Authentication-Results: mx.google.com; dmarc=fail header.from=hdfcbank.net\r\n" + plain("Rs.10")
        assertEquals(SenderProof.FAIL, reading { it.message("f1") }!!.senderProof)
    }

    @Test
    fun `a mail that failed before is found by its id, a deleted or huge one is let go`() {
        server.mails[1] = plain("Rs.10")
        assertEquals("Rs.10", reading { it.message("f1") }!!.text { it })
        assertNull(reading { listOf(it.message("f9")) }.single())
        server.size = 50_000_000
        assertNull(reading { listOf(it.message("f1")) }.single())
    }

    @Test
    fun `a lost connection ends the run`() {
        server.mails[1] = plain("Rs.10")
        server.dropOnBody = true
        try {
            reading { it.message("f1") }
            fail("expected the run to end")
        } catch (e: GmailStopped.ConnectionLost) {
            assertNotNull(e.cause)
        }
    }

    @Test
    fun `connecting tells a wrong password, a busy Gmail, no internet and a hidden All Mail apart, and keeps only what works`() = runBlocking {
        suspend fun connect(p: String = password) = source.connect(" someone@example.com ", p)
        assertEquals(AppPasswordResult.REFUSED, connect("zzzz zzzz zzzz zzzz"))
        server.loginError = "NO [UNAVAILABLE] Temporary System Error"
        assertEquals(AppPasswordResult.UNREACHABLE, connect())
        server.loginError = null
        server.hideAllMail = true
        assertEquals(AppPasswordResult.NO_ALL_MAIL, connect())
        server.hideAllMail = false
        coVerify(exactly = 0) { passwords.save(any()) }

        assertEquals(AppPasswordResult.CONNECTED, connect("abcd efgh\u00A0ijkl mnop\n"))
        coVerify(exactly = 1) { passwords.save(match { it.address == "someone@example.com" && it.password == password }) }
        server.close()
        assertEquals(AppPasswordResult.UNREACHABLE, connect())
    }

    @Test
    fun `what isn't an app password never leaves the phone`() = runBlocking {
        assertEquals(AppPasswordResult.REFUSED, source.connect("someone@example.com", "MyRealPassw0rd!"))
        assertEquals(AppPasswordResult.REFUSED, source.connect("someone", password))
        assertTrue(server.received.isEmpty())
    }

    private fun plain(text: String) = HEADERS + "Content-Type: text/plain\r\n\r\n$text"

    @Test
    fun `a server whose certificate is for another name, or isn't trusted, gets no password`() = runBlocking {
        for ((cert, trust) in listOf(wrongHost to wrongHost.socketFactory, tls to null)) {
            FakeGmail(password, cert).use { impostor ->
                source.port = impostor.port
                source.trusted = trust
                assertEquals(AppPasswordResult.UNREACHABLE, source.connect("someone@example.com", password))
                assertTrue(impostor.received.isEmpty())
            }
        }
    }

    private companion object {
        val tls by lazy { selfSigned("IP:127.0.0.1") }
        val wrongHost by lazy { selfSigned("DNS:imap.example.com") }

        /** A throwaway certificate that the returned context also trusts. */
        fun selfSigned(name: String): SSLContext {
            val file = File.createTempFile("imap", ".p12").apply { delete(); deleteOnExit() }
            val made = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "t", "-keyalg", "EC", "-dname", "CN=test",
                "-ext", "SAN=$name", "-storetype", "PKCS12", "-storepass", "changeit", "-keystore", file.path
            ).redirectErrorStream(true).start()
            val said = made.inputStream.bufferedReader().readText()
            check(made.waitFor() == 0) { said }
            val keys = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "changeit".toCharArray()) } }
            val trust = KeyStore.getInstance("PKCS12").apply { load(null); setCertificateEntry("t", keys.getCertificate("t")) }
            return SSLContext.getInstance("TLS").apply {
                init(
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "changeit".toCharArray()) }.keyManagers,
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }.trustManagers,
                    null
                )
            }
        }

        const val HEADERS = "Authentication-Results: mx.google.com;\r\n       spf=pass smtp.mailfrom=x@hdfcbank.net;\r\n" +
            "       dmarc=pass (p=REJECT sp=REJECT dis=NONE) header.from=hdfcbank.net\r\n" +
            "Authentication-Results: mx.google.com; dmarc=pass header.from=evil.example\r\n" +
            "From: Bank Alerts <alerts@hdfcbank.net>\r\nSubject: Alert\r\nMIME-Version: 1.0\r\n"
    }
}

/** Just enough of Gmail's IMAP for [ImapGmailSource]: mail n has the id `f<n>` in hex. */
private class FakeGmail(private val password: String, tls: SSLContext) : AutoCloseable {
    val mails = sortedMapOf<Int, String>()
    val received = CopyOnWriteArrayList<String>()
    var loginError: String? = null
    var hideAllMail = false
    var dropOnBody = false
    var size: Int? = null
    private val listener = tls.serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val port = listener.localPort

    init {
        thread(isDaemon = true) { while (true) { val socket = runCatching { listener.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(socket) } } } }
    }

    override fun close() = listener.close()

    private fun serve(socket: Socket) = socket.use {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val out = socket.getOutputStream()
        fun say(line: String) { out.write("$line\r\n".toByteArray(Charsets.ISO_8859_1)); out.flush() }
        val can = "IMAP4rev1 UNSELECT AUTH=PLAIN SASL-IR X-GM-EXT-1"
        say("* OK [CAPABILITY $can] ready")
        while (true) {
            val line = input.readLine() ?: return
            received += line
            val (tag, command) = line.split(' ', limit = 2)
            val name = command.substringBefore(' ').uppercase()
            when {
                name == "CAPABILITY" -> say("* CAPABILITY $can")
                name == "AUTHENTICATE" -> {
                    val initial = command.split(' ').getOrNull(2) ?: run { say("+ "); input.readLine() }
                    val given = String(Base64.getDecoder().decode(initial)).substringAfterLast('\u0000')
                    val error = loginError ?: if (given != password) "NO [AUTHENTICATIONFAILED] Invalid credentials (Failure)" else null
                    if (error != null) { say("$tag $error"); continue }
                }
                name == "LIST" -> {
                    say("""* LIST (\HasNoChildren) "/" "INBOX"""")
                    if (!hideAllMail) say("""* LIST (\All \HasNoChildren) "/" "[Gmail]/Alle"""")
                }
                name == "EXAMINE" -> { say("* ${mails.size} EXISTS"); say("* 0 RECENT"); say("* OK [UIDVALIDITY 1]"); say("* OK [UIDNEXT 99]") }
                "SEARCH" in command -> {
                    val wanted = Regex("""X-GM-MSGID (\d+)""").find(command)?.let { it.groupValues[1].toLong().toString(16) }
                    say("* SEARCH " + mails.keys.filter { wanted == null || "f$it" == wanted }.joinToString(" "))
                }
                name == "FETCH" -> {
                    val (from, to) = command.split(' ')[1].let { it.substringBefore(':').toInt() to it.substringAfterLast(':').toInt() }
                    for (n in (from..to).filter { it in mails }) {
                        val mail = mails.getValue(n).toByteArray(Charsets.ISO_8859_1)
                        if ("BODY" in command) {
                            if (dropOnBody) return
                            out.write("* $n FETCH (BODY[] {${mail.size}}\r\n".toByteArray())
                            out.write(mail)
                            say(")")
                        } else {
                            val id = "f$n".toLong(16)
                            say(
                                """* $n FETCH (X-GM-MSGID $id INTERNALDATE "31-Dec-2026 05:00:${if (mails.size == 2) "0$n" else "00"} +0000" RFC822.SIZE ${size ?: mail.size} """ +
                                    """ENVELOPE (NIL "Alert" NIL NIL NIL NIL NIL NIL NIL NIL))"""
                            )
                        }
                    }
                }
                name == "LOGOUT" -> { say("* BYE"); say("$tag OK"); return }
            }
            say("$tag OK done")
        }
    }
}
