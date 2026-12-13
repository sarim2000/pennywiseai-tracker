package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.math.abs

private val BAR_PRIORITY = listOf(
    TransactionTypeFilter.EXPENSE,
    TransactionTypeFilter.SPENDING,
    TransactionTypeFilter.INVESTMENT,
    TransactionTypeFilter.TRANSFER,
    TransactionTypeFilter.INCOME,
    TransactionTypeFilter.CREDIT
)

private fun TrendPeriodBucket.amountFor(type: TransactionTypeFilter): BigDecimal = when (type) {
    TransactionTypeFilter.EXPENSE -> this.expense
    TransactionTypeFilter.INCOME -> this.income
    TransactionTypeFilter.INVESTMENT -> this.investment
    TransactionTypeFilter.CREDIT -> this.credit
    TransactionTypeFilter.SPENDING -> this.spending
    TransactionTypeFilter.TRANSFER -> this.transfer
    TransactionTypeFilter.ALL -> this.expense
}

private fun colorForType(type: TransactionTypeFilter, defaultBarColor: Color): Color = when (type) {
    TransactionTypeFilter.ALL, TransactionTypeFilter.EXPENSE -> defaultBarColor
    TransactionTypeFilter.INCOME -> Color(0xFF4CAF50)
    TransactionTypeFilter.INVESTMENT -> Color(0xFF9E9E9E)
    TransactionTypeFilter.CREDIT -> Color(0xFF009688)
    TransactionTypeFilter.SPENDING -> Color(0xFFFF9800)
    TransactionTypeFilter.TRANSFER -> Color(0xFFB0BEC5)
}

private fun labelResForType(type: TransactionTypeFilter): Int = when (type) {
    TransactionTypeFilter.EXPENSE -> R.string.trends_expenses
    TransactionTypeFilter.INCOME -> R.string.trends_income
    TransactionTypeFilter.INVESTMENT -> R.string.trends_investments
    TransactionTypeFilter.CREDIT -> R.string.trends_credit
    TransactionTypeFilter.SPENDING -> R.string.trends_spending
    TransactionTypeFilter.TRANSFER -> R.string.trends_transfer
    TransactionTypeFilter.ALL -> R.string.trends_expenses
}

private data class TrendLineSeries(
    val labelRes: Int,
    val color: Color,
    val values: List<Double>
)

@Composable
fun ScrollableTrendsChart(
    buckets: List<TrendPeriodBucket>,
    selectedBucket: TrendPeriodBucket?,
    onSelectBucket: (TrendPeriodBucket) -> Unit,
    onShowTransactions: (startDate: LocalDate, endDate: LocalDate) -> Unit,
    primaryCurrency: String,
    typesFilter: Set<TransactionTypeFilter> = emptySet(),
    typeFilter: TransactionTypeFilter = TransactionTypeFilter.ALL,
    isTransactionsTabVisible: Boolean = true,
    isIncomeHiddenByDefault: Boolean = false,
    onUnlockIncome: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (buckets.isEmpty()) return

    val currentSelection = selectedBucket ?: buckets.last()
    val scrollState = rememberScrollState()

    // Auto-scroll to the most recent period on first load or when buckets change
    LaunchedEffect(buckets.size) {
        if (buckets.isNotEmpty()) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    val themeColors = MaterialTheme.colorScheme
    val barColor = themeColors.primary

    val effectiveTypes = remember(typesFilter, typeFilter) {
        when {
            typesFilter.isNotEmpty() -> typesFilter
            typeFilter != TransactionTypeFilter.ALL -> setOf(typeFilter)
            else -> emptySet()
        }
    }
    val isAll = effectiveTypes.isEmpty() || TransactionTypeFilter.ALL in effectiveTypes

    val barType = remember(effectiveTypes, isAll) {
        if (isAll) {
            TransactionTypeFilter.EXPENSE
        } else {
            BAR_PRIORITY.firstOrNull { it in effectiveTypes } ?: effectiveTypes.first()
        }
    }

    val lineTypes = remember(effectiveTypes, isAll, barType, isIncomeHiddenByDefault, AmountPrivacy.incomeUnlocked, AmountPrivacy.hidden) {
        val isIncomeMasked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
        val baseList = if (isAll) {
            listOf(
                TransactionTypeFilter.INCOME,
                TransactionTypeFilter.INVESTMENT,
                TransactionTypeFilter.CREDIT,
                TransactionTypeFilter.TRANSFER,
                TransactionTypeFilter.SPENDING
            )
        } else {
            effectiveTypes.filter { it != barType }
                .sortedBy { BAR_PRIORITY.indexOf(it).takeIf { idx -> idx >= 0 } ?: 99 }
        }
        if (isIncomeMasked) {
            baseList.filter { it != TransactionTypeFilter.INCOME && it != TransactionTypeFilter.INVESTMENT }
        } else {
            baseList
        }
    }

    val activeBarColor = colorForType(barType, barColor)

    val gridColor = themeColors.onSurface.copy(alpha = 0.08f)
    val labelColor = themeColors.onSurface.copy(alpha = 0.7f)
    val selectedHighlightColor = activeBarColor.copy(alpha = 0.12f)
    val textMeasurer = rememberTextMeasurer()

    val labelStyle = PennyWiseText.chartLabel.copy(color = labelColor, textAlign = TextAlign.Center)
    val valueLabelStyle = PennyWiseText.chartLabel.copy(color = labelColor, textAlign = TextAlign.Center)

    val maxAmount = remember(buckets, isAll, barType, lineTypes) {
        val activeTypes = if (isAll) {
            listOf(
                TransactionTypeFilter.EXPENSE,
                TransactionTypeFilter.INCOME,
                TransactionTypeFilter.INVESTMENT,
                TransactionTypeFilter.CREDIT,
                TransactionTypeFilter.TRANSFER,
                TransactionTypeFilter.SPENDING
            )
        } else {
            listOf(barType) + lineTypes
        }
        val maxVal = buckets.maxOfOrNull { bucket ->
            activeTypes.maxOfOrNull { t -> bucket.amountFor(t).toDouble() } ?: 0.0
        } ?: 0.0
        (maxVal * 1.25).coerceAtLeast(100.0)
    }

    val lineSeriesList = remember(buckets, lineTypes) {
        lineTypes.map { type ->
            TrendLineSeries(
                labelRes = labelResForType(type),
                color = colorForType(type, barColor),
                values = buckets.map { it.amountFor(type).toDouble() }
            )
        }
    }

    val animationProgress = remember { Animatable(0f) }
    LaunchedEffect(buckets) {
        animationProgress.snapTo(0f)
        animationProgress.animateTo(1f, animationSpec = tween(durationMillis = 600))
    }
    val progress = animationProgress.value

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // ── 1. Scrollable Chart Canvas ──
        val columnWidthDp = 64.dp
        val chartHeightDp = 220.dp
        val totalWidthDp = columnWidthDp * buckets.size

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeightDp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(scrollState)
            ) {
                Canvas(
                    modifier = Modifier
                        .width(totalWidthDp)
                        .height(chartHeightDp)
                        .pointerInput(buckets, columnWidthDp) {
                            detectTapGestures { offset ->
                                val colWidthPx = columnWidthDp.toPx()
                                if (colWidthPx > 0f) {
                                    val index = (offset.x / colWidthPx).toInt().coerceIn(0, buckets.lastIndex)
                                    if (index in buckets.indices) {
                                        onSelectBucket(buckets[index])
                                    }
                                }
                            }
                        }
                ) {
                    val columnWidthPx = columnWidthDp.toPx()
                    val barWidthPx = 20.dp.toPx()
                    val xLabelHeight = 36.dp.toPx()
                    val valueReserve = 24.dp.toPx()
                    val chartTop = valueReserve
                    val chartBottom = size.height - xLabelHeight
                    val usableHeight = chartBottom - chartTop

                    // Draw subtle horizontal grid lines
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                    for (i in 1..3) {
                        val frac = i.toFloat() / 4f
                        val y = chartBottom - frac * usableHeight
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            pathEffect = dashEffect,
                            strokeWidth = 1f
                        )
                    }

                    // 1. Draw Selected Column Highlight & Bars
                    buckets.forEachIndexed { index, bucket ->
                        val colCenterX = index * columnWidthPx + columnWidthPx / 2f
                        val isSelected = bucket.id == currentSelection.id

                        // Draw selection highlight pill
                        if (isSelected) {
                            drawRoundRect(
                                color = selectedHighlightColor,
                                topLeft = Offset(index * columnWidthPx + 4.dp.toPx(), chartTop - 4.dp.toPx()),
                                size = Size(columnWidthPx - 8.dp.toPx(), usableHeight + 8.dp.toPx()),
                                cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                            )
                        }

                        // Determine bar amount
                        val barVal = bucket.amountFor(barType).toDouble()
                        val barHeight = ((barVal / maxAmount) * usableHeight * progress).toFloat()
                        val barLeft = colCenterX - barWidthPx / 2f
                        val barTop = chartBottom - barHeight

                        if (barHeight > 2.dp.toPx()) {
                            drawRoundRect(
                                color = if (isSelected) activeBarColor else activeBarColor.copy(alpha = 0.7f),
                                topLeft = Offset(barLeft, barTop),
                                size = Size(barWidthPx, barHeight),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                        }

                        // Draw Value label above bar
                        if (barVal > 0 && progress > 0.6f) {
                            val isBarSensitive = barType == TransactionTypeFilter.INCOME || barType == TransactionTypeFilter.INVESTMENT
                            val isBarMasked = isBarSensitive && AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
                            val compactVal = if (isBarMasked) AmountPrivacy.MASK else formatCompactValue(barVal, primaryCurrency)
                            val valMeasured = textMeasurer.measure(compactVal, valueLabelStyle)
                            val valX = colCenterX - valMeasured.size.width / 2f
                            val valY = (barTop - valMeasured.size.height - 2.dp.toPx()).coerceAtLeast(0f)
                            drawText(valMeasured, topLeft = Offset(valX, valY))
                        }

                        // Draw X-axis label
                        val labelMeasured = textMeasurer.measure(bucket.label, labelStyle)
                        val labelX = colCenterX - labelMeasured.size.width / 2f
                        val labelY = chartBottom + 6.dp.toPx()
                        drawText(labelMeasured, topLeft = Offset(labelX, labelY))
                    }

                    // 2. Draw Trend Lines & Dots (ALL typeFilter only)
                    lineSeriesList.forEach { series ->
                        val path = Path()
                        val points = mutableListOf<Offset>()

                        series.values.forEachIndexed { index, valDbl ->
                            val colCenterX = index * columnWidthPx + columnWidthPx / 2f
                            val height = ((valDbl / maxAmount) * usableHeight * progress).toFloat()
                            val nodeY = chartBottom - height
                            val point = Offset(colCenterX, nodeY)
                            points.add(point)

                            if (index == 0) {
                                path.moveTo(point.x, point.y)
                            } else {
                                path.lineTo(point.x, point.y)
                            }
                        }

                        if (points.size > 1 && progress > 0.4f) {
                            drawPath(
                                path = path,
                                color = series.color.copy(alpha = 0.85f),
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }

                        points.forEachIndexed { index, point ->
                            val isSelected = buckets[index].id == currentSelection.id
                            drawCircle(
                                color = if (isSelected) themeColors.surface else series.color,
                                radius = if (isSelected) 4.5.dp.toPx() else 3.dp.toPx(),
                                center = point
                            )
                            if (isSelected) {
                                drawCircle(
                                    color = series.color,
                                    radius = 4.5.dp.toPx(),
                                    center = point,
                                    style = Stroke(width = 2.dp.toPx())
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── 2. Legend ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(activeBarColor)
                )
                Text(
                    text = stringResource(labelResForType(barType)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            lineSeriesList.forEach { series ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(series.color)
                    )
                    Text(
                        text = stringResource(series.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ── 3. Selected Period Summary Card ──
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                val isIncomeMasked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)

                val displayedTypes = remember(isAll, barType, lineTypes) {
                    if (isAll) {
                        listOf(TransactionTypeFilter.EXPENSE, TransactionTypeFilter.INCOME)
                    } else {
                        listOf(barType) + lineTypes
                    }
                }

                // Header: Period title & Net difference badge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = currentSelection.fullLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    val hasIncome = TransactionTypeFilter.INCOME in displayedTypes
                    val spendType = displayedTypes.firstOrNull {
                        it == TransactionTypeFilter.EXPENSE || it == TransactionTypeFilter.SPENDING || it == TransactionTypeFilter.CREDIT
                    }
                    if (hasIncome && spendType != null) {
                        val incomeAmount = currentSelection.income
                        val spendAmount = currentSelection.amountFor(spendType)
                        val net = incomeAmount - spendAmount
                        val isPositive = net >= BigDecimal.ZERO
                        val netText = if (isIncomeMasked) AmountPrivacy.MASK else {
                            if (isPositive) "+${CurrencyFormatter.formatCurrency(net, primaryCurrency)}"
                            else CurrencyFormatter.formatCurrency(net, primaryCurrency)
                        }
                        Surface(
                            color = if (isIncomeMasked) MaterialTheme.colorScheme.surfaceVariant else if (isPositive) Color(0xFF4CAF50).copy(alpha = 0.15f) else MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = if (isIncomeMasked) Modifier.clickable(onClick = onUnlockIncome) else Modifier
                        ) {
                            Text(
                                text = netText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isIncomeMasked) MaterialTheme.colorScheme.onSurfaceVariant else if (isPositive) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                if (displayedTypes.size == 1) {
                    val singleType = displayedTypes.first()
                    val isMasked = (singleType == TransactionTypeFilter.INCOME || singleType == TransactionTypeFilter.INVESTMENT) && isIncomeMasked
                    val amt = currentSelection.amountFor(singleType)
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(labelResForType(singleType)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (isMasked) {
                                Spacer(modifier = Modifier.width(Spacing.xxs))
                                IconButton(onClick = onUnlockIncome, modifier = Modifier.size(16.dp)) {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = "Unlock",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(Spacing.xxs))
                        Text(
                            text = if (isMasked) AmountPrivacy.MASK
                            else CurrencyFormatter.formatCurrency(amt, primaryCurrency),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = colorForType(singleType, barColor)
                        )
                    }
                } else if (displayedTypes.size == 2) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        displayedTypes.forEach { type ->
                            val isMasked = (type == TransactionTypeFilter.INCOME || type == TransactionTypeFilter.INVESTMENT) && isIncomeMasked
                            val amt = currentSelection.amountFor(type)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = stringResource(labelResForType(type)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isMasked) {
                                        Spacer(modifier = Modifier.width(Spacing.xxs))
                                        IconButton(onClick = onUnlockIncome, modifier = Modifier.size(16.dp)) {
                                            Icon(
                                                imageVector = Icons.Default.Lock,
                                                contentDescription = "Unlock",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(Spacing.xxs))
                                Text(
                                    text = if (isMasked) AmountPrivacy.MASK
                                    else CurrencyFormatter.formatCurrency(amt, primaryCurrency),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = colorForType(type, barColor)
                                )
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        displayedTypes.chunked(2).forEach { rowTypes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                rowTypes.forEach { type ->
                                    val isMasked = (type == TransactionTypeFilter.INCOME || type == TransactionTypeFilter.INVESTMENT) && isIncomeMasked
                                    val amt = currentSelection.amountFor(type)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = stringResource(labelResForType(type)),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (isMasked) {
                                                Spacer(modifier = Modifier.width(Spacing.xxs))
                                                IconButton(onClick = onUnlockIncome, modifier = Modifier.size(16.dp)) {
                                                    Icon(
                                                        imageVector = Icons.Default.Lock,
                                                        contentDescription = "Unlock",
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(12.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(Spacing.xxs))
                                        Text(
                                            text = if (isMasked) AmountPrivacy.MASK
                                            else CurrencyFormatter.formatCurrency(amt, primaryCurrency),
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = colorForType(type, barColor)
                                        )
                                    }
                                }
                                if (rowTypes.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // Show Transactions Button
                FilledTonalButton(
                    onClick = {
                        onShowTransactions(currentSelection.startDate, currentSelection.endDate)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    if (isTransactionsTabVisible) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                        Spacer(modifier = Modifier.width(Spacing.xs))
                    }
                    Text(
                        text = stringResource(R.string.trends_show_transactions),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

private fun formatCompactValue(value: Double, currencyCode: String): String {
    if (AmountPrivacy.hidden) return AmountPrivacy.MASK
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
