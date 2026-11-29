package com.pennywiseai.tracker.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.repository.GoalProgress
import com.pennywiseai.tracker.domain.goals.GOAL_MILESTONES
import com.pennywiseai.tracker.domain.goals.percent
import com.pennywiseai.tracker.domain.goals.ratioOf
import com.pennywiseai.tracker.ui.animations.animateMeterFraction
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.bestInk
import com.pennywiseai.tracker.ui.theme.neutralSurfaces
import com.pennywiseai.tracker.ui.theme.readableOn
import com.pennywiseai.tracker.utils.AmountPrivacy
import kotlinx.coroutines.flow.first
import java.math.BigDecimal

/**
 * Circular progress in the goal's colour over a neutral track. [content] sits in
 * the middle and gets the whole percent read off the animated sweep, so the
 * number and the arc move together.
 *
 * [addedFrom] is what was saved just before the user's own Add money, in the
 * goal's currency. The larger wavy ring emphasizes the change by tinting
 * the fill as it settles. The small ring separates the newly added portion.
 * [onAddedSettled] fires once the effect finishes.
 *
 * [milestones] dots the ring at 25, 50 and 75%: in contrasting ink once the
 * sweep on screen has passed one, on the track while it's still ahead.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GoalRing(
    progress: GoalProgress,
    size: Dp,
    stroke: Dp,
    modifier: Modifier = Modifier,
    addedFrom: BigDecimal? = null,
    onAddedSettled: () -> Unit = {},
    announceProgress: Boolean = true,
    /** The fill behind the ring when it isn't a neutral surface (a selected row's secondaryContainer). */
    containerColor: Color? = null,
    milestones: Boolean = false,
    content: @Composable (percent: Int) -> Unit,
) {
    // Effects specs throughout: a progress arc never bounces past its value.
    val target = progress.ratioOf(progress.saved)
    // The big ring fills from empty once; the small ones sit in rows and start settled.
    val animated by animateMeterFraction(
        target,
        MaterialTheme.motionScheme.slowEffectsSpec(),
        fillIn = size >= Dimensions.Component.minTouchTarget,
    )
    val percent = ringPercent(animated, target, progress.percent())

    // 1 while the added segment stands apart, easing to 0 as it joins the ring.
    val emphasis = remember { Animatable(0f) }
    val fromRatio = addedFrom?.let(progress::ratioOf)
    val settleSpec = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    val currentTarget by rememberUpdatedState(target)
    val currentSaved by rememberUpdatedState(progress.saved)
    val currentOnSettled by rememberUpdatedState(onAddedSettled)
    LaunchedEffect(addedFrom) {
        val from = addedFrom ?: return@LaunchedEffect
        emphasis.snapTo(1f)
        // The save and the new total can arrive in either order: wait for the
        // total to pass the old one and the sweep to reach it, then settle once.
        // Compares money, not the 4-dp ratio: a small Add can leave the ratio unchanged.
        snapshotFlow { currentSaved > from && animated == currentTarget }.first { it }
        emphasis.animateTo(0f, settleSpec)
        currentOnSettled()
    }

    if (AmountPrivacy.hidden) return

    val scheme = MaterialTheme.colorScheme
    val goalColor = progress.goal.color.toColorOr(scheme.primary)
    // Remembered: the sweep and the emphasis recompose this every frame while they run.
    val (meter, faded, aheadInk) = remember(goalColor, containerColor, scheme) {
        // The user picked the goal's colour, so it stays; the track moves until the ring reads
        // on it at 3:1, as the meters do. [containerColor] replaces the neutral surfaces when
        // the ring sits on a coloured row.
        val cards = containerColor?.let { listOf(it) } ?: scheme.neutralSurfaces
        val meter = readableMeterColors(goalColor, scheme.surfaceContainerHighest, cards, scheme.surfaceContainerHighest, keepColor = true)
        // The emphasis fades the ring toward the track, as an opaque colour still at 3:1 on that
        // track: a translucent stroke fell to 1.8:1 for yellow.
        val onTrack = cards.map { meter.track.compositeOver(it) }
        val faded = meter.indicator.copy(alpha = Dimensions.Alpha.medium).compositeOver(meter.track)
            .readableOn(onTrack, GRAPHIC_CONTRAST)
        // An upcoming milestone dot sits on the track, which a pale goal colour darkens.
        Triple(meter, faded, scheme.onSurfaceVariant.readableOn(onTrack, GRAPHIC_CONTRAST))
    }
    val track = meter.track
    val color = meter.indicator
    val description = stringResource(R.string.goals_ring_description, progress.percent())
    Box(
        modifier = modifier.size(size).clearAndSetSemantics { if (announceProgress) contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (size >= Dimensions.Component.minTouchTarget) {
            val ringStroke = Stroke(with(LocalDensity.current) { stroke.toPx() }, cap = StrokeCap.Round)
            CircularWavyProgressIndicator(
                progress = { animated.coerceIn(0f, 1f) },
                modifier = Modifier.size(size),
                color = lerp(color, faded, emphasis.value),
                trackColor = track,
                stroke = ringStroke,
                trackStroke = ringStroke,
                waveSpeed = Spacing.none,
            )
        } else Canvas(Modifier.size(size)) {
            val width = stroke.toPx()
            val inset = width / 2
            val arcSize = androidx.compose.ui.geometry.Size(this.size.width - width, this.size.height - width)
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            fun arc(c: Color, from: Float, sweep: Float) =
                drawArc(c, -90f + from, sweep, false, topLeft, arcSize, style = Stroke(width, cap = StrokeCap.Round))
            drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(width))
            val end = animated.coerceAtMost(1f)
            val start = fromRatio?.coerceAtMost(1f)
            val e = emphasis.value
            if (start == null || e == 0f || end <= start) {
                if (end > 0f) arc(color, 0f, 360f * end)
            } else {
                if (start > 0f) arc(lerp(color, faded, e), 0f, 360f * start)
                // Round caps reach half the stroke past each end, so the gap clears both before it shows.
                val gap = if (start > 0f) e * Math.toDegrees(((width + Spacing.xs.toPx()) / (arcSize.width / 2)).toDouble()).toFloat() else 0f
                val sweep = 360f * (end - start) - gap
                if (sweep > 0f) arc(color, 360f * start + gap, sweep)
            }
        }
        if (milestones) {
            val reachedInk = color.bestInk()
            Canvas(Modifier.size(size)) {
                // Clockwise from the top like the sweep (not mirrored in RTL either). An ahead dot
                // sits on the track's centre line. The wavy fill's crests reach that line but its
                // troughs dip about half a stroke inside it, and where they fall depends on the
                // wave's phase, so a reached dot sits a quarter stroke in to stay on the fill.
                val trackRadius = (this.size.minDimension - stroke.toPx()) / 2
                val dot = Dimensions.Component.goalRingMilestoneDot.toPx() / 2
                GOAL_MILESTONES.forEach { milestone ->
                    val at = milestone / 100f
                    val reached = animated >= at
                    val radius = if (reached) trackRadius - stroke.toPx() / 4 else trackRadius
                    val angle = Math.toRadians(360.0 * at - 90.0)
                    drawCircle(
                        color = if (reached) reachedInk else aheadInk,
                        radius = dot,
                        center = center + androidx.compose.ui.geometry.Offset(
                            (radius * kotlin.math.cos(angle)).toFloat(),
                            (radius * kotlin.math.sin(angle)).toFloat(),
                        ),
                    )
                }
            }
        }
        content(percent)
    }
}

/**
 * The ring's centre label while its sweep animates toward [target] (a [ratioOf]):
 * read off the same [animated] ratio, and exactly [percent] once it lands (or, heading
 * past 100%, once the ring is full, so it doesn't tick on), so the float never shows 28%
 * for 29%.
 */
fun ringPercent(animated: Float, target: Float, percent: Int): Int =
    if (animated == target || (animated >= 1f && target >= 1f)) percent else kotlin.math.floor(animated * 100f + 0.001f).toInt()
