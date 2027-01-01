package com.pennywiseai.tracker.data.email

import com.pennywiseai.parser.core.bank.BankParserFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class BankEmailTest {

    @Test
    fun `every email alias reaches its bank's parser`() {
        val expected = mapOf(
            "HDFC EMAIL" to "HDFC Bank",
            "ICICI EMAIL" to "ICICI Bank",
            "SBI EMAIL" to "State Bank of India",
            "AXISBANK EMAIL" to "Axis Bank",
            "KOTAK EMAIL" to "Kotak Bank",
        )
        assertEquals(expected.keys, BankEmailSenders.aliases)
        expected.forEach { (alias, bank) ->
            assertEquals(alias, bank, BankParserFactory.getParser(alias)?.getBankName())
        }
    }

    @Test
    fun `only HDFC is saved without asking`() =
        assertEquals(setOf("ICICI EMAIL", "SBI EMAIL", "AXISBANK EMAIL", "KOTAK EMAIL"), BankEmailSenders.askFirstAliases)

    @Test
    fun `sender domain and its subdomains map, lookalikes do not`() {
        assertEquals("HDFC EMAIL", BankEmailSenders.aliasFor("HDFC Bank InstaAlerts <alerts@hdfcbank.net>"))
        assertEquals("SBI EMAIL", BankEmailSenders.aliasFor("donotreply@alerts.sbi.co.in"))
        assertEquals("ICICI EMAIL", BankEmailSenders.aliasFor("<x@ICICI.BANK.IN>"))
        assertNull(BankEmailSenders.aliasFor("alerts@nothdfcbank.net"))
        assertNull(BankEmailSenders.aliasFor("alerts@hdfcbank.net.evil.com"))
        assertNull(BankEmailSenders.aliasFor("no address"))
    }

    @Test
    fun `query names every domain and the start time`() {
        val q = BankEmailSenders.query(1_700_000_000)
        assertTrue(q, q.startsWith("from:(hdfcbank.net OR "))
        assertTrue(q, q.endsWith(") after:1700000000"))
    }

    @Test
    fun `plain part wins, nested and unpadded base64 decodes, whitespace collapses`() {
        val mail = GmailMessage(
            id = "1",
            payload = part(
                "multipart/mixed",
                parts = listOf(
                    part("multipart/alternative", parts = listOf(
                        part("text/html", "<p>html</p>"),
                        part("text/plain", "Rs.50.00 debited\r\n\r\n  from a/c **1234"),
                    ))
                )
            )
        )
        assertEquals("Rs.50.00 debited from a/c **1234", mail.text { error("html not used") })
    }

    @Test
    fun `html only mail goes through the converter`() {
        val mail = GmailMessage(id = "1", payload = part("text/html", "<b>Rs.10</b>"))
        assertEquals("Rs.10", mail.text { it.replace(Regex("<[^>]+>"), "") })
        assertNull(GmailMessage(id = "2").text { it })
    }

    @Test
    fun `text decodes whether Gmail kept the header's charset or converted to utf-8, hidden marks drop out`() {
        for (sent in listOf(Charsets.ISO_8859_1, Charsets.UTF_8)) {
            val mail = GmailMessage(
                id = "1",
                payload = GmailMessage.Part(
                    mimeType = "text/plain",
                    headers = listOf(GmailMessage.Header("Content-Type", "text/plain; charset=\"ISO-8859-1\"")),
                    body = GmailMessage.Body(Base64.getUrlEncoder().encodeToString("account ending\u00A05678 at Caf\u00E9".toByteArray(sent))),
                ),
            )
            assertEquals("account ending 5678 at Caf\u00E9", mail.text { it })
        }
        assertEquals("Rs.10 paid to Shop", GmailMessage(id = "2", payload = part("text/plain", "Rs.10 paid\u00A0to Shop\u200B\u034F")).text { it })
    }

    @Test
    fun `user-added senders match by address or domain, and only valid ones are kept`() {
        val custom = listOf("alerts@mybank.in", "@pay.example.com")
        assertEquals("alerts@mybank.in", BankEmailSenders.aliasFor("My Bank <ALERTS@mybank.in>", custom))
        assertNull(BankEmailSenders.aliasFor("promo@mybank.in", custom))
        assertEquals("@pay.example.com", BankEmailSenders.aliasFor("x@mail.pay.example.com", custom))
        assertEquals("HDFC EMAIL", BankEmailSenders.aliasFor("alerts@hdfcbank.net", custom))
        assertEquals("alerts@mybank.in", BankEmailSenders.normalize(" Alerts@MyBank.in "))
        assertEquals("@mybank.in", BankEmailSenders.normalize("mybank.in"))
        listOf("", "bank", "a b@x.in", "x.in) OR (y", "\"x\"@y.in").forEach { assertNull(it, BankEmailSenders.normalize(it)) }
        assertTrue(BankEmailSenders.query(0, custom).contains("alerts@mybank.in OR pay.example.com) after:0"))
        assertEquals("from:(alerts@mybank.in OR pay.example.com) after:0", BankEmailSenders.query(0, custom, builtIn = false))
        assertTrue(BankEmailSenders.isEmailSender("@pay.example.com") && BankEmailSenders.isEmailSender("HDFC EMAIL"))
        assertFalse(BankEmailSenders.isEmailSender("VM-HDFCBK"))
    }

    private fun part(type: String, text: String? = null, parts: List<GmailMessage.Part> = emptyList()) =
        GmailMessage.Part(
            mimeType = type,
            body = GmailMessage.Body(text?.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray()) }),
            parts = parts,
        )
}
