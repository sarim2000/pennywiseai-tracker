package com.pennywiseai.parser.core.email

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EmailTextExtractorTest {

    @Test
    fun `decodes RFC 2047 UTF-8 Q encoded subject`() {
        val encoded = "=?UTF-8?q?=E2=9D=97__You_have_done_a_UPI_txn._Check_details!?="
        val decoded = EmailTextExtractor.decodeRfc2047(encoded)
        assertEquals("❗  You have done a UPI txn. Check details!", decoded)
    }

    @Test
    fun `decodes quoted printable soft line breaks and html tags`() {
        val rawHtml = """
            <td align=
            =3D"left" style=3D"font-family:Arial">Dear Customer,<br>Rs.2.00 is=
             debited from your Demo Bank Debit Card ending 1234 at SAMPLE SHOP on 11 A=
            ug, 2025 at 00:34:55.<br></td>
        """.trimIndent()

        val text = EmailTextExtractor.normalizeBody(rawHtml)
        assertTrue(text.contains("Rs.2.00 is debited from your Demo Bank Debit Card ending 1234 at SAMPLE SHOP on 11 Aug, 2025 at 00:34:55."), text)
    }

    @Test
    fun `extracts headers and body from complete eml message`() {
        val eml = """
            From: alerts@hdfcbank.bank.in
            Subject: =?UTF-8?q?Account_update_for_your_Bank_A/c?=
            Date: Tue, 01 Dec 2026 18:12:06 +0530
            MIME-Version: 1.0
            Content-Type: text/html; charset="UTF-8"
            Content-Transfer-Encoding: quoted-printable

            <html><body><div>Rs.150.00 is debited from your account ending 4321 towards VPA=
             shop@upi (Demo Merchant) on 01-12-26.</div></body></html>
        """.trimIndent()

        val extracted = EmailTextExtractor.extract(eml)
        assertEquals("alerts@hdfcbank.bank.in", extracted.sender)
        assertEquals("Account update for your Bank A/c", extracted.subject)
        assertTrue(extracted.receivedAtMillis > 0L)
        assertTrue(extracted.plainText.contains("Rs.150.00 is debited from your account ending 4321 towards VPA shop@upi (Demo Merchant) on 01-12-26."))
    }

    @Test
    fun `prefers text plain in multipart alternative eml`() {
        val eml = """
            From: alerts@hdfcbank.bank.in
            Subject: Transaction Alert
            Date: Wed, 02 Dec 2026 10:00:00 +0530
            Content-Type: multipart/alternative; boundary="bound123"

            --bound123
            Content-Type: text/plain; charset=UTF-8

            Rs.500.00 debited from account **4321 to VPA cafe@okbank on 02-12-26.
            --bound123
            Content-Type: text/html; charset=UTF-8

            <html><body><p>HTML copy ignored when plain exists</p></body></html>
            --bound123--
        """.trimIndent()

        val extracted = EmailTextExtractor.extract(eml)
        assertEquals(
            "Rs.500.00 debited from account **4321 to VPA cafe@okbank on 02-12-26.",
            extracted.plainText
        )
    }
}
