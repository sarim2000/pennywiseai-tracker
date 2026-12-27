import com.example.configureRouting
import com.example.ui.ProViews
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProOfferTest {
    @Test
    fun `the offer runs from 31 Dec to 1159 pm IST on 4 Jan`() {
        assertFalse(ProViews.offerActive(Instant.parse("2026-12-30T18:29:59Z")))
        assertTrue(ProViews.offerActive(Instant.parse("2026-12-30T18:30:00Z")))
        assertTrue(ProViews.offerActive(Instant.parse("2027-01-04T18:29:59Z")))
        assertFalse(ProViews.offerActive(Instant.parse("2027-01-04T18:30:00Z")))
    }

    @Test
    fun `cached pages expire when the offer starts and when it ends`() {
        val starts = Instant.parse("2026-12-30T18:30:00Z")
        val ends = Instant.parse("2027-01-04T18:30:00Z")
        assertEquals(starts, ProViews.offerChangesAt(Instant.parse("2026-12-28T00:00:00Z")))
        assertEquals(ends, ProViews.offerChangesAt(starts))
        assertEquals(null, ProViews.offerChangesAt(ends))
    }

    @Test
    fun `every page with the offer on it says when it changes`() = testApplication {
        application { configureRouting() }
        val expected = ProViews.offerChangesAt()?.toEpochMilli()?.toString()
        for (page in listOf("/", "/pro", "/tools/parse")) assertEquals(expected, client.get(page).headers["X-Valid-Until"], page)
    }
}

class TermsRouteTest {
    @Test
    fun `terms page loads and is linked from pro and the sitemap`() = testApplication {
        application { configureRouting() }
        assertEquals(HttpStatusCode.OK, client.get("/terms").status)
        assertTrue(client.get("/pro").bodyAsText().contains("href=\"/terms\""))
        assertTrue(client.get("/sitemap.xml").bodyAsText().contains("/terms</loc>"))
        // Google's Gmail review needs this page up, linked from the home page, with the Limited Use statement.
        val privacy = client.get("/privacy")
        assertEquals(HttpStatusCode.OK, privacy.status)
        assertTrue(privacy.bodyAsText().contains("including the Limited Use requirements"))
        assertTrue(client.get("/").bodyAsText().contains("href=\"/privacy\""))
    }
}

class ProThanksTest {
    @Test
    fun `checkout sends the buyer back to the thanks page`() {
        assertTrue(ProViews.checkoutUrl(ProViews.plans.first()).endsWith("&redirect_url=https%3A%2F%2Fpennywise.zynth.dev%2Fpro%2Fthanks"))
    }

    @Test
    fun `thanks page shows a paid key and nothing that is not key-shaped`() = testApplication {
        application { configureRouting() }
        val paid = client.get("/pro/thanks?status=succeeded&license_key=lic_TESTKEY12345")
        assertTrue(paid.bodyAsText().contains("data-key=\"lic_TESTKEY12345\""))
        assertEquals("no-store", paid.headers[HttpHeaders.CacheControl])
        assertEquals("no-referrer", paid.headers["Referrer-Policy"])

        assertFalse(client.get("/pro/thanks?status=failed&license_key=lic_TESTKEY12345").bodyAsText().contains("data-key"))
        assertFalse(client.get("/pro/thanks?status=succeeded&license_key=%3Cscript%3Ealert(1)%3C/script%3E").bodyAsText().contains("data-key"))
        assertTrue(client.get("/pro/thanks?status=succeeded").bodyAsText().contains("arrives by email"))

        // Only a confirmed failure says "not charged"; pending or a bare visit must not invite a second payment.
        assertTrue(client.get("/pro/thanks?status=failed").bodyAsText().contains("Nothing was charged"))
        assertFalse(client.get("/pro/thanks?status=processing").bodyAsText().contains("Nothing was charged"))
        assertFalse(client.get("/pro/thanks").bodyAsText().contains("Nothing was charged"))
    }
}
