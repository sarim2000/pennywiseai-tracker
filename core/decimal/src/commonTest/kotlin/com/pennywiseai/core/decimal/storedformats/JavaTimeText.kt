package com.pennywiseai.core.decimal.storedformats

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.format.DateTimeFormat
import kotlinx.datetime.format.char
import kotlinx.datetime.format.optional
import kotlinx.datetime.plus

/**
 * The three java.time formatters Android's Converters and backup serializers use, on
 * kotlinx-datetime: `ISO_LOCAL_DATE`, `ISO_LOCAL_DATE_TIME` (always writes seconds, and only
 * the fraction digits it needs) and the `ofPattern("yyyy-MM-dd HH:mm:ss")` fallback reader.
 *
 * Writing uses kotlinx's format builder. Reading is by hand, because java.time's strict ISO
 * parse and the pattern's SMART resolver accept things kotlinx's parsers don't (a lower-case
 * `t`, a bare `.` fraction, `24:00:00` as the next midnight, `02-30` clamped to the month's
 * last day), and every one of them is in someone's stored data or not, so all must match.
 */
object JavaTimeText {
    val ISO_LOCAL_DATE: DateTimeFormat<LocalDate> = LocalDate.Format {
        year()
        char('-')
        monthNumber()
        char('-')
        day()
    }

    val ISO_LOCAL_DATE_TIME: DateTimeFormat<LocalDateTime> = LocalDateTime.Format {
        date(ISO_LOCAL_DATE)
        char('T')
        hour()
        char(':')
        minute()
        char(':')
        second()
        optional {
            char('.')
            secondFraction(1, 9)
        }
    }

    /** `LocalDate.parse(text, ISO_LOCAL_DATE)`: STRICT. */
    fun parseIsoLocalDate(text: String): LocalDate {
        val cursor = Cursor(text)
        val date = cursor.isoDate()
        cursor.end()
        return date
    }

    /** `LocalDateTime.parse(text, ISO_LOCAL_DATE_TIME)`: STRICT, `T` in either case, seconds and fraction optional. */
    fun parseIsoLocalDateTime(text: String): LocalDateTime {
        val cursor = Cursor(text)
        val date = cursor.isoDate()
        cursor.literal('T', ignoreCase = true)
        val hour = cursor.twoDigits()
        cursor.literal(':')
        val minute = cursor.twoDigits()
        var second = 0
        var nano = 0
        // optionalStart ':' ss optionalStart fraction(0..9 digits, with the point): a part that
        // doesn't fit is left unread, and then fails as trailing text.
        if (cursor.peek(':') && cursor.digitsAt(cursor.pos + 1, 2)) {
            cursor.pos++
            second = cursor.twoDigits()
            if (cursor.peek('.')) {
                cursor.pos++
                val start = cursor.pos
                while (cursor.pos - start < 9 && cursor.digitsAt(cursor.pos, 1)) cursor.pos++
                val digits = cursor.pos - start
                if (digits > 0) nano = text.substring(start, cursor.pos).toInt() * POWERS_OF_TEN[9 - digits]
            }
        }
        cursor.end()
        return cursor.valid { LocalDateTime(date, LocalTime(hour, minute, second, nano)) }
    }

    /**
     * `LocalDateTime.parse(text, ofPattern("yyyy-MM-dd HH:mm:ss"))`: strict parsing, SMART
     * resolving. `yyyy` is year-of-era, so 1 to 999,999,999; a day past the month's end is
     * clamped to it; `24:00:00` is midnight the next day.
     */
    fun parseSpaced(text: String): LocalDateTime {
        val cursor = Cursor(text)
        val year = cursor.year(maxWidth = 19)
        cursor.literal('-')
        val month = cursor.twoDigits()
        cursor.literal('-')
        val day = cursor.twoDigits()
        cursor.literal(' ')
        val hour = cursor.twoDigits()
        cursor.literal(':')
        val minute = cursor.twoDigits()
        cursor.literal(':')
        val second = cursor.twoDigits()
        cursor.end()
        if (year !in 1L..999_999_999L || month !in 1..12 || day !in 1..31 || minute !in 0..59) cursor.fail()
        val y = year.toInt()
        val clamped = when (month) {
            4, 6, 9, 11 -> minOf(day, 30)
            2 -> minOf(day, if (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)) 29 else 28)
            else -> day
        }
        val date = cursor.valid { LocalDate(y, month, clamped) }
        if (hour == 24 && minute == 0 && second == 0) return cursor.valid { LocalDateTime(date.plus(1, DateTimeUnit.DAY), LocalTime(0, 0)) }
        if (hour !in 0..23 || second !in 0..59) cursor.fail()
        return LocalDateTime(date, LocalTime(hour, minute, second))
    }

    private val POWERS_OF_TEN = IntArray(10) { var p = 1; repeat(it) { p *= 10 }; p }

    private class Cursor(val text: String) {
        var pos = 0

        fun fail(): Nothing = throw IllegalArgumentException("Text '$text' could not be parsed at index $pos")

        fun <T> valid(block: () -> T): T = try {
            block()
        } catch (e: IllegalArgumentException) {
            fail()
        }

        fun peek(c: Char) = pos < text.length && text[pos] == c

        fun digitsAt(at: Int, count: Int) = at + count <= text.length && (at until at + count).all { text[it] in '0'..'9' }

        fun literal(c: Char, ignoreCase: Boolean = false) {
            if (pos >= text.length || !text[pos].equals(c, ignoreCase)) fail()
            pos++
        }

        fun twoDigits(): Int {
            if (!digitsAt(pos, 2)) fail()
            pos += 2
            return (text[pos - 2] - '0') * 10 + (text[pos - 1] - '0')
        }

        fun end() {
            if (pos != text.length) fail()
        }

        /**
         * `appendValue(field, 4, maxWidth, EXCEEDS_PAD)` parsed strictly: four digits bare, more
         * only after a `+`, any count after a `-` (but not -0000). ASCII digits only.
         */
        fun year(maxWidth: Int): Long {
            val positive = peek('+')
            val negative = peek('-')
            if (positive || negative) pos++
            val start = pos
            while (pos - start < maxWidth && digitsAt(pos, 1)) pos++
            val count = pos - start
            if (count < 4 || count > 18) fail()
            val value = text.substring(start, pos).toLong()
            if (negative && value == 0L) fail()
            if (positive && count <= 4) fail()
            if (!positive && !negative && count > 4) fail()
            return if (negative) -value else value
        }

        /** ISO_LOCAL_DATE's fields, resolved STRICT (YEAR is ±999,999,999). */
        fun isoDate(): LocalDate {
            val year = year(maxWidth = 10)
            literal('-')
            val month = twoDigits()
            literal('-')
            val day = twoDigits()
            if (year !in -999_999_999L..999_999_999L) fail()
            return valid { LocalDate(year.toInt(), month, day) }
        }
    }
}
