package com.pennywiseai.shared.domain.cards

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class CardStatementSettings(
    val creditLimitMinor: Long? = null,
    val statementDay: Int? = null,
    val dueDay: Int? = null,
    /** Midnight UTC of the entered civil date, independent of the device's time zone. */
    val statementDateEpochMillis: Long? = null,
    val statementAmountMinor: Long? = null
) {
    /** Why these can't be saved, or null. Each English message is also its key in iosApp's Localizable.xcstrings: reword both together. */
    fun problem(): String? = when {
        creditLimitMinor != null && creditLimitMinor <= 0 -> "Enter a credit limit above zero."
        statementDay != null && statementDay !in 1..31 -> "Choose a statement day from 1 to 31."
        dueDay != null && dueDay !in 1..31 -> "Choose a due day from 1 to 31."
        (statementDateEpochMillis == null) != (statementAmountMinor == null) -> "A statement needs both a date and an amount."
        statementAmountMinor != null && statementAmountMinor < 0 -> "Enter a statement amount of zero or more."
        statementDateEpochMillis != null && CardStatements.civilDate(statementDateEpochMillis) == null -> "Choose a valid statement date."
        else -> null
    }

    val hasSettings: Boolean
        get() = creditLimitMinor != null || statementDay != null || dueDay != null || statementDateEpochMillis != null
}

/** Recurring civil-day schedules use real month lengths, with a due date strictly after its statement. */
object CardStatements {
    fun nextStatement(onOrAfter: Long, statementDay: Int): Long? {
        val today = civilDate(onOrAfter) ?: return null
        val thisMonth = clampedDay(today, statementDay) ?: return null
        val next = if (thisMonth >= today) thisMonth else clampedDay(monthStart(today).plus(1, DateTimeUnit.MONTH), statementDay)
        return next?.startOfDay()
    }

    fun latestStatement(onOrBefore: Long, statementDay: Int): Long? {
        val today = civilDate(onOrBefore) ?: return null
        val thisMonth = clampedDay(today, statementDay) ?: return null
        val last = if (thisMonth <= today) thisMonth else clampedDay(monthStart(today).plus(-1, DateTimeUnit.MONTH), statementDay)
        return last?.startOfDay()
    }

    fun dueAfter(statementDate: Long, dueDay: Int): Long? {
        val statement = civilDate(statementDate) ?: return null
        val sameMonth = clampedDay(statement, dueDay) ?: return null
        val due = if (sameMonth > statement) sameMonth else clampedDay(monthStart(statement).plus(1, DateTimeUnit.MONTH), dueDay)
        return due?.startOfDay()
    }

    internal fun civilDate(epochMillis: Long): LocalDate? {
        if (epochMillis % DAY_MILLIS != 0L) return null
        return Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.UTC).date.takeIf { it.year in 1900..2199 }
    }

    private fun clampedDay(date: LocalDate, day: Int): LocalDate? {
        if (day !in 1..31) return null
        val first = monthStart(date)
        val next = first.plus(1, DateTimeUnit.MONTH)
        val days = (next.toEpochDays() - first.toEpochDays()).toInt()
        return LocalDate(first.year, first.month, minOf(day, days))
    }

    private fun monthStart(date: LocalDate): LocalDate = LocalDate(date.year, date.month, 1)

    private fun LocalDate.startOfDay(): Long = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

    private const val DAY_MILLIS = 86_400_000L
}
