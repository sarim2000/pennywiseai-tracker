package com.pennywiseai.tracker.data.receipt

import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.Month
import kotlin.math.abs

/**
 * Reads a receipt's total, date, shop and currency out of the text lines OCR found on it,
 * top to bottom. Every field is a best guess and null when unclear: the form shows what
 * was found and the user checks it before saving.
 */
object ReceiptExtractor {
    data class Scan(
        val amount: BigDecimal? = null,
        // What the amount's printed currency mark could be: empty when none is printed, one
        // code when it names one ("AED", "€"), several when it's shared ("$", "Rs").
        val currencies: Set<String> = emptySet(),
        val date: LocalDate? = null,
        val merchant: String? = null,
    ) {
        /** The amount's currency when the receipt names exactly one. */
        val currency: String? get() = currencies.singleOrNull()

        val isEmpty: Boolean get() = amount == null && date == null && merchant == null
    }

    /**
     * [knownMerchants] are the user's past merchants: a header line that matches one is
     * named as the user already knows it. [currency] is the form's: a figure with no
     * currency printed by it is read with that currency's decimals ("12.500" is 12.5 dinars
     * but twelve thousand five hundred rupees); null leaves such a figure unread.
     *
     * The text comes from a Latin-script OCR model, so labels in other scripts (the Arabic
     * and Devanagari ones below) only help when the receipt also prints them in Latin
     * letters or OCR is upgraded; they never match anything wrongly.
     */
    fun extract(
        lines: List<String>,
        knownMerchants: List<String> = emptyList(),
        today: LocalDate = LocalDate.now(),
        currency: String? = null,
    ): Scan {
        val clean = lines.map { line ->
            // A run between two digits ("9...45") is a misread figure, left for MALFORMED to catch.
            LEADERS.replace(line) { m ->
                val inFigure = line.getOrNull(m.range.first - 1)?.isDigit() == true && line.getOrNull(m.range.last + 1)?.isDigit() == true
                if (inFigure) m.value else " "
            }.trim()
        }.filter { it.isNotEmpty() }
        val total = total(clean, currency)
        return Scan(
            amount = total?.first,
            currencies = total?.second.orEmpty(),
            date = purchaseDate(clean, today),
            merchant = merchant(clean, knownMerchants),
        )
    }

    // A row of dots or dashes leading from a label to its figure ("TOTAL.....9.45") is part of
    // neither: left in, the dots hide the figure and a dash reads as its minus sign.
    private val LEADERS = Regex("""[.…·•_=*~-]{3,}|…""")

    // ── Total ──

    // Strongest first: the whole bill or what was paid beats what's due, which beats a bare
    // "Total", which beats a balance due.
    private val PAID_TOTAL = listOf("grand total", "amount paid", "total paid")
    private val STRONG_TOTAL = listOf(
        "amount due", "total due", "total payable",
        "net payable", "net amount", "net total", "to pay", "الإجمالي", "الاجمالي", "कुल",
    )

    // What's left after part of the bill was paid: below a bare "Total", so the full bill wins
    // when both are printed ("TOTAL 100.00", "Balance due 40.00").
    private val BALANCE = listOf("balance due")
    private val TOTAL = Regex("""\b(?:total|net)\b|المجموع""")

    // Lines that name a part of the bill, or what was handed over, rather than the bill.
    private val NOT_TOTAL = Regex(
        """\b(?:sub\s*-?\s*total|taxes?|vat|gst|tip|change|cash|tendered|discount|savings?|round(?:ing)?)\b|الفرعي|ضريبة"""
    )

    // "incl. VAT", "VAT included", "with tip", "after discount": the tax, tip or discount is
    // inside this figure, so the line isn't the tax's, the tip's or the discount's own.
    private val PART_INCLUDED = Regex(
        """\b(?:incl?|including|inclusive|with|after)\b\.?\s*(?:of\s+)?(?:all\s+)?(?:tax(?:es)?|vat|gst|tip|discount|savings?|rounding)\b|\b(?:tax(?:es)?|vat|gst|tip)\s+incl(?:uded|usive)?\b\.?"""
    )

    // What was handed over and given back. Printed on a total's row after its figure
    // ("TOTAL 9.45 CASH 20.00"), the row from there on is the cash, not the bill.
    private val HANDED_OVER = Regex("""\b(?:cash|change|tendered)\b""", RegexOption.IGNORE_CASE)

    // Change given back or cash tendered on the receipt: its "Amount paid" is the cash handed
    // over ("Total 118.00", "Amount Paid 200.00", "Change 82.00"), not the bill.
    private val CHANGE_GIVEN = Regex("""\b(?:change|tendered)\b""", RegexOption.IGNORE_CASE)
    private val CASH_PAID = Regex("""\b(?:amount|total)\s+paid\b""", RegexOption.IGNORE_CASE)

    // Short letter marks of Gulf currencies ("KD 12.500", "SR 45.00"). Too common as words to
    // name a currency anywhere, but right before a figure they say whose it is: read when
    // that is the form's currency, left blank when it isn't.
    private val UNPLACED_MARK = Regex("""(?<![A-Za-z])(KD|BD|SR|QR|RO|JD|LE)\.?\s*$""")
    private val UNPLACED_CODES = mapOf(
        "KD" to "KWD", "BD" to "BHD", "SR" to "SAR", "QR" to "QAR", "RO" to "OMR", "JD" to "JOD", "LE" to "EGP"
    )

    // "before tax", "excl. VAT", "pre-tax": the bill without its tax, never what was paid.
    private val PRE_TAX = Regex(
        """\b(?:before|excl?|excluding|exclusive|pre|without|w/o)\b[.\s-]*(?:of\s+)?(?:tax(?:es)?|vat|gst)\b"""
    )

    // A count or weight printed by a total ("TOTAL ITEMS 12", "TOTAL (2 ITEMS) 9.45", "Total
    // weight 1.25 kg"): not money. It's taken out of the line, and a line left with no figure
    // isn't a total. A count never starts inside a figure ("TOTAL 9.45 ITEMS 2" keeps 9.45).
    private val COUNT_NOTE = Regex(
        """\(?(?<![\d.,])\b\d+\s*(?:items?|qty|pcs|pieces|units?)\b\)?|\b(?:items?|qty|quantity|count|pcs|pieces|units?)\s*[:=]?\s*\d+\b(?![.,]\d)|\bweight\s*[:=]?\s*\d+(?:[.,]\d+)?\s*(?:kgs?)?|(?<![\d.,])\b\d+(?:[.,]\d+)?\s*kgs?\b""",
        RegexOption.IGNORE_CASE,
    )

    // A date or a time would otherwise read as amounts ("12.05", "10:45").
    private val DATE_OR_TIME = Regex("""\d{1,4}[./-]\d{1,2}[./-]\d{1,4}|\d{1,2}:\d{2}(?::\d{2})?""")

    // Thousands may be grouped by a (narrow) no-break or thin space anywhere ("1 234.56"), and by
    // a plain space before a decimal comma ("1 234,56"); a plain space before a decimal point is
    // more likely two figures ("Qty 3 120.00"), unless a total's currency comes right before it.
    private val NUMBER = Regex(
        """(?<![\d.,])(?:\d{1,3}(?:[\u00A0\u202F\u2009]\d{3})+(?:[.,]\d+)?(?!\d)|\d{1,3}(?: \d{3})+,\d+|\d+(?:[.,]\d+)*)"""
    )
    // Rates such as "20%" and "2,5 %" share the line with bills but are never amounts.
    private val PERCENTAGE = Regex(
        """(?<![\d.,])[+\-\u2212]?(?:[.,]\d+|${NUMBER.pattern})[\s\u00A0\u202F\u2009]*[%٪％]"""
    )
    // A figure OCR broke up ("9..45", "9. 45", "20'.00"): misread, not a 9 or a 45 to fill in.
    private val MALFORMED = Regex("""\d(?:[.,]{2,}|[.,]\s|['’`´"][.,]?)\d""")
    private val SPACED = Regex("""(?<![\d.,])\d{1,3}(?: \d{3})+(?:\.\d+)?(?![\d.,])""")
    // Tesseract's English model commonly misreads the Indian Rupee glyph "₹" before digits as a stray letter.
    // Never include digits here (e.g. "2") so real leading digits like "2125.00" are never stripped.
    private val TESS_RUPEE_MISREAD = Regex("""(?:(?<=\s)|^)[zZfFtTrR¥](?=\d{1,3}(?:[.,]\d{3})*(?:[.,]\d{2})?\b)""")
    private val GROUP_SPACE = Regex("""[ \u00A0\u202F\u2009]""")
    private const val MAX_AMOUNT = 10_000_000

    /**
     * The total and its currency. A labeled total that can't be read for sure (no figure by
     * it, a figure whose decimals are unclear, two currencies) leaves the amount out rather
     * than guessing another figure; only a receipt with no total label at all falls back to
     * its largest figure with decimals.
     */
    private fun total(allLines: List<String>, formCurrency: String?): Pair<BigDecimal, Set<String>>? {
        // A line whose only figure was a count or weight drops out; one with a count note keeps the rest.
        val cashPaid = allLines.any { CHANGE_GIVEN.containsMatchIn(it) }
        val lines = allLines.filterNot { cashPaid && CASH_PAID.containsMatchIn(it) }.mapNotNull { line ->
            val withoutRates = PERCENTAGE.replace(line, " ").trim()
            val kept = COUNT_NOTE.replace(withoutRates, " ").trim()
            if (kept != withoutRates && !NUMBER.containsMatchIn(DATE_OR_TIME.replace(kept, " "))) null else kept
        }
        // A figure with no currency by it is in the one the receipt declares ("Currency: AED"),
        // never one borrowed from another line: with no declaration it's the form's, unless the
        // receipt names two that can't be the same ("1 USD = 3.67 AED") and so it's unclear.
        val unnamed = declaredCurrency(lines) ?: emptySet<String>().takeIf { currencyOf(lines.joinToString(" ")) != null }
        // Per labeled line: its rank and what it reads, null when it can't be read.
        val found = mutableListOf<Pair<Int, Pair<BigDecimal, Set<String>>?>>()
        lines.forEachIndexed { i, row ->
            val line = beforeHandedOver(row)
                // Strip Indian trailing "/-" or "=" currency terminators (e.g. "1,250.00 /-")
                .replace(Regex("""\s*/-\s*$"""), "")
            val lower = PART_INCLUDED.replace(line.lowercase(), " ")
            val rank = when {
                PRE_TAX.containsMatchIn(lower) -> 0
                PAID_TOTAL.any { it in lower } -> 4
                STRONG_TOTAL.any { it in lower } -> 3
                BALANCE.any { it in lower } -> 1
                TOTAL.containsMatchIn(lower) && !NOT_TOTAL.containsMatchIn(lower) -> 2
                else -> 0
            }
            if (rank == 0) return@forEachIndexed
            // OCR can put the figure on the line under its label, maybe with its currency (or a stray blank/divider line).
            val figureLine = if (NUMBER.containsMatchIn(DATE_OR_TIME.replace(line, " "))) line
            else lines.getOrNull(i + 1)?.takeIf { isFigureLine(it) }
                ?: lines.getOrNull(i + 2)?.takeIf { isFigureLine(it) }
            val parsed = figureLine?.let { fl ->
                read(if (fl == line) line else "$line $fl", fl, unnamed, formCurrency)
                    // Tesseract's eng.traineddata often misreads "₹1,250.00" as "Z1,250.00" / "F1,250.00" / "R1,250.00"
                    // or adds a stray pipe/asterisk beside a bold Grand Total figure; retry once on strong total lines.
                    ?: if (rank >= 3 && formCurrency == "INR") {
                        val cleanedRupee = fl.replace(TESS_RUPEE_MISREAD, "₹")
                        if (cleanedRupee != fl) read(if (fl == line) cleanedRupee else "$line $cleanedRupee", cleanedRupee, unnamed, formCurrency) else null
                    } else null
            }
            found += rank to parsed
        }
        if (found.isEmpty()) return read(lines.filterNot { NOT_TOTAL.containsMatchIn(it.lowercase()) }, unnamed, formCurrency)
        // Nothing left to pay ("Balance due 0.00") isn't what the bill came to.
        val candidates = found.filterNot { it.second?.first?.signum() == 0 }
        val top = candidates.maxOfOrNull { it.first } ?: return null
        val best = candidates.filter { it.first == top }.map { it.second ?: return null }
        // Totals in two currencies (a dual-currency receipt): which was paid isn't clear.
        if (best.map { it.second }.distinct().size > 1) return null
        // Two totals of the same weight that differ ("Total MRP 1500.00", "Total 1200.00"): unclear.
        if (best.any { it.first.compareTo(best.first().first) != 0 }) return null
        return best.first()
    }

    /** [row] up to what was handed over, when that's printed after a figure; else all of it. */
    private fun beforeHandedOver(row: String): String {
        val figure = NUMBER.find(row) ?: return row
        val handedOver = HANDED_OVER.find(row, figure.range.last + 1) ?: return row
        return row.substring(0, handedOver.range.first).trim()
    }

    /** The largest figure on [figureLine] with the currency printed on [text] (its label and figure lines). */
    private fun read(text: String, figureLine: String, unnamed: Set<String>?, formCurrency: String?): Pair<BigDecimal, Set<String>>? {
        val named = named(currencyOf(text) ?: return null, unnamed) ?: return null
        // No currency anywhere, not even the form's: the figure can't be told.
        if (named.isEmpty() && formCurrency == null) return null
        val digits = digitsOf(named, formCurrency)
        val values = amountsOrNull(figureLine, digits, formCurrency) ?: return null
        // Two different figures on the total's line ("TOTAL 9.45 Invoice #1250"): which is the bill isn't clear.
        if (values.any { it.compareTo(values.first()) != 0 }) return null
        return values.firstOrNull()?.let { it to named }
    }

    /** No total label: the largest figure written with the currency's decimals is most likely what was paid. */
    private fun read(lines: List<String>, unnamed: Set<String>?, formCurrency: String?): Pair<BigDecimal, Set<String>>? {
        val reads = lines.mapNotNull { line ->
            val named = currencyOf(line)?.let { named(it, unnamed) } ?: return@mapNotNull null
            val digits = digitsOf(named, formCurrency) ?: return@mapNotNull null
            amounts(line, digits, centsOnly = true).maxOrNull()?.let { it to named }
        }
        // Figures in more than one currency: which of them was paid isn't clear.
        if (reads.map { it.second }.distinct().size > 1) return null
        return reads.maxByOrNull { it.first }
    }

    /**
     * The currencies a figure is in: the ones printed by it ([printed]), narrowed by what the
     * receipt declares ("Currency: USD" makes "$" US dollars); [unnamed] when none is printed.
     * Null when unclear: no currency to go by, or a mark the declaration rules out.
     */
    private fun named(printed: Set<String>, unnamed: Set<String>?): Set<String>? = when {
        printed.isEmpty() -> unnamed
        unnamed.isNullOrEmpty() -> printed
        else -> (printed intersect unnamed).ifEmpty { null }
    }

    // A line holding only a figure, maybe with its currency or trailing "/-": "27.30", "AED 27.30", "1,250.00 /-".
    private fun isFigureLine(line: String): Boolean {
        val cleaned = line.replace(Regex("""\s*/-\s*$"""), "")
        return NUMBER.containsMatchIn(cleaned) && CURRENCY_WORDS.replace(cleaned, " ").none(Char::isLetter)
    }

    /** How many decimals [currencies] count, or the form's when none is printed; null when unclear. */
    private fun digitsOf(currencies: Set<String>, formCurrency: String?): Int? {
        if (currencies.isEmpty()) return formCurrency?.let(MinorUnits::digits)
        return currencies.map(MinorUnits::digits).distinct().singleOrNull()
    }

    /** The amounts on [line] read with [digits] decimals; null when one of them can't be read for sure. */
    private fun amountsOrNull(line: String, digits: Int?, formCurrency: String?): List<BigDecimal>? {
        val text = DATE_OR_TIME.replace(line, " ").let { stripped ->
            // "AED 1 250.00" is one figure; "Total 3 120.00" may be a count and a price.
            val spaced = SPACED.findAll(stripped).toList()
            if (spaced.any { !afterCurrency(stripped, it.range.first) }) return null
            SPACED.replace(stripped) { it.value.replace(' ', '\u00A0') }
        }
        if (MALFORMED.containsMatchIn(text)) return null
        val tokens = NUMBER.findAll(text).toList()
        // A refund or a credit ("TOTAL -12.50"): not a purchase to fill in.
        if (tokens.any { negative(text, it.range) || misread(text, it.range) }) return null
        val otherCurrency = tokens.any { token ->
            UNPLACED_MARK.find(text.substring(0, token.range.first))?.let { UNPLACED_CODES[it.groupValues[1]] != formCurrency } == true
        }
        if (otherCurrency) return null
        val values = tokens.map { amount(it.value, digits, centsOnly = false) ?: return null }
        return values.filter { it < BigDecimal(MAX_AMOUNT) }
    }

    /** Whether a currency mark or code ends [text] just before [index]. */
    private fun afterCurrency(text: String, index: Int): Boolean {
        val before = text.substring(0, index).trimEnd()
        return CURRENCY_WORDS.findAll(before).any { it.range.last == before.lastIndex }
    }

    /** The amounts on [line]; with [centsOnly], only figures written with the currency's decimals. */
    internal fun amounts(line: String, digits: Int? = 2, centsOnly: Boolean = false): List<BigDecimal> {
        val text = DATE_OR_TIME.replace(line, " ")
        return NUMBER.findAll(text)
            .filterNot { negative(text, it.range) || misread(text, it.range) }
            .mapNotNull { amount(it.value, digits, centsOnly) }
            .filter { it.signum() > 0 && it < BigDecimal(MAX_AMOUNT) }
            .toList()
    }

    /**
     * Whether the figure at [range] in [text] touches a letter that isn't its currency: OCR
     * read one of its digits as a letter ("A713" for 47.13, "9.4S"), so the digits left
     * aren't the figure. A word run into a figure ("TOTAL12.50") is still a label.
     */
    private fun misread(text: String, range: IntRange): Boolean {
        val lettersBefore = text.substring(0, range.first).takeLastWhile(Char::isLetter).length
        val before = lettersBefore in 1..2 && !afterCurrency(text, range.first)
        val after = text.getOrNull(range.last + 1)?.isLetter() == true && CURRENCY_WORDS.matchAt(text, range.last + 1) == null
        return before || after
    }

    /**
     * Whether a minus sign stands right by the figure at [range] in [text]: before it, maybe
     * across its currency ("-12.50", "-€12.50", "€-12.50", "-EUR12.50", "-EUR 12.50"), or after
     * it ("12.50-"). A dash set apart by spaces ("TOTAL - 12.50", "TOTAL - EUR 12.50") or
     * joining words ("Item-2") isn't one.
     */
    private fun negative(text: String, range: IntRange): Boolean {
        fun minus(i: Int) = text.getOrNull(i)?.let { it == '-' || it == '\u2212' } == true
        fun apart(i: Int) = text.getOrNull(i)?.isLetterOrDigit() != true
        val head = text.substring(0, range.first)
        // The currency written just before the figure: a mark or a code, maybe a space after it.
        val currency = CURRENCY_WORDS.findAll(head).lastOrNull()?.takeIf { head.substring(it.range.last + 1).isBlank() }
        var before = (currency?.range?.first ?: range.first) - 1
        // A symbol the app has no currency for still isn't part of the figure.
        if (currency == null && text.getOrNull(before)?.let { Character.getType(it) == Character.CURRENCY_SYMBOL.toInt() } == true) before--
        val after = range.last + 1
        // Accounting style: the figure and its currency in parentheses ("(USD 12.50)", "(12.50)").
        val bracketed = text.getOrNull(before) == '(' && text.getOrNull(after) == ')'
        return bracketed || (minus(before) && apart(before - 1)) || (minus(after) && apart(after + 1))
    }

    /**
     * "1,234.56", "1.234,56", "9,45", "1,200", "1 234,56" → a number, read with the [digits]
     * decimals its currency counts: the last separator is the decimal point when it differs
     * from the others or fewer than three digits follow it; three digits after a lone separator
     * are fils for a three-decimal currency ("12.500" dinars) and thousands otherwise ("1,200"
     * rupees), and unclear when [digits] is unknown (null). Thousands separators must group by
     * three (or by two before that, as in "1,25,000").
     */
    private fun amount(token: String, digits: Int?, centsOnly: Boolean): BigDecimal? {
        val plain = GROUP_SPACE.replace(token, "")
        val parts = plain.split('.', ',')
        if (parts.size == 1) return if (centsOnly) null else plain.toBigDecimalOrNull()
        val separators = plain.filter { it == '.' || it == ',' }
        val last = parts.last()
        if (separators.dropLast(1).toSet().size > 1) return null
        val hasDecimals = when {
            separators.dropLast(1).any { it == separators.last() } -> false
            separators.length > 1 || last.length < 3 -> true
            last.length == 3 -> (digits ?: return null) == 3
            else -> return null
        }
        if (hasDecimals && last.length > (digits ?: 3)) return null
        val groups = if (hasDecimals) parts.dropLast(1) else parts
        if (groups.size > 1 && (groups.last().length != 3 || groups.drop(1).any { it.length !in 2..3 })) return null
        if (centsOnly && (!hasDecimals || last.length != digits)) return null
        val whole = groups.joinToString("")
        return (if (hasDecimals) "$whole.$last" else whole).toBigDecimalOrNull()
    }

    // ── Currency ──

    // Marks that name one currency. Read longest first, so "E£" is pounds of Egypt, not "£".
    private val CURRENCY_MARKS = mapOf(
        "₹" to "INR", "€" to "EUR", "£" to "GBP", "₩" to "KRW", "₱" to "PHP", "₺" to "TRY",
        "₫" to "VND", "₦" to "NGN", "৳" to "BDT", "د.إ" to "AED", "ر.س" to "SAR",
        "E£" to "EGP", "฿" to "THB", "₪" to "ILS", "₴" to "UAH", "zł" to "PLN", "Kč" to "CZK",
    ).entries.sortedByDescending { it.key.length }

    // Letter marks that name one currency, as printed: "RM 27.30", "Dhs 25.00", "Rp 15.000".
    // Short ones that are also common words or labels ("SR", "QR", "LE") are left out.
    private val WORD_MARKS = mapOf("RM" to "MYR", "Dhs" to "AED", "DHS" to "AED", "Dh" to "AED", "Rp" to "IDR")
    private val WORD_MARK = Regex("""(?<![A-Za-z])(?:RM|Dhs|DHS|Dh|Rp)(?![A-Za-z])\.?""")
    private val CURRENCY_CODES = setOf(
        "INR", "USD", "EUR", "GBP", "AED", "SAR", "QAR", "KWD", "BHD", "OMR", "JOD", "EGP",
        "PKR", "BDT", "LKR", "NPR", "SGD", "MYR", "THB", "IDR", "PHP", "VND", "JPY", "CNY",
        "KRW", "AUD", "NZD", "CAD", "CHF", "SEK", "NOK", "DKK", "PLN", "CZK", "HUF",
        "ZAR", "NGN", "KES", "BRL", "MXN", "UAH", "ILS",
    ) + CurrencyFormatter.getSupportedCurrencies()

    // A code may touch its figure ("27.30AED"), but not another letter.
    private val CODE = Regex("""(?<![A-Za-z])[A-Z]{3}(?![A-Za-z])""")

    // Dollar signs with their country letters name one currency; a bare "$", "¥", "Rs" or
    // "kr" is shared by several, and only says which ones it could be.
    private val PREFIXED_DOLLARS = mapOf("US" to "USD", "A" to "AUD", "AU" to "AUD", "C" to "CAD", "CA" to "CAD", "NZ" to "NZD", "S" to "SGD", "SG" to "SGD", "HK" to "HKD", "R" to "BRL", "MX" to "MXN")
    private val DOLLAR = Regex("""(?<![A-Za-z])([A-Z]{1,2})?\$""")
    private val DOLLARS = setOf("USD", "CAD", "AUD", "NZD", "SGD", "HKD", "TWD", "MXN", "ARS", "CLP", "COP", "JMD", "TTD", "BSD", "BBD", "FJD")
    private val RUPEES = Regex("""(?<![A-Za-z])rs(?![A-Za-z])\.?""", RegexOption.IGNORE_CASE)
    private val RUPEE_CODES = setOf("INR", "PKR", "LKR", "NPR")
    private val YEN = setOf("JPY", "CNY")
    private val KRONOR = Regex("""(?<![A-Za-z])kr(?![A-Za-z])\.?""", RegexOption.IGNORE_CASE)
    private val KRONA_CODES = setOf("SEK", "NOK", "DKK", "ISK")

    // Everything [currencyOf] reads as a currency, to see past it on a figure's line.
    private val CURRENCY_WORDS = Regex(
        (
            CURRENCY_MARKS.map { Regex.escape(it.key) } +
                listOf(WORD_MARK.pattern, CURRENCY_CODES.joinToString("|", """(?<![A-Za-z])(?:""", """)(?![A-Za-z])"""), DOLLAR.pattern, "(?i:${RUPEES.pattern}|${KRONOR.pattern})", "¥")
            ).joinToString("|")
    )

    // "Currency: AED", "All amounts in EUR": a line saying what every figure on the receipt is in.
    private val DECLARATION = Regex("""\b(?:currency|(?:amounts?|prices?|figures)\s+(?:are\s+)?in)\b""", RegexOption.IGNORE_CASE)

    /** The currency the receipt declares on a line of its own, with no figure; null when there's none. */
    private fun declaredCurrency(lines: List<String>): Set<String>? =
        lines.filter { DECLARATION.containsMatchIn(it) && it.none(Char::isDigit) }
            .takeIf { it.isNotEmpty() }
            ?.let { currencyOf(it.joinToString(" ")) }
            ?.takeIf { it.isNotEmpty() }

    /**
     * The currencies [text] can be in: empty when none is named, the one it names, or the
     * ones a shared mark could be. Null when it names two that can't be the same ("1 USD =
     * 3.67 AED"), so no single currency fits.
     */
    private fun currencyOf(text: String): Set<String>? {
        val marks = mutableListOf<Set<String>>()
        // Each mark read is taken out, so a shorter one inside it ("£" in "E£") isn't read again.
        var rest = text
        CURRENCY_MARKS.forEach { (mark, code) ->
            if (mark in rest) {
                marks += setOf(code)
                rest = rest.replace(mark, " ")
            }
        }
        WORD_MARK.findAll(rest).forEach { marks += setOf(WORD_MARKS.getValue(it.value.trimEnd('.'))) }
        rest = WORD_MARK.replace(rest, " ")
        CODE.findAll(rest).map { it.value }.filter { it in CURRENCY_CODES }.forEach { marks += setOf(it) }
        DOLLAR.findAll(rest).forEach { m ->
            val prefix = m.groupValues[1]
            marks += PREFIXED_DOLLARS[prefix]?.let(::setOf) ?: DOLLARS
        }
        if ("¥" in rest) marks += YEN
        if (RUPEES.containsMatchIn(rest)) marks += RUPEE_CODES
        if (KRONOR.containsMatchIn(rest)) marks += KRONA_CODES
        if (marks.isEmpty()) return emptySet()
        return marks.reduce { a, b -> a intersect b }.ifEmpty { null }
    }

    // ── Date ──

    private val YEAR_FIRST = Regex("""\b(\d{4})[./-](\d{1,2})[./-](\d{1,2})\b""")
    private val NUMERIC = Regex("""\b(\d{1,2})[./-](\d{1,2})[./-](\d{4}|\d{2})\b""")
    private const val MONTH =
        """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\b\.?"""
    private val DAY_MONTH = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?[\s-]*$MONTH[\s,-]*(\d{4}|\d{2})\b""", RegexOption.IGNORE_CASE)
    private val MONTH_DAY = Regex("""\b$MONTH\s*(\d{1,2})(?:st|nd|rd|th)?,?\s*(\d{4})\b""", RegexOption.IGNORE_CASE)

    // A line naming when the purchase was made is the one to read; a line naming a later day
    // (an expiry, a return window) is never the purchase date.
    private val PURCHASE_DATE = Regex("""\b(?:date|dated|purchased?|sale|sold|txn|transaction|invoice|bill|issued)\b""")
    private val NOT_PURCHASE_DATE = Regex(
        """\b(?:exp(?:iry|ires?|iration)?|valid|until|till|thru|through|return(?:s|ed)?|refund|exchange|best\s+(?:before|by)|use\s+by|due)\b"""
    )

    /**
     * The purchase date: the first readable date on a line that labels it, else the first
     * on any other line, skipping lines about expiry or returns. Null when that date reads
     * two ways ("03/04/2026" as March 4th or April 3rd, both past).
     */
    private fun purchaseDate(lines: List<String>, today: LocalDate): LocalDate? {
        val usable = withDateLabels(lines).filterNot { NOT_PURCHASE_DATE.containsMatchIn(it.lowercase()) }
        val (labeled, others) = usable.partition { PURCHASE_DATE.containsMatchIn(it.lowercase()) }
        return (labeled + others).firstNotNullOfOrNull { dateOn(it, today) }?.date
    }

    // Everything a date-only line may hold: its date, maybe a time.
    private val DATE_TEXT = Regex(
        listOf(YEAR_FIRST, NUMERIC, DAY_MONTH, MONTH_DAY).joinToString("|") { it.pattern } +
            """|\d{1,2}:\d{2}(?::\d{2})?(?:\s*[ap]\.?m\.?)?""",
        RegexOption.IGNORE_CASE
    )

    /**
     * [lines] with a date-only line joined to the label line above it ("Expiry" over
     * "2026-03-30"), so the date is read with what it is.
     */
    private fun withDateLabels(lines: List<String>): List<String> {
        val joined = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val next = lines.getOrNull(i + 1)
            val lower = line.lowercase()
            // A label may hold other digits ("Card expiry (ending 1234)"), just no date of its own.
            val isLabel = !DATE_TEXT.containsMatchIn(line) &&
                (PURCHASE_DATE.containsMatchIn(lower) || NOT_PURCHASE_DATE.containsMatchIn(lower))
            if (isLabel && next != null && DATE_TEXT.containsMatchIn(next) && DATE_TEXT.replace(next, " ").none(Char::isLetterOrDigit)) {
                joined += "$line $next"
                i += 2
            } else {
                joined += line
                i++
            }
        }
        return joined
    }

    /** A date found on a line: [date] is null when it reads as two different past days. */
    internal data class DateRead(val date: LocalDate?)

    /**
     * The first date on [line], left to right whatever its format, that's a real day not
     * after [today]; null when there's none.
     */
    internal fun dateOn(line: String, today: LocalDate): DateRead? {
        fun usable(date: LocalDate?) = date?.takeIf { !it.isAfter(today) && it.year >= 2000 }
        // Each date found with where it starts: the first on the line is the one read, so an
        // unclear "03/02/26" isn't passed over for a clear date printed after it.
        val found = mutableListOf<Pair<Int, DateRead?>>()
        YEAR_FIRST.findAll(line).forEach { m ->
            val (y, mo, d) = m.destructured
            found += m.range.first to usable(dateOf(y.toInt(), mo.toInt(), d.toInt()))?.let(::DateRead)
        }
        NUMERIC.findAll(line).forEach { m ->
            val (a, b, y) = m.destructured
            // Day first and month first; whichever isn't a real past day drops out.
            val readings = listOf(dateOf(year(y), b.toInt(), a.toInt()), dateOf(year(y), a.toInt(), b.toInt()))
                .mapNotNull(::usable)
                .distinct()
            found += m.range.first to if (readings.isEmpty()) null else DateRead(readings.singleOrNull())
        }
        DAY_MONTH.findAll(line).forEach { m ->
            val (d, mo, y) = m.destructured
            found += m.range.first to usable(dateOf(year(y), month(mo), d.toInt()))?.let(::DateRead)
        }
        MONTH_DAY.findAll(line).forEach { m ->
            val (mo, d, y) = m.destructured
            found += m.range.first to usable(dateOf(y.toInt(), month(mo), d.toInt()))?.let(::DateRead)
        }
        return found.sortedBy { it.first }.firstNotNullOfOrNull { it.second }
    }

    private fun year(text: String): Int = text.toInt().let { if (text.length == 2) 2000 + it else it }

    private fun month(text: String): Int =
        Month.entries.first { it.name.startsWith(text.take(3).uppercase()) }.value

    private fun dateOf(year: Int, month: Int, day: Int): LocalDate? =
        runCatching { LocalDate.of(year, month, day) }.getOrNull()

    // ── Merchant ──

    // Header lines that name the paper, the till or a contact, not the shop.
    private val NOT_MERCHANT = Regex(
        """\b(?:receipt|invoice|bill|welcome|thank|order|table|cashier|copy|tel|phone|gstin|trn|vat|total|amount|balance|paid|cash|change)\b|www|http|@"""
    )
    private const val HEADER_LINES = 3

    /**
     * The shop: among the first few lines without digits, one that matches a past merchant,
     * else the first of them.
     */
    private fun merchant(lines: List<String>, known: List<String>): String? {
        val header = lines.asSequence()
            .take(HEADER_LINES + 3)
            .filter { line -> line.none(Char::isDigit) && line.count(Char::isLetter) >= 3 }
            .filterNot { NOT_MERCHANT.containsMatchIn(it.lowercase()) }
            .take(HEADER_LINES)
            .toList()
        if (header.isEmpty()) return null
        return header.firstNotNullOfOrNull { matchMerchant(it, known) } ?: tidy(header.first())
    }

    /**
     * The past merchant [candidate] names: the same words, or one's words inside the
     * other's ("COFFEE HUT" for "Coffee Hut Downtown"), the closest in length winning.
     */
    fun matchMerchant(candidate: String, known: List<String>): String? {
        val key = normalize(candidate)
        if (key.length < 3) return null
        known.firstOrNull { normalize(it) == key }?.let { return it }
        return known
            .filter { name ->
                val other = normalize(name)
                minOf(key.length, other.length) >= 5 && (" $other ".contains(" $key ") || " $key ".contains(" $other "))
            }
            .minByOrNull { abs(normalize(it).length - key.length) }
    }

    /** Lowercase words of letters and digits: "Coffee-Hut, Ltd." → "coffeehut ltd". */
    private fun normalize(name: String): String =
        name.lowercase().filter { it.isLetterOrDigit() || it.isWhitespace() }.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

    private val WHITESPACE = Regex("""\s+""")

    /** "COFFEE HUT" → "Coffee Hut"; a line with lowercase letters is kept as printed. */
    private fun tidy(line: String): String =
        if (line.any(Char::isLowerCase)) line
        else line.lowercase().split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.titlecase() } }
}
