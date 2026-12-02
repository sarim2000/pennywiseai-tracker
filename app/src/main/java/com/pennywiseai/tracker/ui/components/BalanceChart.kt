package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import ir.ehsannarmani.compose_charts.LineChart
import ir.ehsannarmani.compose_charts.models.AnimationMode
import ir.ehsannarmani.compose_charts.models.DividerProperties
import ir.ehsannarmani.compose_charts.models.DotProperties
import ir.ehsannarmani.compose_charts.models.DrawStyle
import ir.ehsannarmani.compose_charts.models.GridProperties
import ir.ehsannarmani.compose_charts.models.HorizontalIndicatorProperties
import ir.ehsannarmani.compose_charts.models.LabelHelperProperties
import ir.ehsannarmani.compose_charts.models.LabelProperties
import ir.ehsannarmani.compose_charts.models.Line
import ir.ehsannarmani.compose_charts.models.LineProperties
import ir.ehsannarmani.compose_charts.models.PopupProperties
import ir.ehsannarmani.compose_charts.models.StrokeStyle
import ir.ehsannarmani.compose_charts.models.ZeroLineProperties
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class BalancePoint(
    val timestamp: LocalDateTime,
    val balance: BigDecimal,
    val currency: String = "INR"
)

/**
 * @param periodTotals the points are totals for a day, month or year (Analytics' trend), not
 * balances read on a date, so a tapped point names its month or year rather than a day.
 */
@Composable
fun BalanceChart(
    primaryCurrency: String,
    balanceHistory: List<BalancePoint>,
    modifier: Modifier = Modifier,
    height: Int = 200,
    label: String = stringResource(R.string.balance_chart_label),
    periodTotals: Boolean = false
) {
    if (balanceHistory.isEmpty()) return

    val sortedHistory = remember(balanceHistory) {
        balanceHistory.sortedBy { it.timestamp }
    }

    val smoothedHistory = remember(sortedHistory) {
        smoothBalanceData(sortedHistory)
    }

    val themeColors = MaterialTheme.colorScheme
    // One style for every label this chart draws — axis ticks, the value
    // indicator and the legend — so they can't drift apart.
    val chartLabel = PennyWiseText.chartLabel

    val points = remember(smoothedHistory) { smoothedHistory.map { it.point } }
    val chartValues = remember(points) { points.map { it.balance.toDouble() } }
    // The balances' own currency, as the popup shows it; the caller's only when they mix.
    val axisCurrency = remember(points, primaryCurrency) {
        points.map { it.currency }.distinct().singleOrNull() ?: primaryCurrency
    }
    val isYearly = points.size > 1 && points.all { it.timestamp.dayOfYear == 1 }
    val isMonthly = !isYearly && points.all { it.timestamp.dayOfMonth == 1 }

    val labels = remember(points) {
        val spansMultipleYears = points.first().timestamp.year != points.last().timestamp.year

        // The chart lays its labels out at equal intervals. Use ticks that land on data points.
        val ticks = when {
            points.size <= 4 -> points
            points.size % 2 == 1 -> listOf(points.first(), points[points.size / 2], points.last())
            else -> listOf(points.first(), points.last())
        }
        ticks.map {
            val date = it.timestamp
            when {
                isYearly -> date.format(DateTimeFormatter.ofPattern("yyyy"))
                isMonthly && spansMultipleYears -> date.format(AppDates.pattern("MMM yy"))
                isMonthly -> date.format(AppDates.pattern("MMM"))
                else -> date.format(AppDates.pattern("dd MMM"))
            }
        }
    }

    // What a tapped point is: its day (or a total's month or year), or the days a smoothed
    // point averages. The library neither wraps nor clamps the popup, so a range takes two
    // short lines rather than one that could run off a narrow screen at a large font size.
    val resources = LocalResources.current
    val dateStyle = AppDates.dateFormatStyle
    val popupDates = remember(smoothedHistory, periodTotals, resources, dateStyle) {
        val fullDate = AppDates.dateFormatter()
        val dayMonth = AppDates.dayMonthFormatter()
        smoothedHistory.map { bucket ->
            val from = bucket.from.toLocalDate()
            val to = bucket.to.toLocalDate()
            when {
                periodTotals && isYearly -> bucket.point.timestamp.format(DateTimeFormatter.ofPattern("yyyy"))
                periodTotals && isMonthly -> bucket.point.timestamp.format(AppDates.pattern("MMM yyyy"))
                from == to -> bucket.point.timestamp.format(fullDate)
                else -> resources.getString(
                    R.string.balance_chart_date_range,
                    from.format(if (from.year == to.year) dayMonth else fullDate),
                    to.format(fullDate)
                )
            }
        }
    }

    val animationsEnabled = rememberAnimationsEnabled()
    LineChart(
        modifier = modifier
            .fillMaxWidth()
            .height(height.dp)
            .padding(horizontal = Spacing.sm, vertical = Spacing.md),
        data = listOf(
            Line(
                label = label,
                values = chartValues,
                color = SolidColor(themeColors.primary),
                firstGradientFillColor = themeColors.primary.copy(alpha = 0.3f),
                secondGradientFillColor = Color.Transparent,
                strokeAnimationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
                gradientAnimationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
                gradientAnimationDelay = 750,
                drawStyle = DrawStyle.Stroke(width = 2.dp),
                curvedEdges = true,
                dotProperties = DotProperties(
                    enabled = true,
                    color = SolidColor(themeColors.primary),
                    strokeWidth = 3.dp,
                    radius = 4.dp,
                    strokeColor = SolidColor(themeColors.surface)
                )
            )
        ),
        dividerProperties = DividerProperties(
            enabled = true,
            xAxisProperties = LineProperties(
                color = SolidColor(themeColors.onSurface.copy(alpha = 0f)),
                thickness = 0.dp
            ),
            yAxisProperties = LineProperties(
                color = SolidColor(themeColors.onSurface.copy(alpha = 0f)),
                thickness = 0.dp
            )
        ),
        indicatorProperties = HorizontalIndicatorProperties(
            enabled = true,
            textStyle = chartLabel.copy(
                color = themeColors.onSurfaceVariant,
                textAlign = TextAlign.Center
            ),
            contentBuilder = { value ->
                // formatAbbreviated drops the sign; a card or loan balance below zero must still read negative.
                val abbreviated = CurrencyFormatter.formatAbbreviated(value, axisCurrency)
                if (value < 0 && !AmountPrivacy.hidden) CurrencyFormatter.signed("-", abbreviated) else abbreviated
            }
        ),
        labelHelperProperties = LabelHelperProperties(
            enabled = true,
            textStyle = chartLabel.copy(
                color = themeColors.onSurface,
                textAlign = TextAlign.End
            ),
        ),
        labelProperties = LabelProperties(
            enabled = true,
            textStyle = chartLabel.copy(
                color = themeColors.onSurfaceVariant,
                textAlign = TextAlign.End
            ),
            labels = labels,
            padding = 16.dp,
        ),
        popupProperties = PopupProperties(
            textStyle = chartLabel.copy(color = themeColors.inverseOnSurface),
            containerColor = themeColors.inverseSurface,
            // Snap to the nearest real point wherever the finger is, never a value between two.
            mode = PopupProperties.Mode.PointMode(threshold = Dp.Infinity),
            contentBuilder = { popup ->
                val bucket = smoothedHistory[popup.valueIndex]
                val amount = CurrencyFormatter.formatCurrency(bucket.point.balance, bucket.point.currency)
                popupDates[popup.valueIndex] + "\n" +
                    if (bucket.isAverage) resources.getString(R.string.balance_chart_average, amount) else amount
            },
            confirmDraw = { popup -> popup.valueIndex in smoothedHistory.indices }
        ),
        zeroLineProperties = ZeroLineProperties(
            enabled = true,
            style = StrokeStyle.Dashed(),
            color = SolidColor(themeColors.onSurface.copy(alpha = 0.1f)),
        ),
        gridProperties = GridProperties(
            enabled = true,
            xAxisProperties = GridProperties.AxisProperties(
                enabled = true,
                style = StrokeStyle.Dashed(),
                color = SolidColor(themeColors.onSurface.copy(alpha = 0.1f))
            ),
            yAxisProperties = GridProperties.AxisProperties(
                enabled = true,
                style = StrokeStyle.Dashed(),
                color = SolidColor(themeColors.onSurface.copy(alpha = 0.1f))
            )
        ),
        // The library's coroutine delays ignore Remove animations; None draws it at once.
        animationMode = if (animationsEnabled) AnimationMode.Together(delayBuilder = { it * 200L }) else AnimationMode.None,
    )
}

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
