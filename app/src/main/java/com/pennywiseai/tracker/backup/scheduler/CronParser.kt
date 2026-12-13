package com.pennywiseai.tracker.backup.scheduler

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

object CronParser {

    data class CronField(val allowed: Set<Int>)

    /**
     * Parses a standard 5-part cron expression:
     * `minute (0-59) hour (0-23) day-of-month (1-31) month (1-12) day-of-week (0-7, 0/7=Sun)`
     */
    fun isValid(expression: String): Boolean = validate(expression) == null

    fun validate(expression: String): String? {
        return try {
            parse(expression)
            null
        } catch (e: Exception) {
            e.message ?: "Invalid cron expression"
        }
    }

    fun parse(expression: String): List<CronField> {
        val parts = expression.trim().split("\\s+".toRegex())
        require(parts.size == 5) { "Cron expression must have exactly 5 fields, got ${parts.size}" }

        val minutes = parseField(parts[0], 0, 59)
        val hours = parseField(parts[1], 0, 23)
        val daysOfMonth = parseField(parts[2], 1, 31)
        val months = parseField(parts[3], 1, 12)
        val daysOfWeek = parseDayOfWeekField(parts[4])

        return listOf(minutes, hours, daysOfMonth, months, daysOfWeek)
    }

    fun findNext(expression: String, from: LocalDateTime): LocalDateTime? {
        val fields = try {
            parse(expression)
        } catch (e: Exception) {
            return null
        }

        val (minField, hourField, domField, monthField, dowField) = fields

        // Truncate to current minute and step forward
        var candidate = from.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
        val maxSearchMinutes = 366 * 24 * 60 // limit search to ~1 year ahead

        var count = 0
        while (count < maxSearchMinutes) {
            if (candidate.monthValue !in monthField.allowed) {
                // Skip to the start of the next month
                candidate = candidate.plusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0)
                count += 60
                continue
            }

            val maxDaysInMonth = candidate.toLocalDate().lengthOfMonth()
            if (candidate.dayOfMonth > maxDaysInMonth || candidate.dayOfMonth !in domField.allowed) {
                // Skip to start of next day
                candidate = candidate.plusDays(1).withHour(0).withMinute(0)
                count += 60
                continue
            }

            // In cron, 0 and 7 are both Sunday. LocalDateTime: 1=Mon, ..., 7=Sun. Map Sun to 0 as well.
            val dow = if (candidate.dayOfWeek.value == 7) 0 else candidate.dayOfWeek.value
            if (dow !in dowField.allowed && candidate.dayOfWeek.value !in dowField.allowed) {
                candidate = candidate.plusDays(1).withHour(0).withMinute(0)
                count += 60
                continue
            }

            if (candidate.hour !in hourField.allowed) {
                candidate = candidate.plusHours(1).withMinute(0)
                count += 1
                continue
            }

            if (candidate.minute in minField.allowed) {
                return candidate
            }

            candidate = candidate.plusMinutes(1)
            count++
        }
        return null
    }

    private fun parseField(field: String, min: Int, max: Int): CronField {
        val values = mutableSetOf<Int>()
        for (token in field.split(',')) {
            val trimmed = token.trim()
            if (trimmed == "*") {
                for (i in min..max) values.add(i)
            } else if (trimmed.startsWith("*/")) {
                val step = trimmed.substring(2).toInt()
                require(step > 0) { "Step must be > 0" }
                for (i in min..max step step) values.add(i)
            } else if (trimmed.contains('-')) {
                val rangeParts = trimmed.split('-')
                require(rangeParts.size == 2)
                val start = rangeParts[0].toInt()
                val end = rangeParts[1].toInt()
                require(start in min..max && end in min..max && start <= end)
                for (i in start..end) values.add(i)
            } else {
                val single = trimmed.toInt()
                require(single in min..max) { "$single not in $min..$max" }
                values.add(single)
            }
        }
        return CronField(values)
    }

    private fun parseDayOfWeekField(field: String): CronField {
        val base = parseField(field, 0, 7)
        val normalized = base.allowed.toMutableSet()
        // If 0 is present, add 7; if 7 is present, add 0
        if (0 in normalized) normalized.add(7)
        if (7 in normalized) normalized.add(0)
        return CronField(normalized)
    }
}
