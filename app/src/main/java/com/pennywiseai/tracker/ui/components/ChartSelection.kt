package com.pennywiseai.tracker.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.animations.pwCollapse
import com.pennywiseai.tracker.ui.animations.pwExpand
import com.pennywiseai.tracker.ui.animations.rememberAnimationsEnabled
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.contrastRatio

// The shared pieces of chart selection: tap a mark to select it in place, read it in a
// ChartSelectionReadout under the chart, tap it again (or ×, or Back) to clear it.

/**
 * What a chart's selection reads out. Strings arrive formatted, so the readout stays
 * money-agnostic: pass [amount] through `CurrencyFormatter.formatCurrency(amount, currency)`.
 */
@Immutable
data class ChartReadout(
    /** Names the selection first ("Tue, 14 Nov", a category), so colour is never the only signal. */
    val label: String,
    val amount: String,
    /** An optional third line: share, count. */
    val supporting: String? = null,
    /** At most two actions; the primary one is "See transactions" for most charts. */
    val primaryAction: ChartReadoutAction? = null,
    val secondaryAction: ChartReadoutAction? = null
)

@Immutable
data class ChartReadoutAction(val label: String, val onClick: () -> Unit)

/**
 * The readout for a chart's selected mark, under the chart: [ChartReadoutText], its actions
 * and a clear (×) button on a card. Expands in while [readout] is set and collapses out when
 * it turns null, still showing the last selection as it goes, though inert: its buttons
 * are disabled and the whole card, live region included, leaves the accessibility tree.
 *
 * [modifier] sits inside the animation, so a top padding that parts it from the chart
 * opens and closes with it rather than jumping.
 */
@Composable
fun ChartSelectionReadout(
    readout: ChartReadout?,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    var held by remember { mutableStateOf(readout) }
    SideEffect { if (readout != null) held = readout }
    val shown = readout ?: held
    val animate = rememberAnimationsEnabled()
    AnimatedVisibility(
        visible = readout != null,
        enter = if (animate) pwExpand() else EnterTransition.None,
        exit = if (animate) pwCollapse() else ExitTransition.None,
        label = "chart_selection_readout"
    ) {
        if (shown != null) ReadoutCard(shown, onClear, active = readout != null, modifier = modifier)
    }
}

/**
 * The words of a selection: [label] first, then [amount], then an optional [supporting]
 * line, in a polite live region so TalkBack reads each new selection out. The readout card
 * uses it, and so can a selection shown elsewhere (a donut's centre, a scrub readout).
 */
@Composable
fun ChartReadoutText(
    label: String,
    amount: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
        horizontalAlignment = horizontalAlignment
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        val amountStyle = PennyWiseText.amountMedium
        Text(
            text = amount,
            style = amountStyle,
            color = colors.onSurface,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(PennyWiseText.autoSizeFloor, amountStyle.fontSize)
        )
        supporting?.let {
            Text(text = it, style = PennyWiseText.metadata, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReadoutCard(readout: ChartReadout, onClear: () -> Unit, active: Boolean, modifier: Modifier) {
    // One step up from the chart card's surfaceContainerLow, so it reads as part of the chart.
    // Leaving, it's still drawn, but nothing in it can be pressed, focused or read out.
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (active) Modifier else Modifier.clearAndSetSemantics {}),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(start = Spacing.md, top = Spacing.xs, end = Spacing.xs, bottom = Spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                ChartReadoutText(
                    label = readout.label,
                    amount = readout.amount,
                    supporting = readout.supporting,
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = Spacing.sm)
                )
                IconButton(onClick = onClear, enabled = active, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.chart_selection_clear))
                }
            }
            if (readout.primaryAction != null || readout.secondaryAction != null) {
                FlowRow(
                    modifier = Modifier.padding(top = Spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    readout.primaryAction?.let { action ->
                        FilledTonalButton(onClick = action.onClick, enabled = active, shapes = ButtonDefaults.shapes()) {
                            Text(action.label)
                        }
                    }
                    readout.secondaryAction?.let { action ->
                        TextButton(onClick = action.onClick, enabled = active, shapes = ButtonDefaults.shapes()) {
                            Text(action.label)
                        }
                    }
                }
            }
        }
    }
}

/** The selection after a tap on [tapped]: the selected mark tapped again clears it. */
fun <T : Any> toggledSelection(current: T?, tapped: T): T? = if (current == tapped) null else tapped

/**
 * A light tick for a selection the user changed (`SegmentTick`). Call it from the tap,
 * not from an effect on the value: a selection cleared by a new period isn't a tap.
 * It lands under "Remove animations" too, as it answers the user's own touch.
 */
@Composable
fun rememberSelectionHaptic(): () -> Unit {
    val haptics = LocalHapticFeedback.current
    return remember(haptics) { { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) } }
}

/**
 * Back clears the selection while there is one, and is left to the screen otherwise.
 * A plain [BackHandler] (no predictive preview), right for undoing a mode.
 */
@Composable
fun ClearSelectionOnBack(selected: Boolean, onClear: () -> Unit) {
    BackHandler(enabled = selected, onBack = onClear)
}

/**
 * A selected mark on a sequential chart (heatmap day, meter): a [Dimensions.Component.chartSelectionRing]
 * outline in [color] (`onSurface`), then a gap of card before the mark's own fill, so the
 * fill keeps its colour (the colour is the amount) and the ring never sits on a shade of
 * itself. Goes before the fill's `background` in the chain.
 */
fun Modifier.selectionRing(selected: Boolean, shape: Shape, color: Color): Modifier =
    if (selected) {
        border(Dimensions.Component.chartSelectionRing, color, shape).padding(SELECTION_RING_INSET)
    } else {
        this
    }

/** The ring's width plus a visible gap of card before the fill. */
private val SELECTION_RING_INSET = Dimensions.Component.chartSelectionRing + Spacing.xxs

/** How strongly an unselected categorical mark shows while another is selected. */
const val DIMMED_MARK_ALPHA = 0.38f

/**
 * This colour dimmed for an unselected mark on a categorical chart (a donut slice while
 * another is selected): mixed into the opaque [surface] behind the chart rather than made
 * translucent, so overlapping marks and the card never show through. It never goes paler
 * than the palest mix that still reaches 3:1 on [surface] ([palestMark]), so a dimmed mark
 * still shows; a colour under 3:1 itself comes out nudged there, as every chart mark does.
 */
fun Color.dimmedMark(surface: Color, alpha: Float = DIMMED_MARK_ALPHA): Color {
    val dimmed = copy(alpha = this.alpha * alpha).compositeOver(surface)
    val floor = copy(alpha = 1f).compositeOver(surface).palestMark(surface, listOf(surface))
    return if (contrastRatio(dimmed, surface) >= contrastRatio(floor, surface)) dimmed else floor
}
