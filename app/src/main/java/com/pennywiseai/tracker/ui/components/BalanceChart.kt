package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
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
import ir.ehsannarmani.compose_charts.models.StrokeStyle
import ir.ehsannarmani.compose_charts.models.ZeroLineProperties
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

data class BalancePoint(
    val timestamp: LocalDateTime,
    val balance: BigDecimal,
    val currency: String = "INR"
)

@Composable
fun BalanceChart(
    primaryCurrency: String,
    balanceHistory: List<BalancePoint>,
    modifier: Modifier = Modifier,
    height: Int = 200,
    label: String = stringResource(R.string.balance_chart_label)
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

    val chartValues = remember(smoothedHistory) {
        smoothedHistory.map { it.point.balance.toDouble() }
    }

    val labels = remember(smoothedHistory) {
        val smoothedHistory = smoothedHistory.map { it.point }
        val isYearly = smoothedHistory.size > 1 && smoothedHistory.all { it.timestamp.dayOfYear == 1 }
        val isMonthly = !isYearly && smoothedHistory.all { it.timestamp.dayOfMonth == 1 }
        val spansMultipleYears = if (smoothedHistory.isNotEmpty()) {
            smoothedHistory.first().timestamp.year != smoothedHistory.last().timestamp.year
        } else false

        // The chart lays its labels out at equal intervals. Use ticks that land on data points.
        val ticks = when {
            smoothedHistory.size <= 4 -> smoothedHistory
            smoothedHistory.size % 2 == 1 -> listOf(smoothedHistory.first(), smoothedHistory[smoothedHistory.size / 2], smoothedHistory.last())
            else -> listOf(smoothedHistory.first(), smoothedHistory.last())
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
                CurrencyFormatter.formatAbbreviated(abs(value), primaryCurrency)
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
