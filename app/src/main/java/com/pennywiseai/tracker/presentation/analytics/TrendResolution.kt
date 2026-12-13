package com.pennywiseai.tracker.presentation.analytics

import androidx.annotation.StringRes
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.getCycleAwareDateRange
import java.time.LocalDate

enum class TrendGranularity(@StringRes val labelRes: Int) {
    MONTHLY(R.string.trends_by_month),
    WEEKLY(R.string.trends_by_week),
    QUARTERLY(R.string.trends_by_quarter),
    YEARLY(R.string.trends_by_year)
}

fun wouldProduceSingleBucket(
    period: TimePeriod,
    customRange: Pair<LocalDate, LocalDate>?,
    granularity: TrendGranularity,
    budgetCycleStartDay: Int = 1
): Boolean {
    if (period == TimePeriod.THIS_MONTH || period == TimePeriod.LAST_MONTH) {
        return granularity != TrendGranularity.WEEKLY
    }
    if (period == TimePeriod.CURRENT_FY || period == TimePeriod.LAST_FY) {
        return granularity == TrendGranularity.YEARLY
    }
    val range = if (period == TimePeriod.CUSTOM) {
        customRange
    } else {
        getCycleAwareDateRange(period, budgetCycleStartDay)
    } ?: return false
    val start = range.first
    val end = range.second
    return when (granularity) {
        TrendGranularity.YEARLY -> start.year == end.year
        TrendGranularity.QUARTERLY -> {
            val startQ = start.year * 4 + (start.monthValue - 1) / 3
            val endQ = end.year * 4 + (end.monthValue - 1) / 3
            startQ == endQ
        }
        TrendGranularity.MONTHLY -> {
            start.year == end.year && start.monthValue == end.monthValue
        }
        TrendGranularity.WEEKLY -> {
            java.time.temporal.ChronoUnit.DAYS.between(start, end) < 7
        }
    }
}

fun resolveLeastDeviatedGranularity(
    period: TimePeriod,
    customRange: Pair<LocalDate, LocalDate>?,
    currentGranularity: TrendGranularity,
    budgetCycleStartDay: Int = 1
): TrendGranularity {
    if (!wouldProduceSingleBucket(period, customRange, currentGranularity, budgetCycleStartDay)) {
        return currentGranularity
    }
    return when (currentGranularity) {
        TrendGranularity.YEARLY -> {
            if (!wouldProduceSingleBucket(period, customRange, TrendGranularity.QUARTERLY, budgetCycleStartDay)) {
                TrendGranularity.QUARTERLY
            } else if (!wouldProduceSingleBucket(period, customRange, TrendGranularity.MONTHLY, budgetCycleStartDay)) {
                TrendGranularity.MONTHLY
            } else {
                TrendGranularity.WEEKLY
            }
        }
        TrendGranularity.QUARTERLY -> {
            if (!wouldProduceSingleBucket(period, customRange, TrendGranularity.MONTHLY, budgetCycleStartDay)) {
                TrendGranularity.MONTHLY
            } else {
                TrendGranularity.WEEKLY
            }
        }
        TrendGranularity.MONTHLY -> TrendGranularity.WEEKLY
        TrendGranularity.WEEKLY -> TrendGranularity.WEEKLY
    }
}

fun resolveLeastDeviatedPeriod(
    currentPeriod: TimePeriod,
    customRange: Pair<LocalDate, LocalDate>?,
    newGranularity: TrendGranularity,
    budgetCycleStartDay: Int = 1
): TimePeriod {
    if (!wouldProduceSingleBucket(currentPeriod, customRange, newGranularity, budgetCycleStartDay)) {
        return currentPeriod
    }
    return when (newGranularity) {
        TrendGranularity.MONTHLY, TrendGranularity.QUARTERLY -> TimePeriod.CURRENT_FY
        TrendGranularity.YEARLY -> TimePeriod.ALL
        TrendGranularity.WEEKLY -> if (currentPeriod == TimePeriod.CUSTOM) TimePeriod.THIS_MONTH else currentPeriod
    }
}
