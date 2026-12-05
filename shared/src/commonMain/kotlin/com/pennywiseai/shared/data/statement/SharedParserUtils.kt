package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

private val statementZone = TimeZone.of("+05:30")

/** Invert the same fixed IST offset used to construct these statements' ledger timestamps. */
internal fun statementRuleTime(epochMillis: Long, hasClock: Boolean): String? =
    RuleCalendarTime.fromEpoch(epochMillis, statementZone, hasClock)?.encode()

internal fun amountToMinor(amount: String): Long? {
    val normalized = amount.replace(",", "").trim()
    if (!INR_DECIMAL.matches(normalized)) return null
    return MinorUnits.fromPlain(normalized, "INR")
}

private val INR_DECIMAL = Regex("""-?[0-9]+(?:\.[0-9]{1,2})?""")

internal fun checkedIstDate(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long? {
    if (year !in 1900..2100 || hour !in 0..23 || minute !in 0..59) return null
    if (runCatching { LocalDate(year, month, day) }.isFailure) return null
    return istDateToEpochMillis(year, month, day, hour, minute)
}

internal fun twelveHour(hour: Int, period: String): Int? =
    hour.takeIf { it in 1..12 }?.let { it % 12 + if (period.equals("pm", true)) 12 else 0 }

/**
 * Epoch millis for a civil date/time in IST (statements are Indian bank
 * documents). Days-from-civil per Howard Hinnant's algorithm — commonMain has
 * no java.time. Shared by the PhonePe and Slice parsers.
 */
internal fun istDateToEpochMillis(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long {
    val y = if (month <= 2) year - 1 else year
    val m = if (month <= 2) month + 9 else month - 3
    val daysSinceEpoch = 365L * y + y / 4 - y / 100 + y / 400 + (m * 306 + 5) / 10 + (day - 1) - 719468L
    val timeMillis = (hour * 3600L + minute * 60L) * 1000L
    val istOffsetMillis = 5 * 3600_000L + 30 * 60_000L // IST = UTC+5:30
    return daysSinceEpoch * 86_400_000L + timeMillis - istOffsetMillis
}

internal val STATEMENT_MONTHS = mapOf(
    "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
    "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
    "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12
)
