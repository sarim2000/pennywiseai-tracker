package com.pennywiseai.tracker.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.LocalDateTime

data class BalancePoint(
    val timestamp: LocalDateTime,
    val balance: BigDecimal,
    val currency: String = "INR"
)

/** What one plotted point stands for: a day's figure, or a month's or a year's total. */
enum class PointSpan { DAY, MONTH, YEAR }

/** [history] as it is plotted: sorted by time and thinned by [smoothBalanceData]. */
@Composable
internal fun rememberBalanceBuckets(history: List<BalancePoint>): List<BalanceBucket> =
    remember(history) { smoothBalanceData(history.sortedBy { it.timestamp }) }

/**
 * A balance (or a period total) over time, read point by point: see [ScrubLineChart]. The caller
 * owns the selection, an index into [buckets] (from [rememberBalanceBuckets]), and reads it out.
 *
 * @param span what each point is, for its axis label; balances are always [PointSpan.DAY].
 * @param label names the series in the chart's TalkBack summary.
 */
@Composable
internal fun BalanceChart(
    buckets: List<BalanceBucket>,
    primaryCurrency: String,
    selectedIndex: Int?,
    onSelect: ((Int?) -> Unit)?,
    modifier: Modifier = Modifier,
    span: PointSpan = PointSpan.DAY,
    label: String = stringResource(R.string.balance_chart_label),
    height: Dp = Dimensions.Component.balanceChartHeight
) {
    if (buckets.isEmpty()) return
    val points = remember(buckets) { buckets.map { it.point } }
    val values = remember(points) { points.map { it.balance.toDouble() } }
    // The balances' own currency, as the readout shows it; the caller's only when they mix.
    val axisCurrency = remember(points, primaryCurrency) {
        points.map { it.currency }.distinct().singleOrNull() ?: primaryCurrency
    }
    val dateStyle = AppDates.dateFormatStyle
    val xLabels = remember(points, span, dateStyle) {
        val spansMultipleYears = points.first().timestamp.year != points.last().timestamp.year
        val format = when (span) {
            PointSpan.YEAR -> AppDates.pattern("yyyy")
            PointSpan.MONTH -> AppDates.pattern(if (spansMultipleYears) "MMM yy" else "MMM")
            PointSpan.DAY -> AppDates.pattern("dd MMM")
        }
        points.map { it.timestamp.format(format) }
    }
    val summary = balanceChartSummary(label, buckets, span)
    ScrubLineChart(
        values = values,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        yLabel = { value ->
            // formatAbbreviated drops the sign; a card or loan balance below zero must still read negative.
            val abbreviated = CurrencyFormatter.formatAbbreviated(value, axisCurrency)
            if (value < 0 && !AmountPrivacy.hidden) CurrencyFormatter.signed("-", abbreviated) else abbreviated
        },
        xLabel = { xLabels[it] },
        contentDescription = summary,
        modifier = modifier,
        height = height
    )
}

/** "Balance Trend, 1 Nov 2026 to 30 Nov 2026. Highest …, lowest …", each amount in its own currency. */
@Composable
private fun balanceChartSummary(label: String, buckets: List<BalanceBucket>, span: PointSpan): String {
    val high = buckets.maxBy { it.point.balance }.point
    val low = buckets.minBy { it.point.balance }.point
    val dates = AppDates.dateFormatter()
    return stringResource(
        R.string.line_chart_summary,
        label,
        span.readoutDate(buckets.first().from.toLocalDate()) { it.format(dates) },
        span.readoutDate(buckets.last().to.toLocalDate()) { it.format(dates) },
        CurrencyFormatter.formatCurrency(high.balance, high.currency),
        CurrencyFormatter.formatCurrency(low.balance, low.currency)
    )
}

/**
 * A selected point as its readout shows it: its dates, then its value in its own currency,
 * marked as an average when it averages several days. [day] names a single day.
 */
@Composable
internal fun BalanceBucket.readout(span: PointSpan, day: (LocalDate) -> String): Pair<String, String> {
    val resources = LocalResources.current
    val fullDate = AppDates.dateFormatter()
    val dayMonth = AppDates.dayMonthFormatter()
    val dates = readoutDates(
        single = { date -> span.readoutDate(date, day) },
        range = { first, last ->
            resources.getString(
                R.string.balance_chart_date_range,
                span.readoutDate(first) { it.format(if (first.year == last.year) dayMonth else fullDate) },
                span.readoutDate(last) { it.format(fullDate) }
            )
        }
    )
    val amount = CurrencyFormatter.formatCurrency(point.balance, point.currency)
    return dates to if (isAverage) stringResource(R.string.balance_chart_average, amount) else amount
}

internal fun PointSpan.readoutDate(date: LocalDate, day: (LocalDate) -> String): String = when (this) {
    PointSpan.YEAR -> date.format(AppDates.pattern("yyyy"))
    PointSpan.MONTH -> date.format(AppDates.pattern("MMM yyyy"))
    PointSpan.DAY -> day(date)
}

/** The point's own day (or month, or year), or the first and last of the days it averages. */
internal fun BalanceBucket.readoutDates(single: (LocalDate) -> String, range: (LocalDate, LocalDate) -> String): String {
    val first = from.toLocalDate()
    val last = to.toLocalDate()
    return if (first == last) single(first) else range(first, last)
}

/** Which bucket a selection saved by its [BalanceBucket.from] is, if any. */
internal fun List<BalanceBucket>.indexOfKey(key: LocalDateTime?): Int? =
    key?.let { from -> indexOfFirst { it.from == from }.takeIf { it >= 0 } }

/**
 * One plotted point: a single balance, or the average of the [count] balances
 * from [from] to [to] when [smoothBalanceData] thinned the history.
 */
internal data class BalanceBucket(
    val point: BalancePoint,
    val from: LocalDateTime,
    val to: LocalDateTime,
    val count: Int
) {
    val isAverage: Boolean get() = count > 1
}

/**
 * Thins a history sorted by time to about [maxPoints] by averaging the balances
 * in each run of days. A run never spans a currency change: an average of a JOD
 * and a USD balance is not a balance in either.
 */
internal fun smoothBalanceData(
    balanceHistory: List<BalancePoint>,
    maxPoints: Int = 50
): List<BalanceBucket> {
    if (balanceHistory.size <= maxPoints) {
        return balanceHistory.map { BalanceBucket(it, it.timestamp, it.timestamp, 1) }
    }

    val firstDay = balanceHistory.first().timestamp.toLocalDate().toEpochDay()
    val timeSpan = balanceHistory.last().timestamp.toLocalDate().toEpochDay() - firstDay

    val intervalDays = maxOf(1, (timeSpan / maxPoints).toInt())

    val groups = mutableListOf<MutableList<BalancePoint>>()
    var lastKey: Pair<Long, String>? = null
    balanceHistory.forEach { point ->
        val key = (point.timestamp.toLocalDate().toEpochDay() - firstDay) / intervalDays to point.currency
        if (key != lastKey) groups += mutableListOf<BalancePoint>()
        groups.last() += point
        lastKey = key
    }

    return groups.map { group ->
        // Plain `/` keeps the dividend's scale, so the average of 0 and 1 would be 0.
        val avgBalance = group.sumOf { it.balance }.divide(group.size.toBigDecimal(), MathContext.DECIMAL64)
        val middleIndex = group.size / 2
        val representativePoint = group[middleIndex]

        BalanceBucket(
            point = BalancePoint(
                timestamp = representativePoint.timestamp,
                balance = avgBalance,
                currency = representativePoint.currency
            ),
            from = group.first().timestamp,
            to = group.last().timestamp,
            count = group.size
        )
    }
}
