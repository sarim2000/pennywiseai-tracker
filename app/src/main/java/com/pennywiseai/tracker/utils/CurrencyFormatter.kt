package com.pennywiseai.tracker.utils

import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.core.NumberFormatStyle
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/**
 * Utility object for formatting currency values with multi-currency support
 */
object CurrencyFormatter {

    private val INDIAN_LOCALE = Locale.Builder().setLanguage("en").setRegion("IN").build()

    /** Western/international digit grouping (1,000,000). */
    private val INTERNATIONAL_LOCALE = Locale.US

    /** Currencies that use Indian lakh/crore grouping under [NumberFormatStyle.AUTO]. */
    private val INDIAN_NOTATION_CURRENCIES = setOf("INR", "NPR", "PKR")

    /**
     * The user's chosen number-format style. A stateless object can't read DataStore,
     * so this @Volatile field is pushed from [com.pennywiseai.tracker.PennyWiseApplication]
     * which collects the preference Flow at startup. Defaults to AUTO (currency-driven).
     */
    @Volatile
    var numberFormatStyle: NumberFormatStyle = NumberFormatStyle.AUTO

    /**
     * The locale that drives digit grouping for [currencyCode], honouring the
     * user's [numberFormatStyle]. AUTO keeps each currency's native grouping
     * (Indian for INR/NPR/PKR, international elsewhere).
     */
    private fun groupingLocale(currencyCode: String?): Locale = when (numberFormatStyle) {
        NumberFormatStyle.INDIAN -> INDIAN_LOCALE
        NumberFormatStyle.INTERNATIONAL -> INTERNATIONAL_LOCALE
        NumberFormatStyle.AUTO ->
            if (currencyCode != null && currencyCode in INDIAN_NOTATION_CURRENCIES) {
                INDIAN_LOCALE
            } else {
                CURRENCY_LOCALES[currencyCode] ?: INTERNATIONAL_LOCALE
            }
    }

    /** Whether to abbreviate large values with Indian L/Cr (vs western K/M). */
    private fun useIndianAbbreviation(currencyCode: String): Boolean = when (numberFormatStyle) {
        NumberFormatStyle.INDIAN -> true
        NumberFormatStyle.INTERNATIONAL -> false
        NumberFormatStyle.AUTO -> currencyCode in INDIAN_NOTATION_CURRENCIES
    }

    /**
     * Decimal places shown for [currencyCode]: 3 for the dinars/rials, else 2. The list lives in
     * shared's [MinorUnits] so Android and iOS always agree on it.
     */
    private fun fractionDigits(currencyCode: String?): Int = currencyCode?.let(MinorUnits::digits) ?: 2

    /**
     * [formatter], copied from a cached prototype, set to show all [digits] decimals when
     * [amount] has a fraction at that precision ("$448.60", not "$448.6") and none when it
     * is whole ("$461"). The prototypes keep the minimum at 0 so whole amounts stay bare.
     */
    private fun copyFor(prototype: NumberFormat, amount: BigDecimal, digits: Int): NumberFormat {
        val copy = prototype.clone() as NumberFormat
        val rounded = amount.setScale(digits, RoundingMode.HALF_EVEN)
        if (rounded.remainder(BigDecimal.ONE).signum() != 0) copy.minimumFractionDigits = digits
        return copy
    }

    /**
     * Decimal separator [formatCurrency] uses for [currencyCode]. The odometer
     * needs it with the text this produced: a three-decimal amount next to a
     * whole one (`12.345` → `13`) cannot be told from a thousands group.
     */
    fun decimalSeparator(currencyCode: String): Char =
        DecimalFormatSymbols.getInstance(groupingLocale(currencyCode)).decimalSeparator

    /**
     * The riyal, dirham and Omani rial signs (#1764), each with the letters shown where it can't
     * be drawn. They are new to Unicode and no shipping Android font has them yet.
     */
    internal val NEW_SIGNS = mapOf("\u20C1" to "SR", "\u20C3" to "AED", "\u20C4" to "RO")

    /** Whether the phone's own fonts draw [sign]. False off a device (unit tests). */
    private fun systemDraws(sign: String): Boolean =
        runCatching { android.graphics.Paint().hasGlyph(sign) }.getOrDefault(false)

    /** New signs drawn anywhere: by the phone's fonts, as notifications and other apps use them. */
    private val systemSigns: Set<String> = NEW_SIGNS.keys.filterTo(HashSet(), ::systemDraws)

    /**
     * The signs the theme's bundled font draws from API 29 (`CurrencySigns.SIGNS` in the design
     * system, which utils may not import; CurrencyFormatterTest keeps the two equal).
     */
    internal val FONT_SIGNS = setOf("\u20C1", "\u20C3")

    /** New signs the app's own text draws: the phone's, plus those its theme font brings. */
    private val appSigns: Set<String> = systemSigns +
        (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) FONT_SIGNS else emptySet())

    /** [sign] if it is in [drawable], else its letters. */
    internal fun signOrLetters(sign: String, drawable: Set<String>): String =
        if (sign in drawable) sign else NEW_SIGNS.getValue(sign)

    /** [text] with each new sign not in [drawable] spelled in letters. */
    internal fun plainSigns(text: String, drawable: Set<String>): String =
        NEW_SIGNS.entries.fold(text) { t, (sign, letters) -> if (sign in drawable) t else t.replace(sign, letters) }

    /**
     * [text] for a surface drawn with the phone's own fonts, not the app's: each new sign the
     * phone can't draw is spelled in letters ("⃃ 12" → "AED 12"), so it never shows as a box.
     * [formatCurrency] does this for every unmasked amount; this is for text built otherwise.
     */
    fun plainSigns(text: String): String = plainSigns(text, systemSigns)

    /**
     * Currency symbol mapping for display
     */
    private val CURRENCY_SYMBOLS = mapOf(
        "INR" to "₹",
        "PKR" to "Rs",
        "USD" to "$",
        "EUR" to "€",
        "GBP" to "£",
        "AED" to signOrLetters("\u20C3", appSigns),
        "SGD" to "S$",
        "CAD" to "C$",
        "MXN" to "MX$",
        "AUD" to "A$",
        "JPY" to "¥",
        "CNY" to "¥",
        "IRR" to "﷼",
        "NPR" to "₨",
        "ETB" to "ብር",
        "THB" to "฿",
        "MYR" to "RM",
        "KWD" to "KD",
        "KRW" to "₩",
        "IDR" to "Rp",
        "NGN" to "₦",
        "TZS" to "TSh",
        "BRL" to "R$",
        "EGP" to "E£",
        "JOD" to "JD",
        "BHD" to "BD",
        "OMR" to signOrLetters("\u20C4", appSigns),
        "LKR" to "රු",
        "BDT" to "৳",
        "CZK" to "Kč",
        "RUB" to "₽",
        "TRY" to "₺",
        "MZN" to "MT",
        "KES" to "KSh",
        "SAR" to signOrLetters("\u20C1", appSigns),
        "BYN" to "Br",
        "COP" to "COL$",
        // South American pesos (#654) — prefixed like MX$/COL$ so a peso figure
        // can never be misread as USD in a mixed-currency list.
        "ARS" to "AR$",
        "CLP" to "CL$",
        "UYU" to "\$U"
    )

    /**
     * Locale mapping for different currencies
     */
    private val CURRENCY_LOCALES = mapOf(
        "INR" to INDIAN_LOCALE,
        "USD" to Locale.US,
        "EUR" to Locale.GERMANY,
        "GBP" to Locale.UK,
        "AED" to Locale.Builder().setLanguage("en").setRegion("AE").build(),
        "SGD" to Locale.Builder().setLanguage("en").setRegion("SG").build(),
        "CAD" to Locale.CANADA,
        "MXN" to Locale.Builder().setLanguage("es").setRegion("MX").build(),
        "AUD" to Locale.Builder().setLanguage("en").setRegion("AU").build(),
        "JPY" to Locale.JAPAN,
        "CNY" to Locale.CHINA,
        "PKR" to Locale.Builder().setLanguage("en").setRegion("PK").build(),
        "IRR" to Locale.Builder().setLanguage("fa").setRegion("IR").build(),
        "NPR" to Locale.Builder().setLanguage("ne").setRegion("NP").build(),
        "ETB" to Locale.Builder().setLanguage("am").setRegion("ET").build(),
        "THB" to Locale.Builder().setLanguage("th").setRegion("TH").build(),
        "MYR" to Locale.Builder().setLanguage("ms").setRegion("MY").build(),
        "KWD" to Locale.Builder().setLanguage("en").setRegion("KW").build(),
        "KRW" to Locale.KOREA,
        "IDR" to Locale.Builder().setLanguage("id").setRegion("ID").build(),
        "NGN" to Locale.Builder().setLanguage("en").setRegion("NG").build(),
        "TZS" to Locale.Builder().setLanguage("en").setRegion("TZ").build(),
        "BRL" to Locale.Builder().setLanguage("pt").setRegion("BR").build(),
        "EGP" to Locale.Builder().setLanguage("en").setRegion("EG").build(),
        "JOD" to Locale.Builder().setLanguage("en").setRegion("JO").build(),
        "BHD" to Locale.Builder().setLanguage("en").setRegion("BH").build(),
        "OMR" to Locale.Builder().setLanguage("en").setRegion("OM").build(),
        "LKR" to Locale.Builder().setLanguage("en").setRegion("LK").build(),
        "ARS" to Locale.Builder().setLanguage("es").setRegion("AR").build(),
        "CLP" to Locale.Builder().setLanguage("es").setRegion("CL").build(),
        "UYU" to Locale.Builder().setLanguage("es").setRegion("UY").build()
    )

    /**
     * Currencies whose ISO code is valid (so `Currency.getInstance()` succeeds and
     * the try/catch fallback below never triggers), but whose *locale-derived*
     * symbol collides with another currency's — e.g. `en-LK` can format LKR with a
     * plain "Rs", identical to PKR's symbol, making mixed rupee amounts (as in
     * [formatByCurrency]) indistinguishable. These bypass `NumberFormat`'s
     * currency-instance symbol entirely and always render the explicit
     * [CURRENCY_SYMBOLS] value instead.
     */
    private val EXPLICIT_SYMBOL_CURRENCIES = setOf("PKR", "LKR")

    /**
     * Formats a BigDecimal amount as currency with the specified currency code.
     *
     * Returns [AmountPrivacy.MASK] while the user has amounts hidden. That's right
     * for anything drawn on screen. Anything else must pass [maskIfHidden] = false,
     * or it silently writes "••••" for users who hide amounts:
     * - notifications (their lock-screen privacy is handled separately)
     * - AI prompts and stored chat messages
     * - text saved to the database (e.g. a balance adjustment's description)
     * - exports, backups, webhook payloads and shared text or images
     * - logs
     * - widgets, which apply their own rule
     *
     * Those also leave the app's font behind (or the phone), so unmasked text spells a new
     * sign the phone can't draw in letters ([plainSigns]). [appFont] = true keeps the signs
     * for text still drawn with the app's font (a widget draws its amounts itself).
     */
    fun formatCurrency(
        amount: BigDecimal,
        currencyCode: String,
        maskIfHidden: Boolean = true,
        appFont: Boolean = maskIfHidden
    ): String =
        if (maskIfHidden && AmountPrivacy.hidden) AmountPrivacy.MASK
        else ltr(formatCurrencyRaw(amount, currencyCode)).let { if (appFont) it else plainSigns(it) }

    /**
     * [formatted] with a leading [signPrefix] ("-" / "+") that stays on the left in
     * an RTL (Arabic) UI. Plain `"-" + amount` renders as "JD5-" there, because a
     * sign at the start of an RTL paragraph takes the paragraph's direction.
     */
    fun signed(signPrefix: String, formatted: String): String = ltr("$signPrefix$formatted")

    /** RTL app languages we ship (or may ship) translations for. */
    private val RTL_LANGUAGES = setOf("ar", "fa", "he", "iw", "ur")

    /**
     * Wraps the amount in a left-to-right isolate (LRI…PDI) under an RTL locale so
     * a Latin-script amount ("-JD5", "₹1,200") reads left to right inside RTL text.
     * An isolate, unlike a bare LRM, doesn't set the surrounding paragraph's
     * direction, so "%1$s من %2$s" still reads right to left. No-op otherwise,
     * so English output (and every exact-string test) is unchanged.
     */
    private fun ltr(s: String): String =
        if (Locale.getDefault().language in RTL_LANGUAGES) "\u2066$s\u2069" else s

    private fun formatCurrencyRaw(amount: BigDecimal, currencyCode: String): String {
        if (currencyCode in EXPLICIT_SYMBOL_CURRENCIES) {
            return "${CURRENCY_SYMBOLS[currencyCode]}${formatAmount(amount, currencyCode)}"
        }
        return try {
            val key = groupingLocale(currencyCode) to currencyCode
            val prototype = currencyFormats[key]
                ?: buildCurrencyFormat(key.first, currencyCode)?.also { currencyFormats[key] = it }
                // If currency not supported, use symbol mapping
                ?: return "${CURRENCY_SYMBOLS[currencyCode] ?: currencyCode}${formatAmount(amount, currencyCode)}"
            // NumberFormat isn't thread-safe: format with a copy, never the cached one.
            copyFor(prototype, amount, fractionDigits(currencyCode)).format(amount)
        } catch (e: Exception) {
            // Fallback to symbol + amount
            val symbol = CURRENCY_SYMBOLS[currencyCode] ?: currencyCode
            "$symbol${formatAmount(amount, currencyCode)}"
        }
    }

    // Built once per locale and currency: a list formats every row, and building a
    // NumberFormat reads locale data each time. Copying a built one is far cheaper.
    // ponytail: unbounded, keyed by grouping locales (a handful) times currencies used.
    private val currencyFormats = java.util.concurrent.ConcurrentHashMap<Pair<Locale, String>, NumberFormat>()
    private val numberFormats = java.util.concurrent.ConcurrentHashMap<Pair<Locale, Int>, NumberFormat>()

    /** Null when the platform doesn't know [currencyCode]. */
    private fun buildCurrencyFormat(locale: Locale, currencyCode: String): NumberFormat? {
        val formatter = NumberFormat.getCurrencyInstance(locale)
        formatter.currency = try {
            Currency.getInstance(currencyCode)
        } catch (e: Exception) {
            return null
        }

        // Prefer our own symbol over the platform's so a formatted amount
        // matches the picker / getCurrencySymbol (e.g. LKR renders as "Rs",
        // SGD as "S$" instead of a bare "$"), while keeping the platform's
        // locale-driven grouping and decimals.
        (formatter as? java.text.DecimalFormat)?.let { df ->
            CURRENCY_SYMBOLS[currencyCode]?.let { customSymbol ->
                val dfs = df.decimalFormatSymbols
                dfs.currencySymbol = customSymbol
                df.decimalFormatSymbols = dfs
            }
        }

        // Whole amounts show no decimals; copyFor shows them all when there's a fraction
        formatter.minimumFractionDigits = 0
        formatter.maximumFractionDigits = fractionDigits(currencyCode)
        return formatter
    }

    /**
     * Formats a Double amount as currency with the specified currency code
     */
    fun formatCurrency(amount: Double, currencyCode: String, maskIfHidden: Boolean = true): String {
        return formatCurrency(amount.toBigDecimal(), currencyCode, maskIfHidden)
    }

    /**
     * Defaults the currency to INR, which silently mislabels every non-INR
     * amount (the "₹600 for a $600 group" bug). Always pass the amount's own
     * currency. For a total over a possibly-mixed list, bucket with
     * [com.pennywiseai.tracker.utils.sumByCurrency] and render with
     * [formatByCurrency] instead of summing into one figure.
     */
    @Deprecated(
        message = "Money must carry its currency — pass formatCurrency(amount, currencyCode). " +
            "For totals over mixed currencies, use sumByCurrency(...) + formatByCurrency(...).",
        replaceWith = ReplaceWith("formatCurrency(amount, currencyCode)"),
        level = DeprecationLevel.ERROR
    )
    fun formatCurrency(amount: BigDecimal): String {
        return formatCurrency(amount, "INR")
    }

    /**
     * Defaults the currency to INR — see the [BigDecimal] overload above. Always
     * pass the amount's own currency.
     */
    @Deprecated(
        message = "Money must carry its currency — pass formatCurrency(amount, currencyCode).",
        replaceWith = ReplaceWith("formatCurrency(amount, currencyCode)"),
        level = DeprecationLevel.ERROR
    )
    fun formatCurrency(amount: Double): String {
        return formatCurrency(amount.toBigDecimal(), "INR")
    }

    /**
     * Formats a set of per-currency totals. We never sum across currencies (that
     * would be meaningless), so a single-currency total renders as one figure
     * (e.g. "$600") while a mixed set renders each currency's total joined by
     * " · " (e.g. "$600 · ₹500"). Zero/empty totals fall back to a single zero
     * in the input's own currency when known, else [fallbackCurrency].
     *
     * [signPrefix] (e.g. "-" or "+") expresses the sign for the whole figure, so
     * the magnitude is rendered absolute — a net-negative sub-total (refunds >
     * charges in one currency) renders "-€200", never "--€200".
     *
     * [keepSign] instead gives each currency its own sign, for balances that can
     * go either way: an overdrawn "-$100 · ₹500" must not read as $100 held.
     */
    fun formatByCurrency(
        totalsByCurrency: Map<String, Money>,
        signPrefix: String = "",
        fallbackCurrency: String = "INR",
        maskIfHidden: Boolean = true,
        keepSign: Boolean = false
    ): String {
        // One mask, not one per currency: "•••• · ••••" would still say how many there are.
        if (maskIfHidden && AmountPrivacy.hidden) return AmountPrivacy.MASK
        val nonZero = totalsByCurrency.values.filter { it.amount.signum() != 0 }
        if (nonZero.isEmpty()) {
            // Keep the symbol right for an all-cancelling single-currency set
            // (e.g. a $300 charge + $300 refund) instead of defaulting to ₹0.
            val currency = totalsByCurrency.keys.firstOrNull() ?: fallbackCurrency
            return Money.zero(currency).format(signPrefix, maskIfHidden = false, appFont = maskIfHidden)
        }
        return nonZero
            .sortedByDescending { it.amount.abs() }
            .joinToString(" · ") {
                val prefix = if (keepSign && it.amount.signum() < 0) "-" else signPrefix
                Money(it.amount.abs(), it.currency).format(prefix, maskIfHidden = false, appFont = maskIfHidden)
            }
    }

    /**
     * [text] with every number in it masked, along with a currency symbol or code
     * beside it ("$1,200", "JD 4", "1,200 JOD", "coffee 120"), while amounts are
     * hidden. For free text that already has amounts baked in (chat messages,
     * descriptions, the original SMS), which is stored unmasked. Free text can't tell
     * an amount from any other number, so all of them go: a hidden screen showing
     * "Nov ••••" beats one showing "got 50000 salary".
     */
    fun maskAmountsIn(text: String): String =
        if (AmountPrivacy.hidden) numberInText.replace(text, AmountPrivacy.MASK) else text

    private val numberInText: Regex by lazy {
        val currency = (CURRENCY_SYMBOLS.keys + CURRENCY_SYMBOLS.values + NEW_SIGNS.keys + NEW_SIGNS.values)
            .distinct().sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        // Any script's digits; ends on a digit, so a full stop after it stays.
        val number = """\p{Nd}(?:[\p{Nd},.\u066B\u066C]*\p{Nd})?"""
        Regex("""\u2066?(?:(?<!\p{L})(?:$currency)\s?)?-?$number(?:\s?(?:$currency)(?!\p{L}))?\u2069?""")
    }

    /**
     * Formats just the numeric amount without currency symbol
     */
    private fun formatAmount(amount: BigDecimal, currencyCode: String? = null): String {
        val decimals = fractionDigits(currencyCode)
        val prototype = numberFormats.getOrPut(groupingLocale(currencyCode) to decimals) {
            NumberFormat.getNumberInstance(groupingLocale(currencyCode)).apply {
                minimumFractionDigits = 0
                maximumFractionDigits = decimals
            }
        }
        return copyFor(prototype, amount, decimals).format(amount)
    }

    /**
     * Gets the currency symbol for a given currency code
     */
    fun getCurrencySymbol(currencyCode: String): String {
        return CURRENCY_SYMBOLS[currencyCode] ?: currencyCode
    }

    /**
     * Returns all supported currency codes
     */
    fun getSupportedCurrencies(): List<String> = CURRENCY_SYMBOLS.keys.toList()

    /**
     * Formats large currency values in abbreviated form for chart axes.
     * Uses Indian notation (L/Cr) or Western notation (K/M) per the user's
     * [numberFormatStyle] (AUTO = L/Cr for INR/NPR/PKR, K/M otherwise).
     */
    fun formatAbbreviated(value: Double, currencyCode: String): String {
        if (AmountPrivacy.hidden) return AmountPrivacy.MASK
        val symbol = getCurrencySymbol(currencyCode)
        val absValue = kotlin.math.abs(value)
        val useIndianNotation = useIndianAbbreviation(currencyCode)
        return when {
            useIndianNotation && absValue >= 1_00_00_000 ->
                "${symbol}${String.format(Locale.US, "%.1f", absValue / 1_00_00_000)}Cr"
            useIndianNotation && absValue >= 1_00_000 ->
                "${symbol}${String.format(Locale.US, "%.1f", absValue / 1_00_000)}L"
            absValue >= 10_000_000 ->
                "${symbol}${String.format(Locale.US, "%.1f", absValue / 1_000_000)}M"
            absValue >= 1_000 ->
                "${symbol}${String.format(Locale.US, "%.1f", absValue / 1_000)}K"
            absValue > 0 -> "${symbol}${kotlin.math.round(absValue).toLong()}"
            else -> "${symbol}0"
        }
    }

    /**
     * Resolves the effective currency for an account. Manual accounts store the
     * currency the user chose — trust it. SMS-tracked accounts keep a stored currency
     * one of the bank's markets uses (its parser's getAccountCurrencies: an Arab Bank
     * account in Jordan is JOD), and otherwise fall back to the bank parser's currency
     * (their stored value may be the INR default even for a non-INR bank, or a foreign
     * spend's). With no parser for the bank, the stored value is all we know: a USD
     * account must not become INR. Shared by Account Detail, onboarding, and Settings
     * so the rule stays consistent everywhere. A currency the user picked ([currencyChosen])
     * is trusted too: a hand-made card's newest row is a TRANSACTION row once it has one.
     */
    fun resolveAccountCurrency(
        sourceType: String?,
        storedCurrency: String,
        bankName: String?,
        currencyChosen: Boolean
    ): String {
        return if (sourceType == "MANUAL" || currencyChosen) {
            storedCurrency
        } else {
            val parser = bankName?.let { BankParserFactory.getParserByName(it) } ?: return storedCurrency
            // A currency one of the bank's markets uses is the account's own (an Arab Bank account
            // in Jordan is JOD); anything else is the INR default or a foreign spend's.
            if (storedCurrency in parser.getAccountCurrencies()) storedCurrency else parser.getCurrency()
        }
    }

    /**
     * Gets the base currency for a bank using the BankParserFactory
     * Returns INR as default for unknown banks
     */
    fun getBankBaseCurrency(bankName: String?): String {
        if (bankName == null) return "INR"

        // Try to find a parser that can handle this bank name
        val parser = BankParserFactory.getParserByName(bankName)
        return parser?.getCurrency() ?: "INR"
    }
}
