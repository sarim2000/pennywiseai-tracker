package com.example.ui

import com.example.module
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmailParseRouteTest {

    private fun ApplicationTestBuilder.parseWebApp() {
        environment {
            config = MapApplicationConfig(
                "postgres.url" to "jdbc:h2:mem:emailtest;DB_CLOSE_DELAY=-1",
                "postgres.user" to "root",
                "postgres.password" to ""
            )
        }
        application { module() }
    }

    @Test
    fun `parse page exposes Email tab and eml file upload control`() = testApplication {
        parseWebApp()
        val response = client.get("/tools/parse")
        assertEquals(HttpStatusCode.OK, response.status)
        val html = response.bodyAsText()
        assertTrue(html.contains("tab-email"))
        assertTrue(html.contains("emlFileInput"))
        assertTrue(html.contains("/htmx/parse-email"))
    }

    @Test
    fun `htmx parse-email parses raw quoted-printable HTML snippet`() = testApplication {
        parseWebApp()
        val response = client.submitForm(
            url = "/htmx/parse-email",
            formParameters = parameters {
                append("sender", "alerts@hdfcbank.bank.in")
                append("subject", "Rs.106.00 debited via Debit Card **0987")
                append(
                    "rawEmail",
                    """<td align==3D"left">Rs.106.00 is=
 debited from your Demo Bank Debit Card ending 0987 at CAFE HUB on 15 Jun, 2021 at 05:03:24.</td>"""
                )
            }
        )
        assertEquals(HttpStatusCode.OK, response.status)
        val html = response.bodyAsText()
        assertTrue(html.contains("Parsed Email Transaction"))
        assertTrue(html.contains("HDFC Bank"))
        assertTrue(html.contains("INR 106.00"))
        assertTrue(html.contains("CAFE HUB"))
        assertTrue(html.contains("0987"))
    }

    @Test
    fun `htmx parse-email parses full uploaded eml without manual sender input`() = testApplication {
        parseWebApp()
        val rawEml = """
            From: alerts@hdfcbank.bank.in
            Subject: =?UTF-8?q?=E2=9D=97__You_have_done_a_UPI_txn._Check_details!?=
            Date: Tue, 01 Dec 2026 18:12:06 +0530
            Content-Type: text/html; charset="UTF-8"
            Content-Transfer-Encoding: quoted-printable

            <html><body>Rs.96.00 is debited from your account ending 4321 towards VPA demo@ptybl (Sample Bistro) on 03-12-23. UPI transaction reference no.: 1873434109474.</body></html>
        """.trimIndent()

        val response = client.submitForm(
            url = "/htmx/parse-email",
            formParameters = parameters {
                append("rawEmail", rawEml)
            }
        )
        assertEquals(HttpStatusCode.OK, response.status)
        val html = response.bodyAsText()
        assertTrue(html.contains("Parsed Email Transaction"))
        assertTrue(html.contains("INR 96.00"))
        assertTrue(html.contains("Sample Bistro"))
        assertTrue(html.contains("1873434109474"))
    }
}
