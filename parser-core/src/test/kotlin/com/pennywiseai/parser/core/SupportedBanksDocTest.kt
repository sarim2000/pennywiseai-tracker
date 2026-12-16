package com.pennywiseai.parser.core

import com.pennywiseai.parser.core.bank.BankParserFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Generates the supported-banks catalogue from the live [BankParserFactory] registry,
 * so the docs/website listing can never drift from the actual parsers.
 *
 * - Normal run (CI): asserts the committed `docs/supported-banks.json` and the README
 *   marker block are up to date. If a parser was added/removed without regenerating,
 *   this fails with a clear "run scripts/update-supported-banks.sh" message.
 * - Update mode (env `UPDATE_SUPPORTED_BANKS=true`, what the script passes): (re)writes
 *   `docs/supported-banks.json` and the README block between the markers.
 *
 * Country/flag/symbol are derived from each parser's base currency (a parser's
 * `getCurrency()`), which maps 1:1 to a country for every bank we support. Multi-currency
 * parsers (UAE, Arab Bank, CRDB, …) are grouped under their base currency.
 */
class SupportedBanksDocTest {

    private data class CountryMeta(val country: String, val flag: String, val symbol: String)

    // Currency -> country presentation. Keep in sync when a parser introduces a new currency
    // (the generator throws below if a currency is missing, so it can't be forgotten).
    private val currencyMeta = mapOf(
        "INR" to CountryMeta("India", "🇮🇳", "₹"),
        "USD" to CountryMeta("United States", "🇺🇸", "$"),
        "AED" to CountryMeta("UAE", "🇦🇪", "د.إ"),
        "THB" to CountryMeta("Thailand", "🇹🇭", "฿"),
        "NPR" to CountryMeta("Nepal", "🇳🇵", "₨"),
        "ETB" to CountryMeta("Ethiopia", "🇪🇹", "ብር"),
        "TZS" to CountryMeta("Tanzania", "🇹🇿", "TSh"),
        "PKR" to CountryMeta("Pakistan", "🇵🇰", "₨"),
        "IRR" to CountryMeta("Iran", "🇮🇷", "﷼"),
        "SAR" to CountryMeta("Saudi Arabia", "🇸🇦", "﷼"),
        "RUB" to CountryMeta("Russia", "🇷🇺", "₽"),
        "BYN" to CountryMeta("Belarus", "🇧🇾", "Br"),
        "COP" to CountryMeta("Colombia", "🇨🇴", "$"),
        "EGP" to CountryMeta("Egypt", "🇪🇬", "E£"),
        "CZK" to CountryMeta("Czech Republic", "🇨🇿", "Kč"),
        "KES" to CountryMeta("Kenya", "🇰🇪", "Ksh"),
        "NGN" to CountryMeta("Nigeria", "🇳🇬", "₦"),
        "MZN" to CountryMeta("Mozambique", "🇲🇿", "MT"),
        "LKR" to CountryMeta("Sri Lanka", "🇱🇰", "Rs"),
        "BDT" to CountryMeta("Bangladesh", "🇧🇩", "৳"),
        "TRY" to CountryMeta("Turkey", "🇹🇷", "₺"),
        "OMR" to CountryMeta("Oman", "🇴🇲", "ر.ع."),
        "QAR" to CountryMeta("Qatar", "🇶🇦", "ر.ق"),
        "JOD" to CountryMeta("Jordan", "🇯🇴", "JD"),
        "EUR" to CountryMeta("Eurozone", "🇪🇺", "€"),
        "GBP" to CountryMeta("United Kingdom", "🇬🇧", "£"),
    )

    // A currency maps 1:1 to a country for every bank we support — except where a
    // country is dollarised. El Salvador's banks quote USD, so they'd otherwise be
    // published as United States banks; override those by bank name.
    private val countryOverride = mapOf(
        "Banco Cuscatlan" to CountryMeta("El Salvador", "🇸🇻", "$"),
        "Banco Promerica" to CountryMeta("El Salvador", "🇸🇻", "$"),
        "Banco Agricola" to CountryMeta("El Salvador", "🇸🇻", "$"),
    )

    private data class CountryGroup(
        val currency: String,
        val meta: CountryMeta,
        val banks: List<String>,
    )

    private fun buildGroups(): List<CountryGroup> {
        val banks = BankParserFactory.getAllParsers()
            .map { it.getBankName() to it.getCurrency() }
            .distinct()

        val missing = banks
            .filterNot { (name, currency) -> name in countryOverride || currency in currencyMeta }
            .map { it.second }
            .distinct()
        if (missing.isNotEmpty()) {
            throw IllegalStateException(
                "No country mapping for currency code(s) $missing — add them to " +
                    "SupportedBanksDocTest.currencyMeta."
            )
        }

        return banks
            .groupBy(
                { (name, currency) -> currency to (countryOverride[name] ?: currencyMeta.getValue(currency)) },
                { it.first }
            )
            .entries
            .map { (key, names) -> CountryGroup(key.first, key.second, names.distinct().sorted()) }
            // Most banks first, then alphabetical by country.
            .sortedWith(compareByDescending<CountryGroup> { it.banks.size }.thenBy { it.meta.country })
    }

    /** Headline count used both in the JSON and the README marketing bullet. */
    private fun summaryText(groups: List<CountryGroup>): String {
        val totalBanks = groups.sumOf { it.banks.size }
        return "$totalBanks banks across ${groups.size} countries"
    }

    private fun renderJson(groups: List<CountryGroup>): String {
        fun esc(s: String) = s
            .replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        val totalBanks = groups.sumOf { it.banks.size }
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"totalBanks\": $totalBanks,\n")
        sb.append("  \"totalCountries\": ${groups.size},\n")
        sb.append("  \"countries\": [\n")
        groups.forEachIndexed { i, g ->
            sb.append("    {\n")
            sb.append("      \"country\": \"${esc(g.meta.country)}\",\n")
            sb.append("      \"flag\": \"${esc(g.meta.flag)}\",\n")
            sb.append("      \"currency\": \"${g.currency}\",\n")
            sb.append("      \"symbol\": \"${esc(g.meta.symbol)}\",\n")
            sb.append("      \"bankCount\": ${g.banks.size},\n")
            sb.append("      \"banks\": [${g.banks.joinToString(", ") { "\"${esc(it)}\"" }}]\n")
            sb.append("    }${if (i == groups.lastIndex) "" else ","}\n")
        }
        sb.append("  ]\n")
        sb.append("}\n")
        return sb.toString()
    }

    private fun renderReadmeBlock(groups: List<CountryGroup>): String {
        val totalBanks = groups.sumOf { it.banks.size }
        val sb = StringBuilder()
        sb.append("<!-- SUPPORTED_BANKS:START (generated by scripts/update-supported-banks.sh — do not edit by hand) -->\n")
        sb.append("Supporting **$totalBanks banks & services** across **${groups.size} countries** with **multi-currency** capabilities:\n")
        groups.forEach { g ->
            sb.append("\n### ${g.meta.flag} ${g.meta.country} — ${g.currency} ${g.meta.symbol} (${g.banks.size})\n")
            sb.append(g.banks.joinToString(", ") { "**$it**" })
            sb.append("\n")
        }
        sb.append("<!-- SUPPORTED_BANKS:END -->")
        return sb.toString()
    }

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists() || File(dir, "settings.gradle").exists()) {
                return dir
            }
            dir = dir.parentFile
        }
        error("Could not locate the repository root (settings.gradle[.kts] not found)")
    }

    private fun replaceMarkers(readme: String, block: String): String {
        val start = "<!-- SUPPORTED_BANKS:START"
        val endMarker = "<!-- SUPPORTED_BANKS:END -->"
        val startIdx = readme.indexOf(start)
        val endIdx = readme.indexOf(endMarker)
        require(startIdx >= 0 && endIdx > startIdx) {
            "README.md is missing the SUPPORTED_BANKS markers."
        }
        return readme.substring(0, startIdx) + block + readme.substring(endIdx + endMarker.length)
    }

    /** The current SUPPORTED_BANKS block (markers inclusive), or a clear error if absent. */
    private fun extractBlock(readme: String): String {
        val start = "<!-- SUPPORTED_BANKS:START"
        val endMarker = "<!-- SUPPORTED_BANKS:END -->"
        val startIdx = readme.indexOf(start)
        val endIdx = readme.indexOf(endMarker)
        require(startIdx >= 0 && endIdx > startIdx) {
            "README.md is missing the SUPPORTED_BANKS markers — run scripts/update-supported-banks.sh"
        }
        return readme.substring(startIdx, endIdx + endMarker.length)
    }

    private val summaryStart = "<!-- BANKS_SUMMARY -->"
    private val summaryEnd = "<!-- /BANKS_SUMMARY -->"

    /** Rewrites the inline headline count in the marketing bullet (keeps the markers). */
    private fun replaceSummary(readme: String, summary: String): String {
        val s = readme.indexOf(summaryStart)
        val e = readme.indexOf(summaryEnd)
        require(s >= 0 && e > s) { "README.md is missing the BANKS_SUMMARY markers." }
        return readme.substring(0, s + summaryStart.length) + summary + readme.substring(e)
    }

    private fun currentSummary(readme: String): String? {
        val s = readme.indexOf(summaryStart)
        val e = readme.indexOf(summaryEnd)
        if (s < 0 || e <= s) return null
        return readme.substring(s + summaryStart.length, e)
    }

    /**
     * The coverage claim in the Play Store long description. Play listings can't carry
     * HTML comment markers (they'd render as literal text), so the sentence itself is the
     * marker — this regex has to keep matching the wording in full_description.txt.
     */
    private val listingClaim = Regex("""\d+ banks and payment services across \d+ countries""")

    private fun listingText(groups: List<CountryGroup>) =
        "${groups.sumOf { it.banks.size }} banks and payment services across ${groups.size} countries"

    @Test
    fun `supported-banks catalogue is in sync`() {
        val groups = buildGroups()
        val json = renderJson(groups)
        val block = renderReadmeBlock(groups)
        val summary = summaryText(groups)

        val root = repoRoot()
        val jsonFile = File(root, "docs/supported-banks.json")
        val readmeFile = File(root, "README.md")
        // pennywise-web serves a landing page per bank/country off this same catalogue, and
        // reads it from its own classpath — so the web module gets a generated copy too.
        val webJsonFile = File(root, "pennywise-web/server/src/main/resources/supported-banks.json")
        // The Play Store long description quotes the same coverage numbers.
        val listingFile = File(root, "fastlane/metadata/android/en-US/full_description.txt")
        val claim = listingText(groups)

        val readmeText = readmeFile.readText()
        val hasReadmeMarkers = readmeText.contains("<!-- SUPPORTED_BANKS:START") && readmeText.contains("<!-- SUPPORTED_BANKS:END -->")

        if (System.getenv("UPDATE_SUPPORTED_BANKS") == "true") {
            jsonFile.parentFile.mkdirs()
            jsonFile.writeText(json)
            webJsonFile.parentFile.mkdirs()
            webJsonFile.writeText(json)
            if (hasReadmeMarkers) {
                val updated = replaceSummary(replaceMarkers(readmeText, block), summary)
                readmeFile.writeText(updated)
            }
            if (listingFile.exists()) {
                listingFile.writeText(listingFile.readText().replace(listingClaim, claim))
            }
            return
        }

        assertEquals(
            json,
            jsonFile.takeIf { it.exists() }?.readText(),
            "docs/supported-banks.json is stale — run scripts/update-supported-banks.sh"
        )
        assertEquals(
            json,
            webJsonFile.takeIf { it.exists() }?.readText(),
            "pennywise-web/server/src/main/resources/supported-banks.json is stale — " +
                "run scripts/update-supported-banks.sh"
        )
        assertEquals(
            claim,
            listingFile.takeIf { it.exists() }?.readText()?.let { listingClaim.find(it)?.value },
            "The Play listing coverage claim (fastlane/.../full_description.txt) is stale — " +
                "run scripts/update-supported-banks.sh"
        )
        if (hasReadmeMarkers) {
            assertEquals(
                block,
                extractBlock(readmeText),
                "README supported-banks block is stale — run scripts/update-supported-banks.sh"
            )
            assertEquals(
                summary,
                currentSummary(readmeText),
                "README banks-summary bullet is stale — run scripts/update-supported-banks.sh"
            )
        }
    }
}
