package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import com.pennywiseai.tracker.ui.components.dimmedMark
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.readableOn
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.atan2

private const val SELECTED_SLICE_SCALE = 1.06f
private const val FULL_CIRCLE = 360f
private const val TOP = -90f

internal data class DonutArc(val slice: DonutSlice, val startDegrees: Float, val endDegrees: Float)

internal fun donutArcs(slices: List<DonutSlice>): List<DonutArc> {
    val positive = slices.filter { it.amount.signum() > 0 }
    val total = positive.fold(BigDecimal.ZERO) { sum, slice -> sum + slice.amount }
    var end = 0f
    var cumulative = BigDecimal.ZERO
    return positive.map { slice ->
        val start = end
        cumulative += slice.amount
        end = cumulative.divide(total, MathContext.DECIMAL64).toFloat() * FULL_CIRCLE
        DonutArc(slice, start, end)
    }
}

/** Offset from the ring's centre. Drawing and taps share the same clockwise sectors in RTL. */
internal fun donutSliceAt(
    arcs: List<DonutArc>,
    offset: Offset,
    radius: Float,
    touchWidth: Float
): DonutSlice? {
    val distance = offset.getDistance()
    if (distance == 0f || distance !in (radius - touchWidth / 2)..(radius + touchWidth / 2)) return null
    val angle = (Math.toDegrees(atan2(offset.y, offset.x).toDouble()) - TOP + FULL_CIRCLE) % FULL_CIRCLE
    return arcs.firstOrNull { angle >= it.startDegrees && angle < it.endDegrees }?.slice?.takeIf { it.selectable }
}

internal fun Color.donutBaseOn(surface: Color): Color =
    compositeOver(surface).readableOn(listOf(surface), GRAPHIC_CONTRAST)

@Composable
internal fun DonutRing(
    slices: List<DonutSlice>,
    selectedKey: String?,
    diameter: Dp,
    surface: Color,
    summary: String,
    active: Boolean,
    onTap: (DonutSlice) -> Unit
) {
    val arcs = remember(slices) { donutArcs(slices) }
    val onTapLatest by rememberUpdatedState(onTap)
    val motion = MaterialTheme.motionScheme
    val appearance = arcs.map { arc ->
        key(arc.slice.key, arc.slice.selectable) {
            val selected = arc.slice.selectable && arc.slice.key == selectedKey
            val base = remember(arc.slice.color, surface) { arc.slice.color.donutBaseOn(surface) }
            val dimmed = remember(base, surface) { base.dimmedMark(surface) }
            val color = animateColorAsState(
                targetValue = if (selectedKey == null || selected) base else dimmed,
                animationSpec = motion.fastEffectsSpec(),
                label = "donut_slice_color"
            )
            val scale = animateFloatAsState(
                targetValue = if (selected) SELECTED_SLICE_SCALE else 1f,
                animationSpec = motion.fastEffectsSpec(),
                label = "donut_slice_scale"
            )
            color to scale
        }
    }
    val hitWidth = Dimensions.Component.minTouchTarget
    val ringWidth = Dimensions.Component.insightsDonutRing
    Canvas(
        modifier = Modifier
            .size(diameter + hitWidth)
            .then(
                if (active && diameter > ringWidth) Modifier.pointerInput(arcs, diameter) {
                    val radius = (diameter - ringWidth).toPx() / 2
                    detectTapGestures { point ->
                        val center = Offset(size.width / 2f, size.height / 2f)
                        donutSliceAt(arcs, point - center, radius, hitWidth.toPx())?.let(onTapLatest)
                    }
                } else Modifier
            )
            .sweepIn()
            .clearAndSetSemantics { contentDescription = summary }
    ) {
        val stroke = ringWidth.toPx()
        val radius = (diameter.toPx() - stroke) / 2
        if (radius <= 0f) return@Canvas
        arcs.forEachIndexed { index, arc ->
            val (color, scale) = appearance[index]
            val scaled = radius * scale.value
            drawArc(
                color = color.value,
                startAngle = TOP + arc.startDegrees,
                sweepAngle = arc.endDegrees - arc.startDegrees,
                useCenter = false,
                topLeft = center - Offset(scaled, scaled),
                size = Size(scaled * 2, scaled * 2),
                style = Stroke(width = stroke)
            )
        }
    }
}
