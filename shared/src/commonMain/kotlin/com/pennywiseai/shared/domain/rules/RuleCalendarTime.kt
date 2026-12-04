@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.rules

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A transaction's interpreted civil date, with a clock only when the input supplied one. */
internal data class RuleCalendarTime(val date: LocalDate, val minuteOfDay: Int?) {
    fun encode(): String = if (minuteOfDay == null) date.toString()
    else "$date" + "T" + (minuteOfDay / 60).toString().padStart(2, '0') + ":" + (minuteOfDay % 60).toString().padStart(2, '0')

    companion object {
        fun parse(value: String): RuleCalendarTime? {
            if (value.length != 10 && value.length != 16) return null
            val date = parseRuleDate(value.take(10)) ?: return null
            if (value.length == 10) return RuleCalendarTime(date, null)
            if (value[10] != 'T') return null
            val minute = parseRuleMinute(value.substring(11)) ?: return null
            return RuleCalendarTime(date, minute)
        }

        fun fromEpoch(epochMillis: Long, zone: TimeZone, hasClock: Boolean): RuleCalendarTime? = runCatching {
            val local = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone)
            if (local.date.year !in 1..9999) return null
            RuleCalendarTime(local.date, (local.hour * 60 + local.minute).takeIf { hasClock })
        }.getOrNull()

        fun storedOrDate(value: String?, epochMillis: Long, zone: TimeZone): String? =
            value?.let(::parse)?.encode() ?: fromEpoch(epochMillis, zone, hasClock = false)?.encode()
    }
}

private val ruleDatePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val ruleClockPattern = Regex("[0-9]{2}:[0-9]{2}")

private fun parseRuleDate(value: String): LocalDate? {
    if (!ruleDatePattern.matches(value) || value.startsWith("0000")) return null
    return runCatching { LocalDate.parse(value) }.getOrNull()
}

private fun parseRuleMinute(value: String): Int? {
    if (!ruleClockPattern.matches(value)) return null
    val hour = value.substring(0, 2).toInt()
    val minute = value.substring(3).toInt()
    return (hour * 60 + minute).takeIf { hour in 0..23 && minute in 0..59 }
}

internal object RuleCalendarCondition {
    private val comparisons = setOf("EQUALS", "LESS_THAN", "GREATER_THAN")
    private val operators = mapOf(
        "TRANSACTION_TIME" to comparisons + setOf("LESS_THAN_OR_EQUAL", "GREATER_THAN_OR_EQUAL"),
        "TRANSACTION_HOUR" to comparisons,
        "TRANSACTION_DAY_OF_WEEK" to setOf("EQUALS", "IN", "NOT_EQUALS"),
        "TRANSACTION_DAY_OF_MONTH" to comparisons + "IN",
        "TRANSACTION_DATE" to comparisons
    )

    fun hasField(field: String?): Boolean = field != null && field in operators

    fun supports(field: String?, operator: String?, raw: String): Boolean = values(field, operator, raw) != null

    /** Invalid rules return null. A valid condition with missing evidence is false, including inequality. */
    fun matches(field: String?, operator: String?, raw: String, time: RuleCalendarTime?): Boolean? {
        val values = values(field, operator, raw) ?: return null
        val actual = when (field) {
            "TRANSACTION_TIME" -> time?.minuteOfDay?.toLong()
            "TRANSACTION_HOUR" -> time?.minuteOfDay?.let { (it / 60).toLong() }
            "TRANSACTION_DAY_OF_WEEK" -> time?.date?.dayOfWeek?.let { (it.ordinal + 1).toLong() }
            "TRANSACTION_DAY_OF_MONTH" -> time?.date?.day?.toLong()
            "TRANSACTION_DATE" -> time?.date?.toEpochDays()
            else -> null
        } ?: return false
        return when (operator) {
            "IN" -> actual in values
            "EQUALS" -> actual == values.single()
            "NOT_EQUALS" -> actual != values.single()
            "LESS_THAN" -> actual < values.single()
            "GREATER_THAN" -> actual > values.single()
            "LESS_THAN_OR_EQUAL" -> actual <= values.single()
            "GREATER_THAN_OR_EQUAL" -> actual >= values.single()
            else -> null
        }
    }

    fun normalize(raw: String): String = raw.map { digit ->
        when (digit) {
            in '\u0660'..'\u0669' -> '0' + (digit - '\u0660')
            in '\u06F0'..'\u06F9' -> '0' + (digit - '\u06F0')
            else -> digit
        }
    }.joinToString("").trim()

    private fun values(field: String?, operator: String?, raw: String): List<Long>? {
        if (field == null || operator !in operators[field].orEmpty() || raw.length > 128) return null
        val input = normalize(raw)
        val parts = if (operator == "IN") input.split(',') else listOf(input)
        return parts.map { part ->
            val value = part.trim()
            when (field) {
                "TRANSACTION_TIME" -> parseRuleMinute(value)?.toLong()
                "TRANSACTION_HOUR" -> value.numberIn(0..23)?.toLong()
                "TRANSACTION_DAY_OF_WEEK" -> value.numberIn(1..7)?.toLong()
                "TRANSACTION_DAY_OF_MONTH" -> value.numberIn(1..31)?.toLong()
                "TRANSACTION_DATE" -> parseRuleDate(value)?.toEpochDays()
                else -> null
            } ?: return null
        }
    }

    private fun String.numberIn(range: IntRange): Int? =
        takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }?.toIntOrNull()?.takeIf { it in range }
}
