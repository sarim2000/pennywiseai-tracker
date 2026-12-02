package com.pennywiseai.tracker.presentation.analytics

import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.ChartReadout
import com.pennywiseai.tracker.ui.components.ChartReadoutAction
import com.pennywiseai.tracker.ui.components.ChartReadoutText
import com.pennywiseai.tracker.ui.components.ChartSelectionReadout
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.dimmedMark
import com.pennywiseai.tracker.ui.components.rememberSelectionHaptic
import com.pennywiseai.tracker.ui.components.toggledSelection
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import ir.ehsannarmani.compose_charts.PieChart
import ir.ehsannarmani.compose_charts.models.LabelHelperProperties
import ir.ehsannarmani.compose_charts.models.Pie
import java.math.BigDecimal

// The "Where it went" donuts (category, tag) share this: a slice or its legend row selects
// it in place, the hole names it, and a readout under the chart offers where to go next.

/** One slice of a donut, and its legend row. */
@Immutable
internal data class DonutSlice(
    /** Unique within the donut: what a selection is saved as. */
    val key: String,
    val label: String,
    val amount: BigDecimal,
    /** The row's share in the list view, so the chart and the list agree. */
    val percentage: Float,
    val color: Color,
    /** False for a slice with nowhere to go ("No tag"): taps on it do nothing and its row is static. */
    val selectable: Boolean = true
)

/** A selected slice keeps its colour and grows a little; the rest dim into the card. */
private const val SELECTED_SLICE_SCALE = 1.06f

/** The readout in the hole: the widest that keeps its corners off the ring. */
private val HOLE_READOUT_WIDTH =
    (Dimensions.Component.insightsDonut - Dimensions.Component.insightsDonutRing * 2) * 0.72f

/** A slice's colour while [selectedKey] is selected (null: none is): every other slice dims into [surface]. */
internal fun donutSliceColor(slice: DonutSlice, selectedKey: String?, surface: Color): Color =
    if (selectedKey == null || slice.key == selectedKey) slice.color else slice.color.dimmedMark(surface)

/**
 * A donut of [slices] with [selectedKey] selected in place (hoisted, so it outlives the
 * chart scrolling away): the hole reads the slice out, a card under the chart carries
 * [primaryAction] / [secondaryAction] and a clear (×), and the legend rows, TalkBack's
 * way in, select in step with the slices. [summaryRes] takes the largest slice and is
 * what TalkBack reads for the drawing itself.
 */
@Composable
internal fun SelectableDonut(
    slices: List<DonutSlice>,
    currency: String,
    selectedKey: String?,
    onSelect: (String?) -> Unit,
    @StringRes summaryRes: Int,
    primaryAction: (DonutSlice) -> ChartReadoutAction?,
    secondaryAction: (DonutSlice) -> ChartReadoutAction?,
    centreBadge: @Composable (DonutSlice) -> Unit,
    legendMarker: @Composable (slice: DonutSlice, rowFill: Color) -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = slices.firstOrNull { it.selectable && it.key == selectedKey }
    val tick = rememberSelectionHaptic()
    val toggle: (DonutSlice) -> Unit = { slice ->
        if (slice.selectable) {
            tick()
            onSelect(toggledSelection(selected?.key, slice.key))
        }
    }
    val summary = slices.maxByOrNull { it.amount }?.let { top ->
        val item = if (AmountPrivacy.hidden) top.label
        else stringResource(R.string.analytics_pie_slice_share, top.label, top.percentage.toInt())
        stringResource(summaryRes, item)
    }
    // Slices are data: every sweep, colour and select pop runs on effects specs,
    // so an arc never bounces past its share.
    val motion = MaterialTheme.motionScheme
    // The chart card's own surface, so a dimmed slice is an opaque mix with it.
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val pies = remember(slices, selected?.key, surface) {
        slices.map { slice ->
            Pie(
                // Not drawn (the label helper is off): how a tapped slice finds its own.
                label = slice.key,
                data = slice.amount.toDouble(),
                color = donutSliceColor(slice, selected?.key, surface),
                selectedColor = slice.color,
                selected = slice.key == selected?.key
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // Drawn and hit-tested in the same unmirrored space, so the ring runs clockwise in RTL
        // too, as a clock does; the words around it mirror.
        Box(contentAlignment = Alignment.Center) {
            PieChart(
                modifier = Modifier
                    .size(Dimensions.Component.insightsDonut)
                    .sweepIn()
                    .clearAndSetSemantics { summary?.let { contentDescription = it } },
                data = pies,
                onPieClick = { pie -> slices.firstOrNull { it.key == pie.label }?.let(toggle) },
                selectedScale = SELECTED_SLICE_SCALE,
                // The default gap either side of the selected slice would swallow a small one.
                selectedPaddingDegree = 0f,
                scaleAnimEnterSpec = motion.fastEffectsSpec(),
                colorAnimEnterSpec = motion.fastEffectsSpec(),
                spaceDegreeAnimEnterSpec = motion.fastEffectsSpec(),
                scaleAnimExitSpec = motion.fastEffectsSpec(),
                colorAnimExitSpec = motion.fastEffectsSpec(),
                spaceDegreeAnimExitSpec = motion.fastEffectsSpec(),
                // The built-in label helper repeats the legend beside us, truncated to
                // "Groc…" / "Mobi…" — unreadable, and it squeezes the donut.
                labelHelperProperties = LabelHelperProperties(enabled = false),
                style = Pie.Style.Stroke(width = Dimensions.Component.insightsDonutRing)
            )
            DonutHole(selected, currency, centreBadge)
        }

        ChartSelectionReadout(
            readout = selected?.let { slice ->
                ChartReadout(
                    label = slice.label,
                    amount = CurrencyFormatter.formatCurrency(slice.amount, currency),
                    primaryAction = primaryAction(slice),
                    secondaryAction = secondaryAction(slice)
                )
            },
            onClear = { onSelect(null) },
            modifier = Modifier.padding(top = Spacing.md),
            showText = false
        )

        ExpandableGroupedList(
            items = slices.sortedByDescending { it.amount },
            modifier = Modifier.padding(top = Spacing.md),
            visibleCount = 5
        ) { slice, position ->
            DonutLegendRow(
                position = position,
                slice = slice,
                currency = currency,
                isSelected = slice.key == selected?.key,
                onClick = if (slice.selectable) ({ toggle(slice) }) else null,
                marker = legendMarker
            )
        }
    }
}

/**
 * The selected slice in the hole: its badge, name, amount and share. Empty with nothing
 * selected; a total there could disagree with the hero's (#704). The one fading out is
 * left out of the accessibility tree.
 */
@Composable
private fun DonutHole(
    selected: DonutSlice?,
    currency: String,
    badge: @Composable (DonutSlice) -> Unit
) {
    Crossfade(
        targetState = selected,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "donut_hole"
    ) { slice ->
        if (slice == null) return@Crossfade
        Column(
            modifier = Modifier
                .width(HOLE_READOUT_WIDTH)
                .then(if (slice == selected) Modifier else Modifier.clearAndSetSemantics {}),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Box(Modifier.clearAndSetSemantics {}) { badge(slice) }
            ChartReadoutText(
                label = slice.label,
                amount = CurrencyFormatter.formatCurrency(slice.amount, currency),
                supporting = stringResource(R.string.analytics_percent, slice.percentage.toInt()),
                horizontalAlignment = Alignment.CenterHorizontally,
                labelMaxLines = 2
            )
        }
    }
}

/** A legend row: selects its slice (or clears it), and says which one is selected. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DonutLegendRow(
    position: ListItemPosition,
    slice: DonutSlice,
    currency: String,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
    marker: @Composable (slice: DonutSlice, rowFill: Color) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val rowFill = if (isSelected) colors.secondaryContainer else colors.surfaceContainerHigh
    GroupedRow(
        position = position,
        modifier = if (onClick == null) Modifier else Modifier.semantics {
            selected = isSelected
            role = Role.Button
        },
        onClick = onClick,
        onClickLabel = stringResource(if (isSelected) R.string.chart_selection_clear else R.string.chart_selection_select),
        containerColor = rowFill,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        val ink = if (isSelected) colors.onSecondaryContainer else colors.onSurface
        val subInk = if (isSelected) colors.onSecondaryContainer else colors.onSurfaceVariant
        marker(slice, rowFill)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = slice.label, style = MaterialTheme.typography.bodyMedium, color = ink)
            // Each figure stays whole; the percentage moves to the next line when it
            // doesn't fit. In Arabic "(١٠٠%)" broke before its closing parenthesis (#1057).
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(
                    text = CurrencyFormatter.formatAbbreviated(slice.amount.toDouble(), currency),
                    style = MaterialTheme.typography.bodyMedium,
                    color = subInk,
                    softWrap = false
                )
                Text(
                    text = stringResource(R.string.analytics_pie_percent, slice.percentage.toInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = subInk,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * A slice the user selected in "Where it went", with the [group] and [selectionScope] it was
 * selected in, saved as one string. Another grouping, period, filter, currency or profile
 * drops it, and so does a breakdown that no longer holds it.
 */
internal data class DonutSelection(val group: AnalyticsGroupBy, val key: String, val scope: String) {
    fun encode(): String = listOf(group.name, scope, key).joinToString(SEPARATOR)

    /** The selected slice's key while it still belongs to [state] in [group] and [scope], else null. */
    fun keyIn(state: AnalyticsUiState, group: AnalyticsGroupBy, scope: String): String? {
        if (this.group != group || this.scope != scope) return null
        val shown = when (group) {
            AnalyticsGroupBy.CATEGORY -> state.categoryBreakdown.any { it.name == key }
            // "No tag" can't be selected, so the key is always a named tag, even one called "No tag".
            // Overlapping tags get no donut at all.
            AnalyticsGroupBy.TAG -> !state.tagsOverlap && state.tagBreakdown.any { !it.isUntagged && it.name == key }
            else -> false
        }
        return key.takeIf { shown }
    }

    companion object {
        private const val SEPARATOR = "\u001F"

        fun decode(saved: String?): DonutSelection? {
            val parts = saved?.split(SEPARATOR, limit = 3)?.takeIf { it.size == 3 } ?: return null
            val group = AnalyticsGroupBy.entries.firstOrNull { it.name == parts[0] } ?: return null
            return DonutSelection(group, key = parts[2], scope = parts[1])
        }
    }
}
