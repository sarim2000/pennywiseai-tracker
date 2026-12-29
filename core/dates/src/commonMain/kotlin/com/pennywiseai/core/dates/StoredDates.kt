package com.pennywiseai.core.dates

/**
 * Dates as the Android database and backups store them (docs/stored-formats.md): what
 * java.time's `ISO_LOCAL_DATE` and `ISO_LOCAL_DATE_TIME` write, and every form the app's
 * `Converters` read. The golden table in :core:decimal's tests pins both on each platform.
 *
 * Reading is by hand, because java.time accepts things other parsers don't (a lower-case `t`,
 * a bare `.` fraction, `24:00:00` as the next midnight, `02-30` clamped to the month's last
 * day), and any of them may be in someone's stored data.
 */
object StoredDates {
    /** `ISO_LOCAL_DATE`: `2026-11-01`. */
    fun write(date: LocalDate): String = buildString { appendDate(date) }

    /** `ISO_LOCAL_DATE_TIME`: always seconds, and only the fraction digits it needs. */
    fun write(dateTime: LocalDateTime): String = buildString {
        appendDate(dateTime.toLocalDate())
        append('T')
        appendTwo(dateTime.getHour())
        append(':')
        appendTwo(dateTime.getMinute())
        append(':')
        appendTwo(dateTime.getSecond())
        val nano = dateTime.getNano()
        if (nano != 0) append('.').append(nano.toString().padStart(9, '0').trimEnd('0'))
    }

    /** A database date-time: the ISO form, or `yyyy-MM-dd HH:mm:ss`. Throws for anything else. */
    fun readDateTime(text: String): LocalDateTime = parseStoredDateTime(text) ?: try {
        parseIsoDateTime(text)
    } catch (e: IllegalArgumentException) {
        parseSpaced(text)
    }

    /** A database date, or null for `0000-00-00`, a blank or anything that isn't one. */
    fun readDateOrNull(text: String): LocalDate? {
        if (text == "0000-00-00" || text.isBlank()) return null
        return try {
            parseIsoDate(text)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** `LocalDate.parse(text, ISO_LOCAL_DATE)`: STRICT. */
    fun parseIsoDate(text: String): LocalDate {
        val cursor = Cursor(text)
        val date = cursor.isoDate()
        cursor.end()
        return date
    }

    /** `LocalDateTime.parse(text, ISO_LOCAL_DATE_TIME)`: STRICT, `T` in either case, seconds and fraction optional. */
    fun parseIsoDateTime(text: String): LocalDateTime {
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
        return cursor.valid { localDateTimeOf(date, hour, minute, second, nano) }
    }

    /**
     * `LocalDateTime.parse(text, ofPattern("yyyy-MM-dd HH:mm:ss"))`: strict parsing, SMART
     * resolving. `yyyy` is year-of-era, so 1 to 999,999,999; a day past the month's end is
     * clamped to it; `24:00:00` is midnight the next day.
     */
    private fun parseSpaced(text: String): LocalDateTime {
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
        val date = cursor.valid { localDateOf(y, month, clamped) }
        if (hour == 24 && minute == 0 && second == 0) return cursor.valid { localDateTimeOf(date.plusDays(1), 0, 0) }
        if (hour !in 0..23 || second !in 0..59) cursor.fail()
        return localDateTimeOf(date, hour, minute, second)
    }

    private fun StringBuilder.appendDate(date: LocalDate) {
        val year = date.getYear()
        if (year < 0) append('-') else if (year > 9999) append('+')
        append(kotlin.math.abs(year).toString().padStart(4, '0'))
        append('-')
        appendTwo(date.getMonthValue())
        append('-')
        appendTwo(date.getDayOfMonth())
    }

    private fun StringBuilder.appendTwo(value: Int) {
        if (value < 10) append('0')
        append(value)
    }

    private val POWERS_OF_TEN = IntArray(10) { var p = 1; repeat(it) { p *= 10 }; p }

    private class Cursor(val text: String) {
        var pos = 0

        fun fail(): Nothing = throw IllegalArgumentException("Text '$text' could not be parsed at index $pos")

        fun <T> valid(block: () -> T): T = try {
            block()
        } catch (e: RuntimeException) {
            fail() // DateTimeException on the JVM, IllegalArgumentException on iOS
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
            return valid { localDateOf(year.toInt(), month, day) }
        }
    }
}

/**
 * The stored shapes, read without the general parsers: Room reads three date-times per
 * transaction row. Null for any other shape or an out-of-range field.
 */
private fun parseStoredDateTime(text: String): LocalDateTime? {
    val length = text.length
    if (length < 16 || text[4] != '-' || text[7] != '-' || text[13] != ':') return null
    val spaced = when (text[10]) {
        'T' -> false
        ' ' -> true
        else -> return null
    }
    val year = digits(text, 0, 4)
    val month = digits(text, 5, 2)
    val day = digits(text, 8, 2)
    val hour = digits(text, 11, 2)
    val minute = digits(text, 14, 2)
    if (year < 0 || month < 0 || day < 0 || hour < 0 || minute < 0) return null
    // The spaced pattern's yyyy is year-of-era, which has no year 0.
    if (spaced && year == 0) return null
    var second = 0
    var nano = 0
    if (length == 16) {
        // The spaced pattern requires seconds.
        if (spaced) return null
    } else {
        if (length < 19 || text[16] != ':') return null
        second = digits(text, 17, 2)
        if (second < 0) return null
        if (length > 19) {
            // A fraction of 1 to 9 digits, only in the ISO form.
            if (spaced || text[19] != '.' || length == 20 || length > 29) return null
            val fraction = digits(text, 20, length - 20)
            if (fraction < 0) return null
            nano = fraction * NANOS_PER_UNIT[29 - length]
        }
    }
    return try {
        localDateTimeOf(localDateOf(year, month, day), hour, minute, second, nano)
    } catch (e: RuntimeException) {
        null
    }
}

private val NANOS_PER_UNIT = IntArray(9) { var p = 1; repeat(it) { p *= 10 }; p }

/** The [count] ASCII digits at [start] as a number, or -1 if any isn't a digit. */
private fun digits(text: String, start: Int, count: Int): Int {
    var value = 0
    for (i in start until start + count) {
        val digit = text[i] - '0'
        if (digit !in 0..9) return -1
        value = value * 10 + digit
    }
    return value
}
