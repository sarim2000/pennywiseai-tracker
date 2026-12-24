package com.pennywiseai.tracker.utils

import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pennywiseai.tracker.core.DateFormatStyle
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Locale-aware date formatting for anything the user reads. */
object AppDates {

    /**
     * The user's date format, pushed from preferences by PennyWiseApplication. Snapshot state
     * so screens already on show (Settings itself, Home on cold start) recompose when it lands.
     */
    var dateFormatStyle: DateFormatStyle by mutableStateOf(DateFormatStyle.AUTO)

    /** The phone's 24-hour clock setting, pushed by PennyWiseApplication and MainActivity.onResume. */
    var use24Hour: Boolean by mutableStateOf(false)

    /** A time alone ("3:45 PM", or "15:45" on a 24-hour phone). */
    fun timeFormatter(base: Locale = Locale.getDefault()): DateTimeFormatter = pattern(timePattern(), base)

    /**
     * The locale to format dates in: the app language, except that Arabic always uses
     * يناير، فبراير… ديسمبر. Android's locale data gives ar-JO/LB/SY/IQ/PS the Levantine
     * names (كانون الثاني، تشرين الأول…) and the Maghreb its own (جانفي، ماي…), but most
     * Arabic speakers read the first set everywhere, so the region is dropped for dates.
     */
    fun locale(base: Locale = Locale.getDefault()): Locale =
        if (base.language == "ar" && base.country.isNotEmpty()) Locale.Builder().setLocale(base).setRegion("").build()
        else base

    /**
     * [DateTimeFormatter.ofPattern] in [locale]. Cached per pattern and locale, so it still
     * follows app-language changes; rows call this on every composition, and a fresh formatter
     * each time also missed every `remember` keyed on it (formatters compare by identity).
     */
    fun pattern(pattern: String, base: Locale = Locale.getDefault()): DateTimeFormatter {
        val locale = locale(base)
        // ponytail: unbounded, but keyed by patterns in code times app languages: a few dozen.
        return formatters.getOrPut(pattern to locale) { DateTimeFormatter.ofPattern(pattern, locale) }
    }

    private val formatters = java.util.concurrent.ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()
    private val bestPatterns = java.util.concurrent.ConcurrentHashMap<Pair<Locale, String>, String>()

    /** A date with its year ("31 Oct 2026") in the user's [DateFormatStyle]. */
    fun dateFormatter(base: Locale = Locale.getDefault(), style: DateFormatStyle = dateFormatStyle): DateTimeFormatter =
        pattern(fullPattern(base, style), base)

    /** Day and month ("31 Oct") in the user's [DateFormatStyle]. */
    fun dayMonthFormatter(base: Locale = Locale.getDefault(), style: DateFormatStyle = dateFormatStyle): DateTimeFormatter =
        pattern(shortPattern(base, style), base)

    /** [date] as day and month, with its year when that isn't [today]'s ("31 Oct", or "31 Oct 2027"). */
    fun dayMonth(date: LocalDate, today: LocalDate = LocalDate.now()): String =
        date.format(if (date.year == today.year) dayMonthFormatter() else dateFormatter())

    /** [dateFormatter] then the time ("31 Oct 2026 · 3:45 PM"), optionally led by the weekday. */
    fun dateTimeFormatter(weekday: Boolean = false, base: Locale = Locale.getDefault()): DateTimeFormatter =
        pattern((if (weekday) "EEE, " else "") + fullPattern(base, dateFormatStyle) + " · " + timePattern(), base)

    /** [dayMonthFormatter] then the time ("31 Oct · 3:45 PM"). */
    fun dayMonthTimeFormatter(base: Locale = Locale.getDefault()): DateTimeFormatter =
        pattern(shortPattern(base, dateFormatStyle) + " · " + timePattern(), base)

    private fun timePattern() = if (use24Hour) "H:mm" else "h:mm a"

    private fun fullPattern(base: Locale, style: DateFormatStyle) = style.full ?: bestPattern(base, "yMMMd", "d MMM yyyy")
    private fun shortPattern(base: Locale, style: DateFormatStyle) = style.short ?: bestPattern(base, "MMMd", "d MMM")

    // Android picks the language's own day/month order; null off-device (unit tests).
    private fun bestPattern(base: Locale, skeleton: String, fallback: String): String =
        bestPatterns.getOrPut(locale(base) to skeleton) { DateFormat.getBestDateTimePattern(locale(base), skeleton) ?: fallback }
}
