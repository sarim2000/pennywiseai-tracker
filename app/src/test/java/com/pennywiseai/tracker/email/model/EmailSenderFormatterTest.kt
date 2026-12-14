package com.pennywiseai.tracker.email.model

import org.junit.Assert.assertEquals
import org.junit.Test

class EmailSenderFormatterTest {

    @Test
    fun `parses RFC-5322 display name and email address with EMAIL prefix`() {
        val parsed = EmailSenderFormatter.parse("EMAIL:HDFC Bank Alerts <alerts@hdfcbank.net>")
        assertEquals("HDFC Bank Alerts", parsed.displayName)
        assertEquals("alerts@hdfcbank.net", parsed.emailAddress)
    }

    @Test
    fun `strips surrounding quotes and handles bare email address`() {
        val quoted = EmailSenderFormatter.parse("\"ICICI Bank\" <credit_cards@icicibank.com>")
        assertEquals("ICICI Bank", quoted.displayName)
        assertEquals("credit_cards@icicibank.com", quoted.emailAddress)

        val bare = EmailSenderFormatter.parse("EMAIL:alerts@axisbank.com")
        assertEquals("", bare.displayName)
        assertEquals("alerts@axisbank.com", bare.emailAddress)
    }

    @Test
    fun `normalizes email key to lowercase address regardless of display name`() {
        assertEquals(
            "EMAIL:alerts@hdfcbank.net",
            EmailSenderFormatter.normalizeEmailKey("EMAIL:HDFC Alerts <Alerts@HdfcBank.NET>")
        )
    }
}
