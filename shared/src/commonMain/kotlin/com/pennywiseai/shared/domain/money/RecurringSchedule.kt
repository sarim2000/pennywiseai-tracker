package com.pennywiseai.shared.domain.money

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** Matches the recurring template cadences supported on Android. */
enum class RecurringCadence { DAILY, WEEKLY, MONTHLY }

/** A due occurrence and the first future date. Older missed dates are skipped. */
internal data class RecurringOccurrence(val due: LocalDate, val next: LocalDate)

internal object RecurringSchedule {
    fun due(
        firstDue: LocalDate,
        today: LocalDate,
        cadence: RecurringCadence,
        dayOfMonth: Int
    ): RecurringOccurrence? {
        if (firstDue > today) return null
        return when (cadence) {
            RecurringCadence.DAILY -> RecurringOccurrence(today, today.plus(1, DateTimeUnit.DAY))
            RecurringCadence.WEEKLY -> {
                val days = today.toEpochDays() - firstDue.toEpochDays()
                val recent = firstDue.plus(days - days % 7, DateTimeUnit.DAY)
                RecurringOccurrence(recent, recent.plus(7, DateTimeUnit.DAY))
            }
            RecurringCadence.MONTHLY -> {
                // An explicitly picked first date can differ from the anchor.
                // The anchor applies from the following month, never twice in the first.
                val nextAfterFirst = dayInMonth(firstDue, dayOfMonth, 1)
                if (today < nextAfterFirst) return RecurringOccurrence(firstDue, nextAfterFirst)
                val thisMonth = dayInMonth(today, dayOfMonth, 0)
                if (thisMonth <= today) {
                    RecurringOccurrence(thisMonth, dayInMonth(today, dayOfMonth, 1))
                } else {
                    RecurringOccurrence(dayInMonth(today, dayOfMonth, -1), thisMonth)
                }
            }
        }
    }

    private fun dayInMonth(date: LocalDate, anchorDay: Int, offset: Int): LocalDate {
        val first = LocalDate(date.year, date.month, 1).plus(offset, DateTimeUnit.MONTH)
        val last = first.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
        return first.plus(anchorDay.coerceIn(1, last.day) - 1, DateTimeUnit.DAY)
    }
}
