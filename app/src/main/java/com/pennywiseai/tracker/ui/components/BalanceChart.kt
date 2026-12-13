package com.pennywiseai.tracker.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.presentation.analytics.MultiSeriesLine
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Animation duration and delays for the line chart.
 * - [LINE_ANIMATION_DURATION_MS]: Duration in milliseconds for the line stroke animation.
 * - [GRADIENT_ANIMATION_DELAY_MS]: Delay before starting the gradient fill below the line.
 * - [SERIES_DELAY_STEP_MS]: Delay between each series when multiple lines animate together.
 */
const val LINE_ANIMATION_DURATION_MS = 600
const val GRADIENT_ANIMATION_DELAY_MS = 250L
const val SERIES_DELAY_STEP_MS = 60L

private const val MIN_ZOOM = 1f
private const val ZOOM_STEP = 1.6f
private const val ZOOM_EPSILON = 1.01f
private const val Y_TICK_COUNT = 4
private const val X_TICK_COUNT = 4
private const val MAX_DOTS_IN_VIEWPORT = 60

data class BalancePoint(
    val timestamp: LocalDateTime,
    val balance: BigDecimal,
    val currency: String = "INR"
)

private data class ChartPoint(
    val balancePoint: BalancePoint,
    val epochMs: Long,
    val value: Double,
    val xNorm: Float
)

private data class PreparedSeries(
    val label: String?,
    val color: Color,
    val points: List<ChartPoint>,
    val fillAlpha: Float
)

private data class InspectedSeriesValue(
    val label: String?,
    val color: Color,
    val point: ChartPoint
)

@Composable
fun BalanceChart(
    primaryCurrency: String,
    balanceHistory: List<BalancePoint>,
    modifier: Modifier = Modifier,
    height: Int = 200,
    multiSeries: List<MultiSeriesLine>? = null,
    lineColor: Color? = null,
    lineLabel: String? = null,
    showTimeInTooltip: Boolean = true,
    curvedEdges: Boolean = false,
    smoothLargeDataset: Boolean = false,
    isAmountMasked: Boolean = false
) {
    val hasMultiSeries = !multiSeries.isNullOrEmpty() && multiSeries.any { it.points.isNotEmpty() }
    if (!hasMultiSeries && balanceHistory.isEmpty()) return

    val themeColors = MaterialTheme.colorScheme
    val chartLabel = PennyWiseText.chartLabel
    val textMeasurer = rememberTextMeasurer()

    val rawSeries = remember(hasMultiSeries, multiSeries, balanceHistory, lineColor, lineLabel, themeColors, smoothLargeDataset) {
        if (multiSeries != null && hasMultiSeries) {
            multiSeries
                .filter { it.points.isNotEmpty() }
                .map { series ->
                    Triple(series.label as String?, series.color, series.points.sortedBy { it.timestamp })
                }
        } else {
            val sorted = balanceHistory.sortedBy { it.timestamp }
            val processed = if (smoothLargeDataset) smoothBalanceData(sorted) else sorted
            listOf(Triple(lineLabel, lineColor ?: themeColors.primary, processed))
        }
    }

    if (rawSeries.isEmpty() || rawSeries.all { it.third.isEmpty() }) return

    val zoneId = remember { ZoneId.systemDefault() }
    val (preparedSeries, minEpochMs, maxEpochMs) = remember(rawSeries, zoneId) {
        val allEpochMs = rawSeries.flatMap { (_, _, pts) ->
            pts.map { it.timestamp.atZone(zoneId).toInstant().toEpochMilli() }
        }
        val minMs = allEpochMs.minOrNull() ?: 0L
        val maxMs = allEpochMs.maxOrNull() ?: 0L
        val spanMs = maxMs - minMs
        val isMulti = rawSeries.size > 1

        val prepared = rawSeries.map { (label, color, pts) ->
            val chartPoints = pts.mapIndexed { idx, pt ->
                val ms = pt.timestamp.atZone(zoneId).toInstant().toEpochMilli()
                val xNorm = when {
                    spanMs > 0L -> ((ms - minMs).toDouble() / spanMs.toDouble()).toFloat().coerceIn(0f, 1f)
                    pts.size > 1 -> idx.toFloat() / pts.lastIndex.toFloat()
                    else -> 0.5f
                }
                ChartPoint(
                    balancePoint = pt,
                    epochMs = ms,
                    value = pt.balance.toDouble(),
                    xNorm = xNorm
                )
            }
            PreparedSeries(
                label = label,
                color = color,
                points = chartPoints,
                fillAlpha = if (isMulti) 0.14f else 0.25f
            )
        }
        Triple(prepared, minMs, maxMs)
    }

    val totalPointCount = remember(preparedSeries) {
        preparedSeries.maxOfOrNull { it.points.size } ?: 0
    }
    val maxZoom = remember(totalPointCount) {
        (totalPointCount / 4f).coerceIn(8f, 40f)
    }

    var zoomScale by remember(preparedSeries) { mutableFloatStateOf(MIN_ZOOM) }
    var panFrac by remember(preparedSeries) { mutableFloatStateOf(0f) }
    var inspectedXNorm by remember(preparedSeries) { mutableStateOf<Float?>(null) }

    val viewSpan = (1f / zoomScale).coerceIn(1f / maxZoom, 1f)
    val viewStart = panFrac.coerceIn(0f, (1f - viewSpan).coerceAtLeast(0f))
    val viewEnd = (viewStart + viewSpan).coerceAtMost(1f)
    val isZoomed = zoomScale > ZOOM_EPSILON

    fun updateZoom(newZoom: Float, anchorFraction: Float = 0.5f) {
        val clampedZoom = newZoom.coerceIn(MIN_ZOOM, maxZoom)
        if (clampedZoom <= ZOOM_EPSILON) {
            zoomScale = MIN_ZOOM
            panFrac = 0f
            return
        }
        val anchorNorm = viewStart + anchorFraction.coerceIn(0f, 1f) * viewSpan
        val nextSpan = 1f / clampedZoom
        val nextStart = (anchorNorm - anchorFraction * nextSpan).coerceIn(0f, (1f - nextSpan).coerceAtLeast(0f))
        zoomScale = clampedZoom
        panFrac = nextStart
    }

    val revealAnim = remember(preparedSeries) { Animatable(0f) }
    LaunchedEffect(preparedSeries) {
        revealAnim.snapTo(0f)
        revealAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = LINE_ANIMATION_DURATION_MS, easing = EaseInOutCubic)
        )
    }
    val revealProgress = revealAnim.value

    // Compute Y bounds across points visible in [viewStart, viewEnd] (including boundary neighbors).
    val (yMin, yMax) = remember(preparedSeries, viewStart, viewEnd, isZoomed) {
        val visibleValues = mutableListOf<Double>()
        for (series in preparedSeries) {
            val pts = series.points
            if (pts.isEmpty()) continue
            var firstIdx = pts.indexOfFirst { it.xNorm >= viewStart }
            var lastIdx = pts.indexOfLast { it.xNorm <= viewEnd }
            if (firstIdx == -1) firstIdx = pts.lastIndex
            if (lastIdx == -1) lastIdx = 0
            val startBound = (firstIdx - 1).coerceAtLeast(0)
            val endBound = (lastIdx + 1).coerceAtMost(pts.lastIndex)
            if (startBound <= endBound) {
                for (i in startBound..endBound) {
                    visibleValues.add(pts[i].value)
                }
            }
        }
        val rawMin = visibleValues.minOrNull() ?: 0.0
        val rawMax = visibleValues.maxOrNull() ?: 0.0
        if (abs(rawMax - rawMin) < 1e-6) {
            when {
                rawMax > 0.0 -> 0.0 to (rawMax * 1.2)
                rawMax < 0.0 -> (rawMin * 1.2) to 0.0
                else -> 0.0 to 100.0
            }
        } else {
            val range = rawMax - rawMin
            val pad = range * 0.12
            val computedMin = if (rawMin >= 0.0 && (rawMin - pad <= 0.0 || (!isZoomed && rawMin < rawMax * 0.2))) {
                0.0
            } else {
                rawMin - pad
            }
            val computedMax = rawMax + pad
            computedMin to computedMax
        }
    }

    val yLabels = remember(yMin, yMax, primaryCurrency, isAmountMasked) {
        val step = (yMax - yMin) / Y_TICK_COUNT
        (0..Y_TICK_COUNT).map { i ->
            val v = yMin + i * step
            val text = if (isAmountMasked || AmountPrivacy.hidden) {
                AmountPrivacy.MASK
            } else {
                val prefix = if (v < -0.5) "-" else ""
                prefix + CurrencyFormatter.formatAbbreviated(abs(v), primaryCurrency)
            }
            v to text
        }
    }

    val yAxisAreaWidthPx = remember(yLabels, chartLabel, textMeasurer) {
        val maxLabelPx = yLabels.maxOfOrNull { (_, text) ->
            textMeasurer.measure(text, chartLabel).size.width
        } ?: 0
        maxLabelPx.toFloat()
    }

    val xTicks = remember(minEpochMs, maxEpochMs, viewStart, viewEnd, zoneId, AppDates.dateFormatStyle) {
        val spanMs = maxEpochMs - minEpochMs
        if (spanMs <= 0L) {
            val ts = LocalDateTime.ofInstant(Instant.ofEpochMilli(minEpochMs), zoneId)
            listOf(0.5f to ts.format(AppDates.dayMonthFormatter()))
        } else {
            val visStartMs = minEpochMs + (viewStart * spanMs).toLong()
            val visEndMs = minEpochMs + (viewEnd * spanMs).toLong()
            val visSpanMs = (visEndMs - visStartMs).coerceAtLeast(1L)
            val visSpanDays = visSpanMs / 86_400_000.0
            val formatter = when {
                visSpanDays >= 540.0 -> DateTimeFormatter.ofPattern("yyyy")
                visSpanDays >= 45.0 -> AppDates.pattern("MMM yy")
                visSpanDays >= 2.0 -> AppDates.dayMonthFormatter()
                else -> AppDates.pattern("h:mm a")
            }
            (0 until X_TICK_COUNT).map { i ->
                val frac = i.toFloat() / (X_TICK_COUNT - 1).toFloat()
                val ms = visStartMs + (frac * visSpanMs).toLong()
                val dt = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zoneId)
                frac to dt.format(formatter)
            }
        }
    }

    // Resolve inspected point(s) at inspectedXNorm
    val inspectedValues: List<InspectedSeriesValue> = remember(inspectedXNorm, preparedSeries) {
        val target = inspectedXNorm ?: return@remember emptyList()
        preparedSeries.mapNotNull { series ->
            val nearest = series.points.minByOrNull { abs(it.xNorm - target) } ?: return@mapNotNull null
            InspectedSeriesValue(series.label, series.color, nearest)
        }
    }
    val inspectedAnchorPoint = remember(inspectedValues, inspectedXNorm) {
        val target = inspectedXNorm ?: return@remember null
        inspectedValues.minByOrNull { abs(it.point.xNorm - target) }?.point
    }

    val gridColor = themeColors.onSurface.copy(alpha = 0.1f)
    val crosshairColor = themeColors.onSurfaceVariant
    val labelTextColor = themeColors.onSurfaceVariant
    val surfaceColor = themeColors.surface

    var plotWidthPx by remember { mutableFloatStateOf(1f) }
    var chartLeftOffsetPx by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        // ── Full-Width Reserved Header: Inspection Pill or Legend (never shrinks on zoom) ──
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(Dimensions.Component.chartHeaderHeight),
            contentAlignment = Alignment.CenterStart
        ) {
            if (inspectedAnchorPoint != null && inspectedValues.isNotEmpty()) {
                val dateText = remember(inspectedAnchorPoint, showTimeInTooltip, AppDates.dateFormatStyle) {
                    val dt = inspectedAnchorPoint.balancePoint.timestamp
                    if (showTimeInTooltip) {
                        dt.format(AppDates.dateTimeFormatter())
                    } else {
                        dt.format(AppDates.dateFormatter())
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = dateText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { inspectedXNorm = null },
                                modifier = Modifier.size(Dimensions.Icon.inline),
                                shapes = IconButtonDefaults.shapes()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.chart_dismiss_inspection),
                                    modifier = Modifier.size(Dimensions.Icon.small),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        ScrollableOverflowRow(modifier = Modifier.fillMaxWidth()) {
                            inspectedValues.forEach { entry ->
                                val amtText = if (isAmountMasked) {
                                    AmountPrivacy.MASK
                                } else {
                                    CurrencyFormatter.formatCurrency(
                                        entry.point.balancePoint.balance,
                                        entry.point.balancePoint.currency.ifBlank { primaryCurrency }
                                    )
                                }
                                Column(horizontalAlignment = Alignment.Start) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(Dimensions.Component.legendDot)
                                                .clip(CircleShape)
                                                .background(entry.color)
                                        )
                                        Text(
                                            text = entry.label ?: primaryCurrency,
                                            style = PennyWiseText.chartLabel,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(Spacing.xxs))
                                    Text(
                                        text = amtText,
                                        style = PennyWiseText.amountSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val labeledSeries = preparedSeries.filter { !it.label.isNullOrBlank() }
                if (labeledSeries.isNotEmpty()) {
                    ScrollableOverflowRow(modifier = Modifier.fillMaxWidth()) {
                        labeledSeries.forEach { series ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(Dimensions.Component.legendDot)
                                        .clip(CircleShape)
                                        .background(series.color)
                                )
                                Text(
                                    text = series.label!!,
                                    style = PennyWiseText.chartLabel,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── Dedicated Zoom Controls Row (separate from Legend/Pill so width never shrinks) ──
        if (totalPointCount > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)
                ) {
                    if (isZoomed) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable { updateZoom(MIN_ZOOM) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.chart_zoom_reset),
                                    modifier = Modifier.size(Dimensions.Icon.tiny),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "${((zoomScale * 10).roundToInt() / 10f)}x",
                                    style = PennyWiseText.chartLabel,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { updateZoom(zoomScale / ZOOM_STEP) },
                        enabled = isZoomed,
                        modifier = Modifier.size(Dimensions.Component.iconButton),
                        shapes = IconButtonDefaults.shapes()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Remove,
                            contentDescription = stringResource(R.string.chart_zoom_out),
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    }
                    IconButton(
                        onClick = { updateZoom(zoomScale * ZOOM_STEP) },
                        enabled = zoomScale < maxZoom - 0.05f,
                        modifier = Modifier.size(Dimensions.Component.iconButton),
                        shapes = IconButtonDefaults.shapes()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.chart_zoom_in),
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    }
                }
            }
        }

        // ── Interactive Canvas ──
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(preparedSeries, maxZoom) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            val downPos = firstDown.position
                            var isMultiTouch = false
                            var dragMode = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
                            var lastX = downPos.x
                            var totalDx = 0f
                            var totalDy = 0f

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) {
                                    // Pointer lifted without multi-touch or vertical scroll -> tap inspection
                                    if (!isMultiTouch && dragMode == 0) {
                                        val relX = ((lastX - chartLeftOffsetPx) / plotWidthPx).coerceIn(0f, 1f)
                                        val targetNorm = viewStart + relX * viewSpan
                                        val nearest = preparedSeries
                                            .flatMap { it.points }
                                            .minByOrNull { abs(it.xNorm - targetNorm) }
                                        if (nearest != null) {
                                            inspectedXNorm = nearest.xNorm
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                    break
                                }

                                if (pressed.size >= 2) {
                                    isMultiTouch = true
                                    dragMode = 1
                                    val zoomChange = event.calculateZoom()
                                    val centroid = event.calculateCentroid(useCurrent = true)
                                    val prevCentroid = event.calculateCentroid(useCurrent = false)
                                    val anchorFrac = if (centroid != Offset.Unspecified) {
                                        ((centroid.x - chartLeftOffsetPx) / plotWidthPx).coerceIn(0f, 1f)
                                    } else 0.5f

                                    if (zoomChange != 1f && !zoomChange.isNaN()) {
                                        updateZoom(zoomScale * zoomChange, anchorFrac)
                                    }
                                    if (centroid != Offset.Unspecified && prevCentroid != Offset.Unspecified && zoomScale > ZOOM_EPSILON) {
                                        val panDx = centroid.x - prevCentroid.x
                                        val deltaNorm = -(panDx / plotWidthPx) * (1f / zoomScale)
                                        val maxStart = (1f - 1f / zoomScale).coerceAtLeast(0f)
                                        panFrac = (panFrac + deltaNorm).coerceIn(0f, maxStart)
                                    }
                                    pressed.forEach { if (it.positionChanged()) it.consume() }
                                } else if (!isMultiTouch) {
                                    val change = pressed.first()
                                    val dx = change.position.x - lastX
                                    val dy = change.position.y - downPos.y
                                    totalDx = change.position.x - downPos.x
                                    totalDy = dy
                                    lastX = change.position.x

                                    if (dragMode == 0) {
                                        if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                                            dragMode = if (abs(totalDx) >= abs(totalDy)) 1 else 2
                                        }
                                    }

                                    if (dragMode == 2) {
                                        // Yield vertical scroll to parent LazyColumn
                                        break
                                    }

                                    if (dragMode == 1) {
                                        if (zoomScale > ZOOM_EPSILON) {
                                            // Horizontal drag pans when zoomed in
                                            val deltaNorm = -(dx / plotWidthPx) * (1f / zoomScale)
                                            val maxStart = (1f - 1f / zoomScale).coerceAtLeast(0f)
                                            panFrac = (panFrac + deltaNorm).coerceIn(0f, maxStart)
                                        } else {
                                            // Horizontal drag scrubs inspection when at 1x
                                            val relX = ((change.position.x - chartLeftOffsetPx) / plotWidthPx).coerceIn(0f, 1f)
                                            val targetNorm = viewStart + relX * viewSpan
                                            val nearest = preparedSeries
                                                .flatMap { it.points }
                                                .minByOrNull { abs(it.xNorm - targetNorm) }
                                            if (nearest != null) {
                                                inspectedXNorm = nearest.xNorm
                                            }
                                        }
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                            }
                        }
                    }
            ) {
                val yGapPx = Spacing.sm.toPx()
                val rightPadPx = Spacing.sm.toPx()
                val topPadPx = Spacing.sm.toPx()
                val xAxisReservePx = 28.dp.toPx()

                val chartLeft = yAxisAreaWidthPx + yGapPx
                val chartRight = (size.width - rightPadPx).coerceAtLeast(chartLeft + 1f)
                val chartTop = topPadPx
                val chartBottom = (size.height - xAxisReservePx).coerceAtLeast(chartTop + 1f)
                val plotWidth = (chartRight - chartLeft).coerceAtLeast(1f)
                val plotHeight = (chartBottom - chartTop).coerceAtLeast(1f)

                chartLeftOffsetPx = chartLeft
                plotWidthPx = plotWidth

                val yRange = (yMax - yMin).coerceAtLeast(1e-6)
                fun xForNorm(xNorm: Float): Float =
                    chartLeft + ((xNorm - viewStart) / viewSpan) * plotWidth
                fun yForVal(v: Double): Float =
                    chartBottom - (((v - yMin) / yRange).toFloat().coerceIn(0f, 1f)) * plotHeight

                // 1. Horizontal grid lines + Y-axis labels
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                val yLabelStyle = chartLabel.copy(color = labelTextColor, textAlign = TextAlign.End)
                yLabels.forEach { (value, text) ->
                    val y = yForVal(value)
                    drawLine(
                        color = gridColor,
                        start = Offset(chartLeft, y),
                        end = Offset(chartRight, y),
                        pathEffect = dashEffect,
                        strokeWidth = 1.dp.toPx()
                    )
                    val measured = textMeasurer.measure(text, yLabelStyle)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(
                            x = (yAxisAreaWidthPx - measured.size.width).coerceAtLeast(0f),
                            y = (y - measured.size.height / 2f).coerceIn(0f, chartBottom - measured.size.height)
                        )
                    )
                }

                // 2. Vertical grid lines + X-axis labels
                val xLabelStyle = chartLabel.copy(color = labelTextColor, textAlign = TextAlign.Center)
                xTicks.forEachIndexed { idx, (frac, text) ->
                    val x = chartLeft + frac * plotWidth
                    drawLine(
                        color = gridColor,
                        start = Offset(x, chartTop),
                        end = Offset(x, chartBottom),
                        pathEffect = dashEffect,
                        strokeWidth = 1.dp.toPx()
                    )
                    val measured = textMeasurer.measure(text, xLabelStyle)
                    val labelX = when (idx) {
                        0 -> x.coerceAtLeast(chartLeft)
                        xTicks.lastIndex -> (x - measured.size.width).coerceAtMost(chartRight - measured.size.width)
                        else -> (x - measured.size.width / 2f).coerceIn(chartLeft, chartRight - measured.size.width)
                    }
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(
                            x = labelX.coerceAtLeast(0f),
                            y = chartBottom + Spacing.xs.toPx()
                        )
                    )
                }

                // 3. Plot area (clipped horizontally so zoomed lines clip cleanly at axes)
                val revealRightX = chartLeft + plotWidth * revealProgress
                clipRect(left = chartLeft, top = 0f, right = revealRightX, bottom = chartBottom + 6.dp.toPx()) {
                    preparedSeries.forEach { series ->
                        val pts = series.points
                        if (pts.isEmpty()) return@forEach

                        // Slice visible range + 1 neighbor on each side for seamless clipping
                        val firstVis = pts.indexOfFirst { it.xNorm >= viewStart }.let {
                            if (it == -1) pts.lastIndex else (it - 1).coerceAtLeast(0)
                        }
                        val lastVis = pts.indexOfLast { it.xNorm <= viewEnd }.let {
                            if (it == -1) 0 else (it + 1).coerceAtMost(pts.lastIndex)
                        }

                        if (firstVis <= lastVis) {
                            val screenPoints = ArrayList<Offset>(lastVis - firstVis + 1)
                            for (i in firstVis..lastVis) {
                                val pt = pts[i]
                                screenPoints.add(Offset(xForNorm(pt.xNorm), yForVal(pt.value)))
                            }

                            if (screenPoints.size >= 2) {
                                val linePath = Path().apply {
                                    moveTo(screenPoints.first().x, screenPoints.first().y)
                                    if (curvedEdges) {
                                        for (i in 0 until screenPoints.lastIndex) {
                                            val p0 = screenPoints[i]
                                            val p1 = screenPoints[i + 1]
                                            val cx = (p0.x + p1.x) / 2f
                                            cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                                        }
                                    } else {
                                        for (i in 1..screenPoints.lastIndex) {
                                            lineTo(screenPoints[i].x, screenPoints[i].y)
                                        }
                                    }
                                }

                                val fillPath = Path().apply {
                                    addPath(linePath)
                                    lineTo(screenPoints.last().x, chartBottom)
                                    lineTo(screenPoints.first().x, chartBottom)
                                    close()
                                }
                                drawPath(
                                    path = fillPath,
                                    brush = Brush.verticalGradient(
                                        colors = listOf(series.color.copy(alpha = series.fillAlpha), Color.Transparent),
                                        startY = chartTop,
                                        endY = chartBottom
                                    )
                                )

                                drawPath(
                                    path = linePath,
                                    color = series.color,
                                    style = Stroke(
                                        width = 2.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }

                            // Draw dots when viewport density is clean (or single point)
                            val inViewportCount = (firstVis..lastVis).count {
                                pts[it].xNorm in viewStart..viewEnd
                            }
                            if (inViewportCount <= MAX_DOTS_IN_VIEWPORT || screenPoints.size == 1) {
                                val dotRadius = 3.5.dp.toPx()
                                val haloWidth = 2.dp.toPx()
                                screenPoints.forEach { pt ->
                                    drawCircle(
                                        color = surfaceColor,
                                        radius = dotRadius + haloWidth / 2f,
                                        center = pt
                                    )
                                    drawCircle(
                                        color = series.color,
                                        radius = dotRadius,
                                        center = pt
                                    )
                                }
                            }
                        }
                    }

                    // 4. Inspected crosshair & highlighted dot(s)
                    if (inspectedAnchorPoint != null) {
                        val crossX = xForNorm(inspectedAnchorPoint.xNorm)
                        if (crossX in chartLeft..chartRight) {
                            drawLine(
                                color = crosshairColor.copy(alpha = 0.6f),
                                start = Offset(crossX, chartTop),
                                end = Offset(crossX, chartBottom),
                                pathEffect = dashEffect,
                                strokeWidth = 1.5.dp.toPx()
                            )
                        }
                        inspectedValues.forEach { entry ->
                            val ptX = xForNorm(entry.point.xNorm)
                            val ptY = yForVal(entry.point.value)
                            if (ptX in chartLeft..chartRight) {
                                drawCircle(
                                    color = surfaceColor,
                                    radius = 6.dp.toPx(),
                                    center = Offset(ptX, ptY)
                                )
                                drawCircle(
                                    color = entry.color,
                                    radius = 4.5.dp.toPx(),
                                    center = Offset(ptX, ptY)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScrollableOverflowRow(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (scrollState.canScrollBackward) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(Dimensions.Icon.small)
                    .clickable {
                        scope.launch {
                            scrollState.animateScrollTo((scrollState.value - 180).coerceAtLeast(0))
                        }
                    }
            )
            Spacer(modifier = Modifier.width(Spacing.xxs))
        }
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
        if (scrollState.canScrollForward) {
            Spacer(modifier = Modifier.width(Spacing.xxs))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(Dimensions.Icon.small)
                    .clickable {
                        scope.launch {
                            scrollState.animateScrollTo((scrollState.value + 180).coerceAtMost(scrollState.maxValue))
                        }
                    }
            )
        }
    }
}

/**
 * Smooth balance data to reduce noise in the chart when explicitly requested.
 * Applies time-based aggregation and moving average smoothing.
 */
private fun smoothBalanceData(
    balanceHistory: List<BalancePoint>,
    maxPoints: Int = 50
): List<BalancePoint> {
    if (balanceHistory.size <= maxPoints) {
        return balanceHistory
    }

    val timeSpan = balanceHistory.last().timestamp.toLocalDate()
        .toEpochDay() - balanceHistory.first().timestamp.toLocalDate().toEpochDay()

    val intervalDays = maxOf(1, (timeSpan / maxPoints).toInt())

    val groupedData = balanceHistory.groupBy { point ->
        val dayIndex = (point.timestamp.toLocalDate().toEpochDay() -
            balanceHistory.first().timestamp.toLocalDate().toEpochDay()) / intervalDays
        dayIndex
    }

    return groupedData.map { (_, group) ->
        val avgBalance = group.map { it.balance }.reduce { acc, balance -> acc + balance } /
            BigDecimal(group.size.toLong())
        val middleIndex = group.size / 2
        val representativePoint = group[middleIndex]

        BalancePoint(
            timestamp = representativePoint.timestamp,
            balance = avgBalance,
            currency = representativePoint.currency
        )
    }.sortedBy { it.timestamp }
}
