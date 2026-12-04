@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

internal object BudgetCycles {
    const val LAST_WORKING_DAY = -1

    fun supportsAnchor(periodType: String, anchor: Int?): Boolean = when (periodType) {
        "weekly" -> anchor != null && anchor in 1..7
        "monthly" -> anchor != null && (anchor in 1..31 || anchor == LAST_WORKING_DAY)
        else -> false
    }

    /** Legacy and one-time budgets keep the saved [start, end) exactly. */
    fun resolve(budget: SharedBudgetEntity, atEpochMillis: Long, zone: TimeZone): SpendingPeriod {
        val anchor = budget.repeatAnchor
        return anchor?.let { repeatingWindow(budget.periodType, it, budget.weekendRegion, atEpochMillis, zone) }
            ?: SpendingPeriod(budget.startEpochMillis, budget.endEpochMillis)
    }

    fun repeatingWindow(
        periodType: String,
        anchor: Int,
        weekendRegion: String,
        atEpochMillis: Long,
        zone: TimeZone
    ): SpendingPeriod? {
        if (!supportsAnchor(periodType, anchor)) return null
        val today = Instant.fromEpochMilliseconds(atEpochMillis).toLocalDateTime(zone).date
        val (start, end) = when (periodType) {
            "weekly" -> {
                val daysSinceAnchor = (today.dayOfWeek.ordinal + 1 - anchor + 7) % 7
                val first = today.minus(daysSinceAnchor, DateTimeUnit.DAY)
                first to first.plus(7, DateTimeUnit.DAY)
            }
            else -> {
                val inMonth = monthAnchor(today, anchor, weekendRegion)
                val first = if (today >= inMonth) inMonth else monthAnchor(today.minus(1, DateTimeUnit.MONTH), anchor, weekendRegion)
                first to monthAnchor(first.plus(1, DateTimeUnit.MONTH), anchor, weekendRegion)
            }
        }
        return SpendingPeriod(start.atStartOfDayIn(zone).toEpochMilliseconds(), end.atStartOfDayIn(zone).toEpochMilliseconds())
    }

    fun rollover(baseLimit: Long, previousSpend: Long?): Long {
        if (baseLimit <= 0 || previousSpend == null) return 0
        return (baseLimit - previousSpend.coerceAtLeast(0)).coerceIn(-baseLimit, baseLimit)
    }

    fun effectiveLimit(baseLimit: Long, rollover: Long): Long =
        baseLimit + rollover.coerceAtMost(Long.MAX_VALUE - baseLimit.coerceAtLeast(0))

    fun <Key> rolloverSince(
        previous: SharedBudgetEntity?,
        next: SharedBudgetEntity,
        previousLimits: Map<Key, Long>,
        nextLimits: Map<Key, Long>,
        enabled: Boolean
    ): Long? {
        if (!enabled || next.groupType != "LIMIT" || next.repeatAnchor == null) return null
        val sameScope = previous != null && previousLimits == nextLimits &&
            previous.limitMinor == next.limitMinor && previous.periodType == next.periodType &&
            previous.groupType == next.groupType && previous.currency == next.currency &&
            previous.repeatAnchor == next.repeatAnchor && previous.weekendRegion == next.weekendRegion
        return previous?.rolloverSinceEpochMillis?.takeIf { sameScope } ?: next.updatedAtEpochMillis
    }

    private fun monthAnchor(date: LocalDate, anchor: Int, region: String): LocalDate {
        val first = LocalDate(date.year, date.month, 1)
        val last = first.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
        if (anchor != LAST_WORKING_DAY) return first.plus(minOf(anchor, last.day) - 1, DateTimeUnit.DAY)
        var working = last
        while (isWeekend(working.dayOfWeek, region)) working = working.minus(1, DateTimeUnit.DAY)
        return working
    }

    private fun isWeekend(day: DayOfWeek, region: String): Boolean = when (region.uppercase()) {
        in fridaySaturday -> day == DayOfWeek.FRIDAY || day == DayOfWeek.SATURDAY
        "IR", "AF" -> day == DayOfWeek.THURSDAY || day == DayOfWeek.FRIDAY
        else -> day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY
    }

    // The region-specific weekends used for the Android Last working day option.
    private val fridaySaturday = setOf(
        "SA", "EG", "JO", "KW", "QA", "BH", "OM", "IQ", "YE", "SY", "LY", "SD", "DZ", "PS", "IL", "BD", "MV"
    )
}

/** Resolves an unsaved schedule using the same civil boundaries as a saved budget. */
object BudgetCyclePreview {
    fun repeatingWindow(
        periodType: String,
        anchor: Int,
        weekendRegion: String,
        atEpochMillis: Long,
        timeZoneId: String
    ): SpendingPeriod? {
        val zone = runCatching { TimeZone.of(timeZoneId) }.getOrNull() ?: return null
        return BudgetCycles.repeatingWindow(periodType, anchor, weekendRegion, atEpochMillis, zone)
    }
}
