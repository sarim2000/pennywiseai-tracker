package com.pennywiseai.tracker.email.client

import com.pennywiseai.tracker.email.model.EmailSourceChannel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import javax.net.SocketFactory
import kotlin.concurrent.thread

class ImapClientTest {

    @Test
    fun `fetchNewMessages parses literals, MIME headers, and incremental UIDs without marking read`() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val port = server.localPort
        val observedCommands = mutableListOf<String>()

        val serverThread = thread {
            server.use { ss ->
                repeat(2) { runIdx ->
                    ss.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val out: OutputStream = sock.getOutputStream()
                        fun send(s: String) {
                            out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                        send("* OK Fake IMAP Ready")
                        while (true) {
                            val line = reader.readLine() ?: break
                            observedCommands.add(line)
                            val tag = line.substringBefore(' ')
                            val cmd = line.substringAfter(' ')
                            when {
                                cmd.startsWith("LOGIN ") -> send("$tag OK Logged in")
                                cmd == "EXAMINE INBOX" -> {
                                    send("* OK [UIDVALIDITY 777] UIDs valid")
                                    send("* OK [UIDNEXT ${if (runIdx == 0) 11 else 12}] Predicted next UID")
                                    send("$tag OK [READ-ONLY] Examine completed")
                                }
                                cmd.startsWith("UID SEARCH ") && !cmd.startsWith("UID SEARCH UID ") -> {
                                    send("* SEARCH 10")
                                    send("$tag OK Search completed")
                                }
                                cmd.startsWith("UID SEARCH UID 11:* ") -> {
                                    send("* SEARCH 11")
                                    send("$tag OK Search completed")
                                }
                                cmd.startsWith("UID FETCH 10 ") || cmd.startsWith("UID FETCH 11 ") -> {
                                    val uid = if (runIdx == 0) 10 else 11
                                    val header = "From: HDFC Bank <alerts@hdfcbank.bank.in>\r\nSubject: =?UTF-8?Q?Debit_Alert_$uid?=\r\n"
                                    val body = "Spent INR ${uid * 100} at Merchant"
                                    val hLen = header.toByteArray(Charsets.UTF_8).size
                                    val bLen = body.toByteArray(Charsets.UTF_8).size
                                    out.write(
                                        ("* $uid FETCH (UID $uid INTERNALDATE \"05-Dec-2026 10:15:00 +0530\" " +
                                            "BODY[HEADER.FIELDS (FROM SUBJECT DATE)] {$hLen}\r\n" +
                                            header +
                                            " BODY[TEXT]<0> {$bLen}\r\n" +
                                            body +
                                            ")\r\n").toByteArray(Charsets.UTF_8)
                                    )
                                    out.flush()
                                    send("$tag OK Fetch completed")
                                }
                                cmd == "LOGOUT" -> {
                                    runCatching {
                                        send("* BYE Logging out")
                                        send("$tag OK Logout completed")
                                    }
                                    break
                                }
                                else -> send("$tag BAD Unknown command")
                            }
                        }
                    }
                }
            }
        }

        val client = ImapClient().apply {
            socketFactoryProvider = { SocketFactory.getDefault() }
        }

        // First sync: baseline
        val first = client.fetchNewMessages("127.0.0.1", port, "u@test", "pw", null, null).getOrThrow()
        assertEquals(777L, first.uidValidity)
        assertEquals(10L, first.lastUid)
        assertEquals(1, first.emails.size)
        assertEquals("imap:777:10", first.emails.first().externalId)
        assertEquals(EmailSourceChannel.IMAP, first.emails.first().sourceChannel)
        assertEquals("Debit Alert 10", first.emails.first().subject)
        assertTrue(first.emails.first().bodyText.contains("Spent INR 1000"))

        // Second sync: incremental UID 11
        val second = client.fetchNewMessages("127.0.0.1", port, "u@test", "pw", 777L, 10L).getOrThrow()
        assertEquals(11L, second.lastUid)
        assertEquals(1, second.emails.size)
        assertEquals("imap:777:11", second.emails.first().externalId)
        assertEquals("Debit Alert 11", second.emails.first().subject)

        serverThread.join(3_000)
        assertTrue(observedCommands.any { it.endsWith("EXAMINE INBOX") })
        assertTrue(observedCommands.any { it.contains("BODY.PEEK[TEXT]") })
        assertFalse(observedCommands.any { it.contains("UID SEARCH ALL") })
        assertTrue(observedCommands.any { it.contains("UID SEARCH ") && it.contains("FROM \"hdfcbank") })
        assertTrue(observedCommands.any { it.contains("UID SEARCH UID 11:*") && it.contains("FROM \"hdfcbank") })
    }

    @Test
    fun `awaitIdleEvent wakes when server sends EXISTS`() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val port = server.localPort

        val serverThread = thread {
            server.use { ss ->
                ss.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val out = sock.getOutputStream()
                    fun send(s: String) {
                        out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                    send("* OK Ready")
                    while (true) {
                        val line = reader.readLine() ?: break
                        val tag = line.substringBefore(' ')
                        val cmd = line.substringAfter(' ')
                        when {
                            cmd.startsWith("LOGIN ") -> send("$tag OK Logged in")
                            cmd == "IDLE" -> {
                                send("+ idling")
                                Thread.sleep(50)
                                send("* 3 EXISTS")
                                val done = reader.readLine()
                                if (done == "DONE") {
                                    send("$tag OK Idle terminated")
                                }
                            }
                            cmd == "LOGOUT" -> {
                                send("$tag OK Bye")
                                break
                            }
                        }
                    }
                }
            }
        }

        val client = ImapClient().apply { socketFactoryProvider = { SocketFactory.getDefault() } }
        val arrived = client.openSession("127.0.0.1", port, "u@test", "pw").use { session ->
            session.awaitIdleEvent(renewIntervalMs = 5_000L, shouldStop = { false })
        }
        serverThread.join(3_000)
        assertTrue(arrived)
    }
}
