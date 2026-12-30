package com.pennywiseai.tracker.presentation.analytics

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.ChartReadout
import com.pennywiseai.tracker.ui.components.ChartReadoutAction
import com.pennywiseai.tracker.ui.components.ChartSelectionReadout
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.rememberSelectionHaptic
import com.pennywiseai.tracker.ui.components.toggledSelection
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import kotlin.math.roundToInt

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
    /** False when this row has no arc or nowhere to go ("No tag"). */
    val selectable: Boolean = true
)

/**
 * A donut with one hoisted selection. Its readout appears in the hole when it fits, and
 * below it otherwise. The legend gives each selectable slice its own accessible action.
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
    modifier: Modifier = Modifier,
    active: Boolean = true
) {
    val selected = slices.firstOrNull { it.selectable && it.key == selectedKey }
    val tick = rememberSelectionHaptic()
    val toggle: (DonutSlice) -> Unit = { slice ->
        if (active && slice.selectable) {
            tick()
            onSelect(toggledSelection(selected?.key, slice.key))
        }
    }
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val readout = selected?.let { slice ->
        ChartReadout(
            label = slice.label,
            amount = CurrencyFormatter.formatCurrency(slice.amount, currency),
            supporting = stringResource(R.string.analytics_percent, slice.percentage.roundToInt()),
            primaryAction = primaryAction(slice),
            secondaryAction = secondaryAction(slice)
        )
    }
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        DonutWithReadout(
            readout = readout,
            ring = { diameter ->
                DonutRing(slices, selected?.key, diameter, surface, stringResource(summaryRes), active, toggle)
            },
            badge = { selected?.let { centreBadge(it) } }
        )

        ChartSelectionReadout(
            readout = readout.takeIf { active },
            onClear = { if (active) onSelect(null) },
            modifier = Modifier.padding(top = Spacing.md),
            showText = false
        )

        ExpandableGroupedList(
            items = slices.sortedByDescending { it.amount },
            modifier = Modifier.padding(top = Spacing.md),
            visibleCount = 5,
            enabled = active
        ) { slice, position ->
            key(slice.key) {
                DonutLegendRow(
                    position = position,
                    slice = slice,
                    currency = currency,
                    isSelected = slice == selected,
                    onClick = if (active && slice.selectable) ({ toggle(slice) }) else null,
                    marker = legendMarker
                )
            }
        }
    }
}

/**
 * Measure the full readout against a square inscribed in the hole, with breathing room
 * from the stroke. The same live region moves below the ring if any line or the stack
 * doesn't fit. There it can use the full card width and wrap long amounts and labels.
 */
@Composable
private fun DonutWithReadout(
    readout: ChartReadout?,
    ring: @Composable (diameter: Dp) -> Unit,
    badge: @Composable () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val diameter = minOf(
            Dimensions.Component.insightsDonut,
            (maxWidth - Dimensions.Component.minTouchTarget).coerceAtLeast(0.dp)
        )
        val holeSide = ((diameter - Dimensions.Component.insightsDonutRing * 2) * 0.7f - Spacing.xs)
            .coerceAtLeast(0.dp)
        val density = LocalDensity.current
        val holePx = with(density) { holeSide.roundToPx() }
        val labelStyle = MaterialTheme.typography.labelLarge
        val amountStyle = PennyWiseText.amountMedium
        val shareStyle = PennyWiseText.metadata
        val measurer = rememberTextMeasurer()
        val fits = readout?.let {
            val bounds = Constraints(maxWidth = holePx)
            val label = measurer.measure(it.label, labelStyle, maxLines = 2, constraints = bounds)
            val amount = measurer.measure(it.amount, amountStyle, softWrap = false, constraints = bounds)
            val support = it.supporting?.let { text ->
                measurer.measure(text, shareStyle, softWrap = false, constraints = bounds)
            }
            val fixedHeight = with(density) { Dimensions.Icon.avatar.roundToPx() + 3 * Spacing.xxs.roundToPx() }
            !label.hasVisualOverflow && !amount.hasVisualOverflow && support?.hasVisualOverflow != true &&
                fixedHeight + label.size.height + amount.size.height + (support?.size?.height ?: 0) <= holePx
        } ?: false
        val colors = MaterialTheme.colorScheme
        Layout(
            content = {
                ring(diameter)
                Column(
                    modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
                ) {
                    if (readout != null) {
                        Box(Modifier.size(Dimensions.Icon.avatar).clearAndSetSemantics {}) { badge() }
                        Text(readout.label, style = labelStyle, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                        Text(readout.amount, style = amountStyle, color = colors.onSurface, textAlign = TextAlign.Center)
                        readout.supporting?.let {
                            Text(it, style = shareStyle, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val chart = measurables.first().measure(Constraints(maxWidth = width, maxHeight = constraints.maxHeight))
            val text = measurables[1].measure(Constraints(maxWidth = if (fits) holePx else width))
            val belowHeight = if (fits) 0 else text.height
            layout(width, chart.height + belowHeight) {
                chart.placeRelative((width - chart.width) / 2, 0)
                val y = if (fits) (chart.height - text.height) / 2 else chart.height
                text.placeRelative((width - text.width) / 2, y)
            }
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
                    text = stringResource(R.string.analytics_pie_percent, slice.percentage.roundToInt()),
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
    fun encode(): String = "${group.name}$SEPARATOR${scope.length}$SEPARATOR$scope$key"

    /** The selected slice's key while it still belongs to [state] in [group] and [scope], else null. */
    fun keyIn(state: AnalyticsUiState, group: AnalyticsGroupBy, scope: String): String? {
        if (this.group != group || this.scope != scope || !state.canShowDonut(group)) return null
        val shown = when (group) {
            AnalyticsGroupBy.CATEGORY -> state.categoryBreakdown.any { it.name == key && it.amount.signum() > 0 }
            // "No tag" can't be selected, so the key is always a named tag, even one called "No tag".
            AnalyticsGroupBy.TAG -> state.tagBreakdown.any {
                !it.isUntagged && it.name == key && it.amount.signum() > 0
            }
            else -> false
        }
        return key.takeIf { shown }
    }

    companion object {
        private const val SEPARATOR = "\u001F"

        fun decode(saved: String?): DonutSelection? {
            val parts = saved?.split(SEPARATOR, limit = 3)?.takeIf { it.size == 3 } ?: return null
            val group = AnalyticsGroupBy.entries.firstOrNull { it.name == parts[0] } ?: return null
            val payload = parts[2]
            val scopeLength = parts[1].toIntOrNull()?.takeIf { it in 0..payload.length } ?: return null
            return DonutSelection(group, key = payload.substring(scopeLength), scope = payload.substring(0, scopeLength))
        }
    }
}

/** Chart mode needs a drawable slice and shares that describe disjoint groups. */
internal fun AnalyticsUiState.canShowDonut(group: AnalyticsGroupBy): Boolean =
    when (group) {
        AnalyticsGroupBy.CATEGORY -> categorySharesReconcile &&
            categoryBreakdown.any { it.amount.signum() > 0 }
        AnalyticsGroupBy.TAG -> !tagsOverlap && tagSharesReconcile && tagBreakdown.any { it.amount.signum() > 0 }
        else -> false
    }

/** Tag buckets are gross, while the headline can be net of refunds. */
internal val AnalyticsUiState.tagSharesReconcile: Boolean
    get() = tagBreakdown.sumOf { it.amount }.compareTo(totalSpending) == 0

/** Focused views use the displayed category subtotal as the label denominator. */
internal val AnalyticsUiState.categorySharesReconcile: Boolean
    get() = categoryFilter != null || categoryBreakdown.sumOf { it.amount }.compareTo(totalSpending) == 0
