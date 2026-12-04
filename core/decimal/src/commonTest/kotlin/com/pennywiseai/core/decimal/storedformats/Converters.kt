package com.pennywiseai.core.decimal.storedformats

import com.pennywiseai.core.decimal.Decimal
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.format

/**
 * Spike S2: the amount and date converters of app/.../data/database/converter/Converters.kt,
 * copied with `java.math.BigDecimal` → [Decimal] and `java.time` → kotlinx-datetime and
 * otherwise unchanged. The Room annotations, the enum converters (`name` / `valueOf`, already
 * common Kotlin) and the log line are left out. StoredFormatsGoldenTest checks these produce
 * the app's bytes on every target.
 */
class Converters {
    fun fromBigDecimal(value: Decimal?): String? {
        return value?.toString()
    }

    fun toBigDecimal(value: String?): Decimal? {
        return value?.let { Decimal(it) }
    }

    fun fromLocalDateTime(value: LocalDateTime?): String? {
        return value?.format(JavaTimeText.ISO_LOCAL_DATE_TIME)
    }

    fun toLocalDateTime(value: String?): LocalDateTime? {
        return value?.let { dateStr ->
            parseStoredDateTime(dateStr) ?: try {
                // Try ISO format first (with 'T')
                JavaTimeText.parseIsoLocalDateTime(dateStr)
            } catch (e: Exception) {
                // Fall back to space format
                JavaTimeText.parseSpaced(dateStr)
            }
        }
    }

    fun fromLocalDate(value: LocalDate?): String? {
        return value?.format(JavaTimeText.ISO_LOCAL_DATE)
    }

    fun toLocalDate(value: String?): LocalDate? {
        return value?.let { dateString ->
            // Handle invalid dates
            if (dateString == "0000-00-00" || dateString.isBlank()) {
                return null
            }
            try {
                JavaTimeText.parseIsoLocalDate(dateString)
            } catch (e: Exception) {
                null
            }
        }
    }
}

/** Converters.kt's fast path for the stored shapes, unchanged but for the constructor. */
internal fun parseStoredDateTime(text: String): LocalDateTime? {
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
            nano = fraction * POWERS_OF_TEN[29 - length]
        }
    }
    return try {
        LocalDateTime(LocalDate(year, month, day), LocalTime(hour, minute, second, nano))
    } catch (e: IllegalArgumentException) {
        null
    }
}

private val POWERS_OF_TEN = IntArray(9) { var p = 1; repeat(it) { p *= 10 }; p }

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
