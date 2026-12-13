package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.utils.AppDates

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil

@Composable
fun SpendingBarChart(
    primaryCurrency: String,
    data: List<BalancePoint>,
    modifier: Modifier = Modifier,
    height: Int = 220
) {
    if (data.isEmpty()) return

    val sortedData = remember(data) { data.sortedBy { it.timestamp } }
    val themeColors = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()

    val barColor = themeColors.primary.copy(alpha = 0.8f)
    val gridColor = themeColors.onSurface.copy(alpha = 0.1f)
    val labelColor = themeColors.onSurface.copy(alpha = 0.7f)
    val valueLabelColor = themeColors.onSurface.copy(alpha = 0.7f)
    val indicatorColor = themeColors.onSurfaceVariant

    val chartLabel = PennyWiseText.chartLabel
    val labelStyle = chartLabel.copy(color = labelColor, textAlign = TextAlign.Center)
    val valueLabelStyle = chartLabel.copy(color = valueLabelColor, textAlign = TextAlign.Center)
    val indicatorStyle = chartLabel.copy(color = indicatorColor, textAlign = TextAlign.End)

    val chartData = remember(sortedData) {
        val isYearly = sortedData.size > 1 && sortedData.all { it.timestamp.dayOfYear == 1 }
        val isMonthly = !isYearly && sortedData.all { it.timestamp.dayOfMonth == 1 }
        val spansMultipleYears = if (sortedData.isNotEmpty()) {
            sortedData.first().timestamp.year != sortedData.last().timestamp.year
        } else false

        sortedData.map { point ->
            val label = when {
                isYearly -> point.timestamp.format(DateTimeFormatter.ofPattern("yyyy"))
                isMonthly && spansMultipleYears -> point.timestamp.format(AppDates.pattern("MMM yy"))
                isMonthly -> point.timestamp.format(AppDates.pattern("MMM"))
                else -> point.timestamp.format(AppDates.pattern("dd MMM"))
            }
            BarData(label = label, value = point.balance.toDouble())
        }
    }

    val maxValue = remember(chartData) {
        (chartData.map { it.value }.maxOrNull() ?: 0.0) * 1.2
    }

    val animationProgress = remember { Animatable(0f) }
    // Bar heights are data: an effects spec settles without overshooting the value.
    val motion = MaterialTheme.motionScheme
    LaunchedEffect(chartData) {
        animationProgress.snapTo(0f)
        animationProgress.animateTo(1f, animationSpec = motion.slowEffectsSpec())
    }
    val progress = animationProgress.value

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height.dp)
            .padding(vertical = Spacing.md)
    ) {
        if (chartData.isEmpty() || maxValue <= 0.0) return@Canvas

        val yAxisWidth = 48.dp.toPx()
        val xLabelHeight = 40.dp.toPx()
        val valueLabelReserve = 24.dp.toPx()
        val rightPadding = 24.dp.toPx()
        val chartLeft = yAxisWidth
        val chartRight = size.width - rightPadding
        val chartTop = valueLabelReserve
        val chartBottom = size.height - xLabelHeight
        val chartHeight = chartBottom - chartTop
        val chartWidth = chartRight - chartLeft

        if (chartHeight <= 0f || chartWidth <= 0f) return@Canvas

        // RTL: mirror every x (axis on the right, time running right to left),
        // matching the line chart. [w] is the drawn item's width.
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun mx(x: Float, w: Float = 0f) = if (rtl) size.width - x - w else x

        // Draw horizontal grid lines and Y-axis indicators
        val gridLineCount = 4
        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 4f), 0f)
        for (i in 0..gridLineCount) {
            val fraction = i.toFloat() / gridLineCount
            val y = chartBottom - fraction * chartHeight
            drawLine(
                color = gridColor,
                start = Offset(mx(chartLeft), y),
                end = Offset(mx(chartRight), y),
                pathEffect = dashEffect,
                strokeWidth = 1f
            )
            val indicatorValue = maxValue * fraction
            val indicatorText = CurrencyFormatter.formatAbbreviated(abs(indicatorValue), primaryCurrency)
            val measured = textMeasurer.measure(indicatorText, indicatorStyle)
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(
                    x = mx(yAxisWidth - measured.size.width - 4.dp.toPx(), measured.size.width.toFloat()),
                    y = y - measured.size.height / 2f
                )
            )
        }

        // Bar geometry: distribute evenly across chart width when bar count is small
        val barCount = chartData.size
        val maxAllowedThickness = 24.dp.toPx()
        val minSpacing = 8.dp.toPx()
        val slotWidth = chartWidth / barCount
        val barThickness = (slotWidth - minSpacing).coerceIn(6.dp.toPx(), maxAllowedThickness)
        val totalContentWidth = barThickness * barCount + minSpacing * (barCount - 1)
        val useSlots = slotWidth >= barThickness + minSpacing
        val startOffset = if (useSlots) chartLeft else chartLeft + (chartWidth - totalContentWidth) / 2f

        // X-axis label thinning: measure a representative label to calculate step
        val sampleLabelMeasured = textMeasurer.measure(chartData.first().label, labelStyle)
        val typicalLabelWidth = sampleLabelMeasured.size.width.toFloat()
        val minGap = 8.dp.toPx()
        val maxLabels = (chartWidth / (typicalLabelWidth + minGap)).toInt().coerceAtLeast(2)
        val labelStep = if (barCount > maxLabels) ceil(barCount.toFloat() / maxLabels).toInt() else 1

        var lastDrawnLabelEnd = -Float.MAX_VALUE

        chartData.forEachIndexed { index, bar ->
            val barHeight = ((bar.value / maxValue) * chartHeight * progress).toFloat()
            val x = if (useSlots) {
                chartLeft + index * slotWidth + (slotWidth - barThickness) / 2f
            } else {
                startOffset + index * (barThickness + minSpacing)
            }
            val barTop = chartBottom - barHeight

            // Draw bar
            if (barHeight > 0f) {
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(mx(x, barThickness), barTop),
                    size = Size(barThickness, barHeight),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                )
            }

            // Draw value label above bar (clamped to avoid Y-axis and right-edge overlap)
            if (bar.value > 0 && barHeight > 4.dp.toPx() && progress > 0.5f) {
                val valueText = formatCompactValue(bar.value, primaryCurrency)
                val valueMeasured = textMeasurer.measure(valueText, valueLabelStyle)
                val rawLabelX = x + barThickness / 2f - valueMeasured.size.width / 2f
                val minLabelX = yAxisWidth + 4.dp.toPx()
                val maxLabelX = size.width - 4.dp.toPx() - valueMeasured.size.width
                val labelX = rawLabelX.coerceIn(minLabelX, maxLabelX)
                val labelY = barTop - 4.dp.toPx() - valueMeasured.size.height
                if (labelY >= 0f) {
                    drawText(
                        textLayoutResult = valueMeasured,
                        topLeft = Offset(mx(labelX, valueMeasured.size.width.toFloat()), labelY)
                    )
                }
            }

            // Draw x-axis label — strictly prevent overlap
            val labelMeasured = textMeasurer.measure(bar.label, labelStyle)
            val labelWidth = labelMeasured.size.width.toFloat()
            val labelX = x + barThickness / 2f - labelWidth / 2f
            val labelY = chartBottom + 8.dp.toPx()
            if (labelX >= lastDrawnLabelEnd + minGap && (index % labelStep == 0 || index == barCount - 1)) {
                if (labelY + labelMeasured.size.height <= size.height) {
                    drawText(
                        textLayoutResult = labelMeasured,
                        topLeft = Offset(mx(labelX, labelWidth), labelY)
                    )
                    lastDrawnLabelEnd = labelX + labelWidth
                }
            }
        }
    }
}

private data class BarData(
    val label: String,
    val value: Double
)

private fun formatCompactValue(value: Double, currencyCode: String): String {
    if (com.pennywiseai.tracker.utils.AmountPrivacy.hidden) return com.pennywiseai.tracker.utils.AmountPrivacy.MASK
    val absValue = abs(value)
    val useIndianNotation = currencyCode in setOf("INR", "NPR", "PKR")
    return when {
        useIndianNotation && absValue >= 1_00_00_000 ->
            "${String.format(java.util.Locale.US, "%.1f", absValue / 1_00_00_000)}Cr"
        useIndianNotation && absValue >= 1_00_000 ->
            "${String.format(java.util.Locale.US, "%.1f", absValue / 1_00_000)}L"
        absValue >= 10_000_000 ->
            "${String.format(java.util.Locale.US, "%.1f", absValue / 1_000_000)}M"
        absValue >= 1_000 ->
            "${String.format(java.util.Locale.US, "%.1f", absValue / 1_000)}K"
        absValue > 0 -> absValue.toInt().toString()
        else -> "0"
    }
}
