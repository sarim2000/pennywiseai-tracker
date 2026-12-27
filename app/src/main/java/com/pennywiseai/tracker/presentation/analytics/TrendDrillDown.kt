package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.ui.components.BalanceBucket
import com.pennywiseai.tracker.ui.components.PointSpan
import com.pennywiseai.tracker.ui.components.ScopedChartDate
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
        // Even into one account: it also lists transfers from the left-out ones, which the figure didn't count.
        leftOutAccounts = state.leftOutAccounts,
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
        unifiedCurrencyPinned = state.isUnifiedMode,
        profileId = state.profileId
    )
}

/** A focused parent's own slice excludes the subcategories shown alongside it. */
internal fun AnalyticsUiState.categoryDrillDown(category: String, merchant: String? = null) = TransactionsDrillDown(
    category = category,
    merchant = merchant,
    excludedCategories = categoryFilterChildren.takeIf { category == categoryFilter }.orEmpty().toList()
)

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

/** The bucket size of a trend whose points are each a [PointSpan]. */
internal fun PointSpan.granularity(): BarGranularity = when (this) {
    PointSpan.DAY -> BarGranularity.DAY
    PointSpan.MONTH -> BarGranularity.MONTH
    PointSpan.YEAR -> BarGranularity.YEAR
}

/**
 * The days behind a plotted trend point: its day, month or year, or, for a point averaging
 * several, from the first one's first day to the last one's last, cut to the trend's [span].
 */
internal fun trendLineDays(
    bucket: BalanceBucket,
    granularity: BarGranularity,
    span: ClosedRange<LocalDate>
): Pair<LocalDate, LocalDate> =
    trendBucketDays(bucket.from.toLocalDate(), granularity, span).first to
        trendBucketDays(bucket.to.toLocalDate(), granularity, span).second

/**
 * Identifies the figures behind a selection, including the chart or grouping where applicable.
 * Encode each field with its length so user-entered delimiters and null filters stay distinct.
 */
internal fun AnalyticsUiState.selectionScope(chart: ChartType? = null, grouping: AnalyticsGroupBy? = null): String = listOf(
    period, dateRange, currency, isUnifiedMode, profileId, typeFilter, categoryFilter, accountFilter, leftOutAccounts, tagFilter, chart, grouping
).joinToString(separator = "") { field ->
    val value = field?.toString()
    if (value == null) "-1:" else "${value.length}:$value"
}

/** The selected day while the trend still covers it and its scope matches. */
internal fun ScopedChartDate.trendDayIn(state: AnalyticsUiState, scope: String): LocalDate? {
    val days = state.dailyTrend
    if (days.isEmpty()) return null
    return dayIn(scope)?.takeIf { it in days.first().timestamp.toLocalDate()..days.last().timestamp.toLocalDate() }
}

/**
 * The start of the selected hero period while it still belongs to [state] in [scope]
 * ([selectionScope] without a chart) and its chart holds it as a bar with data, else null.
 */
internal fun ScopedChartDate.periodIn(state: AnalyticsUiState, scope: String): LocalDate? {
    val periods = state.periodHistory?.periods.orEmpty()
    if (periods.size < 2) return null
    return dayIn(scope)?.takeIf { day -> periods.any { it.start == day && it.hasData } }
}

/** The selected day while its line point still exists in this scope. */
internal fun ScopedChartDate.dayAmong(buckets: List<BalanceBucket>, scope: String): LocalDate? {
    return dayIn(scope)?.takeIf { day -> buckets.any { bucket -> bucket.from.toLocalDate() == day } }
}
