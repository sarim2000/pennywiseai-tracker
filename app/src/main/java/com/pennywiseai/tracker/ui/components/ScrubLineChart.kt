package com.pennywiseai.tracker.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.readableOn
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** How strongly the area under the line is tinted where it meets the line; it fades to nothing at the axis. */
private const val SCRUB_AREA_ALPHA = 0.2f

/**
 * A line chart of [values] (and an optional dashed [comparison], such as a budget's even pace)
 * that the user reads point by point: a tap picks the nearest point, a sideways drag scrubs
 * through them, the pinned point tapped again clears it. Always a real point, never a value
 * between two. Time runs in the reading direction, right to left in RTL.
 *
 * The caller owns the selection ([selectedIndex], [onSelect]) and shows what it means; a null
 * [onSelect] makes the chart passive (one fading out, say). A vertical drag is left to the
 * list around it.
 *
 * @param yLabel an axis tick, e.g. `CurrencyFormatter.formatAbbreviated` in the values' currency.
 * @param xLabel a point's label under the axis; null for no labels.
 * @param contentDescription a short summary for TalkBack, masked like any amount.
 * @param card what the chart sits on: the line, rule and rings are worked out against it.
 */
@Composable
internal fun ScrubLineChart(
    values: List<Double>,
    selectedIndex: Int?,
    onSelect: ((Int?) -> Unit)?,
    yLabel: (Double) -> String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    xLabel: ((Int) -> String)? = null,
    comparison: List<Double>? = null,
    lineColor: Color = MaterialTheme.colorScheme.primary,
    comparisonColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    card: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    height: Dp = Dimensions.Component.trendChartHeight
) {
    if (values.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val marks = remember(lineColor, colors.onSurfaceVariant, comparisonColor, card) {
        scrubChartColors(lineColor, colors.onSurfaceVariant, comparisonColor, card)
    }
    val selectedColor = colors.primary.readableOn(listOf(card), GRAPHIC_CONTRAST)
    val gridColor = colors.onSurface.copy(alpha = GRID_ALPHA)
    val labelStyle = PennyWiseText.chartLabel.copy(color = colors.onSurfaceVariant)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val count = values.size
    val heightWithLabels = with(density) {
        maxOf(height, height + (labelStyle.lineHeight.toPx() - labelStyle.lineHeight.value.dp.toPx()).toDp() * 3)
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val layout = remember(canvasSize, values, comparison, labelStyle, density, rtl, yLabel, xLabel, textMeasurer) {
        if (canvasSize.width == 0 || canvasSize.height == 0) {
            null
        } else with(density) {
            val all = values + comparison.orEmpty()
            val lineHeight = textMeasurer.measure("0", labelStyle).size.height.toFloat()
            val xLabelsHeight = if (xLabel != null) lineHeight + Spacing.sm.toPx() else 0f
            val dot = (Dimensions.Component.chartSelectedPointRadius + Dimensions.Component.chartSelectionRing).toPx()
            val top = maxOf(dot, lineHeight / 2)
            val bottom = canvasSize.height - xLabelsHeight - maxOf(dot, lineHeight / 2)
            val maxTicks = ((bottom - top) / (lineHeight * 2)).toInt().coerceIn(2, MAX_Y_TICKS)
            val ticks = niceAxis(all.min(), all.max(), maxTicks)
            val yTexts = ticks.map { textMeasurer.measure(yLabel(it), labelStyle) }
            val yLabelWidth = yTexts.maxOf { it.size.width }.toFloat()
            val plot = PlotX(
                width = canvasSize.width.toFloat(),
                start = yLabelWidth + Spacing.sm.toPx() + dot,
                end = dot,
                count = count,
                rtl = rtl
            )
            val xTicks = xLabel?.let { label ->
                val gap = Spacing.sm.toPx()
                // Try fewer ticks if wide labels would overlap, especially at larger font sizes.
                (minOf(count, MAX_X_LABELS) downTo 1).firstNotNullOf { limit ->
                    val candidates = xTickIndices(count, limit).map { index ->
                        val text = textMeasurer.measure(label(index), labelStyle)
                        XTick(index, text, plot.labelLeft(index, text.size.width))
                    }.sortedBy { it.left }
                    candidates.takeIf { ticks ->
                        ticks.zipWithNext().all { (a, b) -> a.left + a.text.size.width + gap <= b.left }
                    }
                }
            }.orEmpty()
            ScrubLayout(plot, top, bottom, ticks.first(), ticks.last(), ticks.zip(yTexts), yLabelWidth, xTicks)
        }
    }

    val animate = rememberAnimationsEnabled()
    val reveal = remember { Animatable(if (animate) 0f else 1f) }
    val revealSpec = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    LaunchedEffect(values, animate) {
        if (animate) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, revealSpec)
        } else {
            reveal.snapTo(1f)
        }
    }

    val current by rememberUpdatedState(selectedIndex)
    val select by rememberUpdatedState(onSelect)
    val shown by rememberUpdatedState(layout)
    val tick by rememberUpdatedState(rememberSelectionHaptic())
    val gestures = if (onSelect == null) Modifier else Modifier
        .pointerInput(values, comparison) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val plot = shown?.x ?: return@awaitEachGesture
                val slop = viewConfiguration.touchSlop
                var scrubbing = false
                var last = current

                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                    val index = plot.indexAt(change.position.x)

                    if (change.changedToUp()) {
                        if (!scrubbing) {
                            change.consume()
                            tick()
                            select?.invoke(toggledSelection(last, index))
                        }
                        break
                    }

                    if (!scrubbing) {
                        val delta = change.position - down.position
                        if (abs(delta.y) >= slop && abs(delta.y) >= abs(delta.x)) break
                        scrubbing = abs(delta.x) >= slop
                    }
                    if (scrubbing) {
                        change.consume()
                        if (index != last) {
                            last = index
                            tick()
                            select?.invoke(index)
                        }
                    } else {
                        // A parent can consume the movement later in the Main pass.
                        awaitPointerEvent(PointerEventPass.Final)
                        if (change.isConsumed) break
                    }
                }
            }
        }

    val previousPoint = stringResource(R.string.line_chart_previous_point)
    val nextPoint = stringResource(R.string.line_chart_next_point)
    val clearPoint = stringResource(R.string.chart_selection_clear)
    val pointActions = if (onSelect == null) emptyList() else buildList {
        fun action(label: String, index: Int?) = CustomAccessibilityAction(label) {
            tick()
            onSelect(index)
            true
        }
        if (selectedIndex != null && selectedIndex > 0) {
            add(action(previousPoint, selectedIndex - 1))
        }
        val next = selectedIndex?.plus(1) ?: 0
        if (next in values.indices) add(action(nextPoint, next))
        if (selectedIndex != null) add(action(clearPoint, null))
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(heightWithLabels)
            .onSizeChanged { canvasSize = it }
            .semantics {
                if (onSelect == null) hideFromAccessibility()
                else {
                    this.contentDescription = contentDescription
                    customActions = pointActions
                }
            }
            .then(gestures)
    ) {
        val frame = layout ?: return@Canvas
        drawGrid(frame, gridColor)
        val progress = reveal.value.coerceIn(0f, 1f)
        val (revealLeft, revealRight) = frame.x.revealed(progress)
        clipRect(left = revealLeft, top = 0f, right = revealRight, bottom = size.height) {
            if (values.size >= 2) {
                val line = linePath(values, frame)
                val area = Path().apply {
                    addPath(line)
                    lineTo(frame.x.xOf(values.lastIndex), frame.bottom)
                    lineTo(frame.x.xOf(0), frame.bottom)
                    close()
                }
                drawPath(
                    path = area,
                    brush = Brush.verticalGradient(
                        listOf(marks.line.copy(alpha = SCRUB_AREA_ALPHA), Color.Transparent),
                        startY = frame.yOf(values.max()),
                        endY = frame.bottom
                    )
                )
                drawPath(line, marks.line, style = Stroke(width = Dimensions.Component.chartLineWidth.toPx()))
                comparison?.takeIf { it.size >= 2 }?.let { pace ->
                    drawPath(
                        path = linePath(pace, frame, curved = false),
                        color = marks.comparison,
                        style = Stroke(
                            width = Dimensions.Component.dividerThicknessEmphasis.toPx(),
                            pathEffect = PathEffect.dashPathEffect(
                                floatArrayOf(Spacing.sm.toPx(), Spacing.xs.toPx() + Spacing.xxs.toPx())
                            )
                        )
                    )
                }
            }
            val pointRadius = Dimensions.Component.chartPointRadius.toPx()
            // Dots only where they stand apart; a dense series reads as a line.
            if (values.size == 1 || frame.x.step >= pointRadius * POINT_SPACING) {
                values.indices.forEach { i ->
                    drawCircle(marks.line, pointRadius, Offset(frame.x.xOf(i), frame.yOf(values[i])))
                }
            }
        }
        selectedIndex?.takeIf { it in 0 until count }?.let { i ->
            val x = frame.x.xOf(i)
            drawLine(
                color = marks.rule,
                start = Offset(x, frame.top),
                end = Offset(x, frame.bottom),
                strokeWidth = Dimensions.Component.dividerThicknessEmphasis.toPx()
            )
            comparison?.getOrNull(i)?.let { drawSelectedDot(Offset(x, frame.yOf(it)), marks.comparison, card) }
            values.getOrNull(i)?.let { drawSelectedDot(Offset(x, frame.yOf(it)), selectedColor, card) }
        }
        frame.xTicks.forEach { (_, text, left) ->
            drawText(text, topLeft = Offset(left, size.height - text.size.height))
        }
    }
}

private fun DrawScope.drawGrid(frame: ScrubLayout, gridColor: Color) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(Spacing.xs.toPx(), Spacing.xs.toPx()))
    val stroke = Dimensions.Component.dividerThickness.toPx()
    val plotLeft = frame.x.left
    val plotRight = frame.x.right
    frame.yTicks.forEach { (value, text) ->
        val y = frame.yOf(value)
        drawLine(gridColor, Offset(plotLeft, y), Offset(plotRight, y), stroke, pathEffect = dash)
        // At the start edge, against the plot: right-aligned in LTR, left-aligned in RTL.
        val left = if (frame.x.rtl) size.width - frame.yLabelWidth else frame.yLabelWidth - text.size.width
        drawText(text, topLeft = Offset(left, y - text.size.height / 2f))
    }
    frame.xTicks.forEach { (i, _) ->
        val x = frame.x.xOf(i)
        drawLine(gridColor, Offset(x, frame.top), Offset(x, frame.bottom), stroke, pathEffect = dash)
    }
}

/** A point picked out: a ring of [card] around a dot of [color], so it stands off the line it sits on. */
private fun DrawScope.drawSelectedDot(center: Offset, color: Color, card: Color) {
    val radius = Dimensions.Component.chartSelectedPointRadius.toPx()
    drawCircle(card, radius + Dimensions.Component.chartSelectionRing.toPx(), center)
    drawCircle(color, radius, center)
}

/** A smooth line through every point. Its curves never rise or dip past the two points they join. */
private fun linePath(values: List<Double>, frame: ScrubLayout, curved: Boolean = true): Path = Path().apply {
    values.forEachIndexed { i, value ->
        val x = frame.x.xOf(i)
        val y = frame.yOf(value)
        if (i == 0) {
            moveTo(x, y)
        } else if (curved) {
            val prevX = frame.x.xOf(i - 1)
            val prevY = frame.yOf(values[i - 1])
            val midX = (prevX + x) / 2f
            cubicTo(midX, prevY, midX, y, x, y)
        } else {
            lineTo(x, y)
        }
    }
}

private class ScrubLayout(
    val x: PlotX,
    val top: Float,
    val bottom: Float,
    val lo: Double,
    val hi: Double,
    val yTicks: List<Pair<Double, TextLayoutResult>>,
    val yLabelWidth: Float,
    val xTicks: List<XTick>
) {
    fun yOf(value: Double): Float = bottom - ((value - lo) / (hi - lo)).toFloat() * (bottom - top)
}

private data class XTick(val index: Int, val text: TextLayoutResult, val left: Float)

/**
 * Where a chart's [count] points sit across its [width], [start] in from the reading-start
 * edge and [end] in from the other. Drawing ([xOf]) and touch ([indexAt]) both go through it,
 * so a touch lands on the point drawn under it, in RTL too, where time runs right to left.
 */
@Immutable
internal data class PlotX(
    val width: Float,
    val start: Float,
    val end: Float,
    val count: Int,
    val rtl: Boolean
) {
    private val inset: Float get() = start.coerceAtMost((width - end).coerceAtLeast(0f))
    private val span: Float get() = (width - inset - end).coerceAtLeast(0f)
    val left: Float get() = if (rtl) end else inset
    val right: Float get() = if (rtl) width - inset else width - end

    fun labelLeft(index: Int, labelWidth: Int): Float =
        (xOf(index) - labelWidth / 2f).coerceIn(0f, (width - labelWidth).coerceAtLeast(0f))

    /** The gap between two neighbouring points; the whole span for a lone point. */
    val step: Float get() = if (count <= 1) span else span / (count - 1)

    fun xOf(index: Int): Float {
        val fromStart = if (count <= 1) inset + span / 2 else inset + step * index
        return if (rtl) width - fromStart else fromStart
    }

    /** The point nearest [x] across the chart, wherever along its height the touch is. */
    fun indexAt(x: Float): Int {
        if (count <= 1 || step <= 0f) return 0
        val fromStart = if (rtl) width - x else x
        return ((fromStart - inset) / step).roundToInt().coerceIn(0, count - 1)
    }

    /** The left and right of the part drawn so far, growing from the reading-start edge. */
    fun revealed(progress: Float): Pair<Float, Float> {
        val edge = inset + (width - inset) * progress
        return if (rtl) width - edge to width else 0f to edge
    }
}

/**
 * Up to [maxLabels] of [count] points to label. Use both endpoints when there is room,
 * and the last point when only one label fits.
 */
internal fun xTickIndices(count: Int, maxLabels: Int): List<Int> {
    if (count <= 0) return emptyList()
    if (count == 1 || maxLabels <= 1) return listOf(count - 1)
    val labels = maxLabels.coerceAtMost(MAX_X_LABELS)
    if (count <= labels) return (0 until count).toList()
    return (0 until labels).map { (it * (count - 1).toDouble() / (labels - 1)).roundToInt() }.distinct()
}

/**
 * Axis ticks covering [min]..[max] and zero, at a round step (1, 2, 2.5 or 5 times a power of
 * ten, never under 1). With only two slots for mixed signs, use the two rounded bounds.
 */
internal fun niceAxis(min: Double, max: Double, maxTicks: Int): List<Double> {
    val lo = minOf(0.0, min)
    var hi = maxOf(0.0, max)
    if (hi - lo < 1.0) hi = lo + 1.0
    val intervals = (maxTicks - 1).coerceAtLeast(1)
    if (intervals == 1 && lo < 0 && hi > 0) return listOf(floor(lo), ceil(hi))
    val raw = (hi - lo) / intervals
    var magnitude = 10.0.pow(floor(log10(raw)))
    while (true) {
        for (factor in NICE_STEPS) {
            val step = maxOf(1.0, factor * magnitude)
            val first = floor(lo / step) * step
            val last = ceil(hi / step) * step
            val n = ((last - first) / step).roundToInt()
            if (n <= intervals) return (0..n).map { first + it * step }.map { if (abs(it) < step / 1e6) 0.0 else it }
        }
        magnitude *= 10
    }
}

/** A line chart's marks on [card]: the line and the selection rule, each at least 3:1. */
@Immutable
internal data class ScrubChartColors(val line: Color, val rule: Color, val comparison: Color)

internal fun scrubChartColors(line: Color, rule: Color, comparison: Color, card: Color): ScrubChartColors {
    val primary = line.readableOn(listOf(card), GRAPHIC_CONTRAST)
    val backgrounds = listOf(card, primary.copy(alpha = SCRUB_AREA_ALPHA).compositeOver(card))
    return ScrubChartColors(
        line = primary,
        rule = rule.readableOn(backgrounds, GRAPHIC_CONTRAST),
        comparison = comparison.readableOn(backgrounds, GRAPHIC_CONTRAST)
    )
}

private const val GRID_ALPHA = 0.1f
private const val MAX_Y_TICKS = 5
private const val MAX_X_LABELS = 4

/** How many dot radii apart points must be for each to get a dot. */
private const val POINT_SPACING = 4f

private val NICE_STEPS = doubleArrayOf(1.0, 2.0, 2.5, 5.0)
