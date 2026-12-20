package com.example

import com.example.ui.BrandConfig
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Covers the generated bank/country landing pages.
 *
 * Only [configureRouting] is installed — the full `module()` also opens a Postgres
 * connection for the feedback feature, which these pages don't touch.
 */
class BankRoutesTest {

    private fun routingOnly(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { configureRouting() }
        block()
    }

    @Test
    fun `banks index lists every country and the live totals`() = routingOnly {
        val body = client.get("/banks").bodyAsText()
        val cat = SupportedBanks.catalogue
        assertTrue(body.contains("${cat.totalBanks} banks"), "index should quote the live bank count")
        cat.countries.forEach {
            assertTrue(body.contains(it.country), "index is missing ${it.country}")
        }
    }

    @Test
    fun `every bank in the catalogue has a reachable page`() = routingOnly {
        // Guards against slug drift: if a parser is renamed and the slug changes, or two
        // banks collide onto one URL, the sitemap would advertise a 404 to Google.
        SupportedBanks.banks.forEach { bank ->
            val response = client.get("/banks/${bank.slug}")
            assertEquals(HttpStatusCode.OK, response.status, "no page for ${bank.name} (/banks/${bank.slug})")
        }
    }

    @Test
    fun `every country in the catalogue has a reachable page`() = routingOnly {
        SupportedBanks.countries.forEach { country ->
            val slug = SupportedBanks.countrySlug(country.country)
            val response = client.get("/banks/country/$slug")
            assertEquals(HttpStatusCode.OK, response.status, "no page for ${country.country}")
        }
    }

    @Test
    fun `a bank page carries the SEO tags that make it indexable`() = routingOnly {
        val body = client.get("/banks/hdfc-bank").bodyAsText()
        assertTrue(body.contains("HDFC Bank"), "page should name the bank")
        assertTrue(
            body.contains("""<link rel="canonical" href="${BrandConfig.SITE_ORIGIN}/banks/hdfc-bank">"""),
            "page needs a canonical URL"
        )
        assertTrue(body.contains("""<meta name="description""""), "page needs a meta description")
        assertTrue(body.contains("\"@type\":\"FAQPage\""), "page needs FAQ structured data")
        assertTrue(body.contains("\"@type\":\"BreadcrumbList\""), "page needs breadcrumb structured data")
        // The parser tool is what keeps these from being thin doorway pages.
        assertTrue(body.contains("/tools/parse"), "page should link to the live parser")
    }

    @Test
    fun `sitemap advertises every page and nothing that 404s`() = routingOnly {
        val sitemap = client.get("/sitemap.xml").bodyAsText()
        val guideSubpages = com.example.ui.GuideViews.paths.filter { it != "/" && it != "/guide" }
        // "/" + "/guide" + "/tools/parse" + "/why-autocent" + "/terms" + "/banks", one page per country and per bank, then the guide subpages.
        val expected = 6 + SupportedBanks.countries.size + SupportedBanks.banks.size + guideSubpages.size
        assertEquals(expected, Regex("<loc>").findAll(sitemap).count(), "sitemap URL count")

        val originPattern = Regex.escape(BrandConfig.SITE_ORIGIN)
        val paths = Regex("<loc>$originPattern(.*?)</loc>")
            .findAll(sitemap).map { it.groupValues[1] }.toList()
        paths.forEach { path ->
            assertEquals(HttpStatusCode.OK, client.get(path).status, "sitemap advertises a dead URL: $path")
        }
    }

    @Test
    fun `robots points at the sitemap`() = routingOnly {
        val robots = client.get("/robots.txt").bodyAsText()
        assertTrue(robots.contains("Sitemap: ${BrandConfig.SITE_ORIGIN}/sitemap.xml"), robots)
    }

    @Test
    fun `home is landing page, guide is reachable, pro and discord are removed, and every page credits PennyWise`() = routingOnly {
        val home = client.get("/").bodyAsText()
        assertTrue(home.contains("Everything you get in one app"), "home page should render the landing page")
        assertTrue(home.contains("Thank you, PennyWise"), "landing page should prominently thank PennyWise")
        assertTrue(home.contains("https://pennywise.zynth.dev"), "home page should link to PennyWise")
        assertFalse(home.contains("discord.gg"), "home page must not link to Discord")
        assertFalse(home.contains("pro-banner"), "home page must not show Pro banner")

        val guide = client.get("/guide").bodyAsText()
        assertTrue(guide.contains("Master every screen of Autocent."), "/guide should render the Guide hub")
        val appGuide = client.get("/?app=1").bodyAsText()
        assertTrue(appGuide.contains("Master every screen of Autocent."), "/?app=1 should still serve the Guide hub")

        assertEquals(HttpStatusCode.NotFound, client.get("/pro").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/guide/pro").status)

        listOf("/", "/guide", "/tools/parse", "/banks", "/terms", "/why-autocent").forEach { path ->
            val body = client.get(path).bodyAsText()
            assertTrue(body.contains("https://pennywise.zynth.dev"), "$path missing PennyWise attribution link")
            assertFalse(body.contains("discord.gg"), "$path should not contain Discord link")
        }
    }

    @Test
    fun `unknown slugs 404 rather than rendering an empty page`() = routingOnly {
        assertEquals(HttpStatusCode.NotFound, client.get("/banks/not-a-real-bank").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/banks/country/atlantis").status)
    }
}
