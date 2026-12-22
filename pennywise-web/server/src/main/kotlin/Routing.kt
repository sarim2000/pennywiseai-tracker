package com.example

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.html.*
import io.ktor.server.plugins.cors.routing.*
import com.pennywiseai.parser.core.bank.BankParserRegistry
import com.pennywiseai.parser.core.bank.*
import com.pennywiseai.parser.core.email.EmailParserFactory
import com.example.ui.BrandConfig
import com.example.ui.ParseViews.respondParsePage
import com.example.ui.ParseViews.renderParseResult
import com.example.ui.ParseViews.renderEmailParseResult
import com.example.ui.BankViews
import com.example.ui.BankViews.respondBankPage
import com.example.ui.BankViews.respondBanksIndex
import com.example.ui.BankViews.respondCountryPage
import com.example.ui.PrivacyViews.respondPrivacyPage
import com.example.ui.TermsViews.respondTermsPage
import com.example.ui.WhyViews.respondWhyPage
import com.example.ui.HomeViews.respondHomePage
import com.example.ui.GuideViews.respondGuideHub
import com.example.ui.GuideViews.respondGuidePage

fun Application.configureRouting() {
    install(CORS) {
        anyHost()
        allowHeader(HttpHeaders.ContentType)
    }

    val registry = BankParserRegistry(
        listOf(
            HDFCBankParser(), SBIBankParser(), ICICIBankParser(), AxisBankParser(), KotakBankParser(),
            FederalBankParser(), IDFCFirstBankParser(), IDBIBankParser(), CanaraBankParser(), BankOfBarodaParser(),
            BankOfIndiaParser(), IndianBankParser(), IndianOverseasBankParser(), CentralBankOfIndiaParser(),
            CityUnionBankParser(), KarnatakaBankParser(), PNBBankParser(), UnionBankParser(), JKBankParser(),
            AirtelPaymentsBankParser(), IPPBParser(), JioPaymentsBankParser(), JioPayParser(), JupiterBankParser(),
            HSBCBankParser(), SliceParser(), LazyPayParser(), AMEXBankParser(), OneCardParser(), SouthIndianBankParser(),
            UtkarshBankParser(), DBSBankParser(), JuspayParser(),
            // Pluxee (#685) — the web tester advertises a Pluxee sample, so the
            // /htmx/parse registry must be able to parse it too.
            PluxeeBankParser(),
            // Sri Lanka (#658) — the web tester advertises NDB samples, so the
            // /htmx/parse registry must be able to parse them too.
            NDBBankParser(),
            // ComBank (Sri Lanka, #848) — the web tester advertises its sample too.
            ComBankParser(),
            // Bank of Ceylon (Sri Lanka, #1825) — the web tester advertises its sample too.
            BOCBankParser(),
            // Fineco (Italy, #1832) — the web tester advertises its sample too.
            FinecoBankParser(),
            // Ethiopia (#716) — Bank of Abyssinia.
            BankOfAbyssiniaParser(),
            // ZamZam Bank (Ethiopia) (#720)
            ZamZamBankParser(),
            // Siket Bank (Ethiopia, #717)
            SiketBankParser(),
            // Awash Bank (Ethiopia) (#718)
            AwashBankParser(),
            // Apollo mobile wallet (Ethiopia) (#719)
            ApolloParser(),
            // El Salvador (#755, #756, #757) — Spanish/USD parsers.
            BancoCuscatlanParser(), BancoPromericaParser(), BancoAgricolaParser(),
            // Jordan (#955) — the web tester advertises JIB and Safwa samples.
            JordanIslamicBankParser(), IslamicInternationalArabBankParser(),
            BankAlEtihadParser(), SafwaIslamicBankParser(),
            // Orange Money (Jordan) — the web tester advertises its samples.
            OrangeMoneyJordanParser()
        )
    )

    routing {
        // Serve static resources
        staticResources("/static", "static")

        // Serve Landing page at root (keep ?app=1 opening the Guide hub for in-app links)
        get("/") {
            if (call.request.queryParameters["app"] == "1") call.respondGuideHub()
            else call.respondHomePage()
        }
        get("/privacy") { call.respondPrivacyPage() }
        get("/terms") { call.respondTermsPage() }
        get("/why-autocent") { call.respondWhyPage() }
        get("/guide") { call.respondGuideHub() }
        get("/guide/{slug}") {
            if (!call.respondGuidePage(call.parameters["slug"].orEmpty())) call.respond(HttpStatusCode.NotFound, "Unknown guide")
        }
        get("/tools/parse") { call.respondParsePage() }

        // Long-tail landing pages, one per supported bank/country. Generated from the
        // same catalogue the README and Play listing use, so they can never advertise a
        // bank we don't actually parse.
        get("/banks") { call.respondBanksIndex() }
        get("/banks/country/{slug}") {
            val country = SupportedBanks.country(call.parameters["slug"].orEmpty())
            if (country == null) call.respond(HttpStatusCode.NotFound, "Unknown country")
            else call.respondCountryPage(country)
        }
        get("/banks/{slug}") {
            val bank = SupportedBanks.bank(call.parameters["slug"].orEmpty())
            if (bank == null) call.respond(HttpStatusCode.NotFound, "Unknown bank")
            else call.respondBankPage(bank)
        }

        get("/sitemap.xml") {
            call.respondText(BankViews.buildSitemap(), ContentType.Text.Xml)
        }
        get("/robots.txt") {
            call.respondText(BankViews.buildRobots(), ContentType.Text.Plain)
        }

        // HTMX endpoint that returns an HTML snippet with parsed result
        post("/htmx/parse") {
            val params = call.receiveParameters()
            val sender = params["sender"]?.trim().orEmpty()
            val smsBody = params["smsBody"]?.trim().orEmpty()
            val tsStr = params["timestamp"]?.trim()
            val ts = tsStr?.toLongOrNull() ?: System.currentTimeMillis()

            if (sender.isEmpty() || smsBody.isEmpty()) {
                call.respondHtml(HttpStatusCode.BadRequest) {
                    body {
                        div {
                            p { +"Sender and message body are required." }
                        }
                    }
                }
                return@post
            }

            val parser = registry.getParser(sender)
            val parsed = parser?.parse(smsBody, sender, ts)

            call.respondHtml(HttpStatusCode.OK) { body { renderParseResult(parsed, sender, smsBody) } }
        }

        // HTMX endpoint for testing email HTML or raw .eml parsing
        post("/htmx/parse-email") {
            val params = call.receiveParameters()
            val sender = params["sender"]?.trim().orEmpty()
            val subject = params["subject"]?.trim().orEmpty()
            val rawEmail = params["rawEmail"]?.trim().orEmpty()
            val tsStr = params["timestamp"]?.trim()
            val ts = tsStr?.toLongOrNull() ?: System.currentTimeMillis()

            if (rawEmail.isEmpty()) {
                call.respondHtml(HttpStatusCode.BadRequest) {
                    body {
                        div {
                            p { +"Email HTML or .eml content is required." }
                        }
                    }
                }
                return@post
            }

            val result = EmailParserFactory.parseEmailDetailed(
                subject = subject,
                body = rawEmail,
                sender = sender,
                timestamp = ts
            )

            call.respondHtml(HttpStatusCode.OK) {
                body {
                    renderEmailParseResult(
                        result = result,
                        senderInput = sender,
                        subjectInput = subject,
                        rawEmailInput = rawEmail
                    )
                }
            }
        }
    }
}
