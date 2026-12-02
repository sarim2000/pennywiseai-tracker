package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.presentation.common.TimePeriod
import java.time.LocalDate

/**
 * This group scoped to what Analytics shows: the view's type, currency (and its mode),
 * profile and filters, and its period, unless the group names its own (a heatmap day, a
 * month of the trend opens as a custom range of its days).
 */
internal fun TransactionsDrillDown.inScopeOf(state: AnalyticsUiState): TransactionsDrillDown {
    val (tag, alsoTag) = drillDownTags(tag, state.tagFilter)
    val custom = state.dateRange.takeIf { state.period == TimePeriod.CUSTOM }
    val ownPeriod = period != null
    return copy(
        category = category ?: state.categoryFilter,
        account = account ?: state.accountFilter,
        tag = tag,
        alsoTag = alsoTag,
        type = state.typeFilter.name,
        period = if (ownPeriod) period else state.period.name,
        currency = state.currency,
        startDateEpochDay = if (ownPeriod) startDateEpochDay else custom?.first?.toEpochDay(),
        endDateEpochDay = if (ownPeriod) endDateEpochDay else custom?.second?.toEpochDay(),
        // The list behind the figure: native mode counted one currency's own rows, and the
        // figure was worked out in this profile, whatever either becomes on the way.
        currencyOnly = !state.isUnifiedMode,
        profileId = state.profileId
    )
}

/** A drill-down into the days [start]..[end] (one day by default), whatever period Analytics shows. */
internal fun daysDrillDown(start: LocalDate, end: LocalDate = start) = TransactionsDrillDown(
    period = TimePeriod.CUSTOM.name,
    startDateEpochDay = start.toEpochDay(),
    endDateEpochDay = end.toEpochDay()
)

/**
 * The days behind the trend bucket starting on [bucket] (a day, a month or a year), cut to
 * the [span] of days the trend covers, so the list holds what the figure counted.
 */
internal fun trendBucketDays(
    bucket: LocalDate,
    granularity: BarGranularity,
    span: ClosedRange<LocalDate>
): Pair<LocalDate, LocalDate> {
    val last = when (granularity) {
        BarGranularity.DAY -> bucket
        BarGranularity.MONTH -> bucket.plusMonths(1).minusDays(1)
        BarGranularity.YEAR -> bucket.plusYears(1).minusDays(1)
    }
    return maxOf(bucket, span.start) to minOf(last, span.endInclusive)
}

/**
 * What a trend selection belongs to: the figures on screen (period, days, currency and
 * its mode, profile, filters) and the chart. A selection made under another is dropped.
 */
internal fun AnalyticsUiState.selectionScope(chart: ChartType): String = listOf(
    period, dateRange, currency, isUnifiedMode, profileId, typeFilter, categoryFilter, accountFilter, tagFilter, chart
).joinToString("|")

/** A trend day the user selected, with the [selectionScope] it was selected in. Saved as one string. */
internal data class TrendSelection(val day: LocalDate, val scope: String) {
    fun encode(): String = "${day.toEpochDay()}|$scope"

    /** The day while it still belongs to [state] in [scope] and the trend holds it, else null. */
    fun dayIn(state: AnalyticsUiState, scope: String): LocalDate? {
        val days = state.dailyTrend
        if (this.scope != scope || days.isEmpty()) return null
        return day.takeIf { it in days.first().timestamp.toLocalDate()..days.last().timestamp.toLocalDate() }
    }

    companion object {
        fun decode(saved: String?): TrendSelection? {
            val epochDay = saved?.substringBefore('|')?.toLongOrNull() ?: return null
            return TrendSelection(LocalDate.ofEpochDay(epochDay), saved.substringAfter('|'))
        }
    }
}
