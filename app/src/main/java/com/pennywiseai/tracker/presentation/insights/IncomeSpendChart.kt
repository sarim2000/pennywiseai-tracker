package com.pennywiseai.tracker.presentation.insights

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.insights.InsightRules
import com.pennywiseai.tracker.domain.review.CycleTotal
import com.pennywiseai.tracker.presentation.analytics.periodDaysLabel
import com.pennywiseai.tracker.presentation.analytics.scrollToShow
import com.pennywiseai.tracker.presentation.analytics.tonalBarColors
import com.pennywiseai.tracker.presentation.analytics.zeroBarColor
import com.pennywiseai.tracker.ui.components.ChartReadout
import com.pennywiseai.tracker.ui.components.ChartReadoutAction
import com.pennywiseai.tracker.ui.components.ChartSelectionReadout
import com.pennywiseai.tracker.ui.components.rememberSelectionHaptic
import com.pennywiseai.tracker.ui.components.toggledSelection
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.DateRangeUtils
import java.math.BigDecimal
import java.time.LocalDate

/**
 * What a cycle kept of its income: negative when it spent more than came in, null
 * without income, which leaves nothing to keep (someone who records spending only
 * hasn't overspent).
 */
internal val CycleTotal.saved: BigDecimal? get() = if (income.signum() > 0) income - spent else null

/** Whether the page has two series to compare: a cycle with income, among cycles enough for a trend. */
internal fun showsIncomeAndSpending(cycles: List<CycleTotal>): Boolean =
    cycles.count { it.hasChartActivity } > 1 && cycles.any { it.income.signum() > 0 }

/**
 * How much of the plot an [amount] fills when the tallest bar of either series is [max].
 * Both series share the one scale, so an income bar and a spending bar compare by height.
 */
internal fun barFraction(amount: BigDecimal, max: BigDecimal): Float =
    if (max.signum() <= 0 || amount.signum() <= 0) 0f else (amount.toDouble() / max.toDouble()).toFloat().coerceIn(0f, 1f)

/**
 * Whether [saved] still reads negative once abbreviated to whole units: a cycle that
 * overspent by less than half a unit shows as zero, which takes no minus.
 */
internal fun roundsBelowZero(saved: BigDecimal): Boolean = saved.toDouble() < -0.5

/**
 * The last cycles' income beside their spending, and what each kept. A cycle is selected
 * in place ([selectedCycle], by its start) and read out under the chart, with the way to
 * the rows behind either bar ([onSeeSpending], [onSeeIncome]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IncomeSpendCard(
    cycles: List<CycleTotal>,
    currency: String,
    selectedCycle: LocalDate?,
    onSelectCycle: (LocalDate?) -> Unit,
    onSeeSpending: (CycleTotal) -> Unit,
    onSeeIncome: (CycleTotal) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The chart's card and a selected cycle's wash over it: both bars show on either.
    val surfaces = listOf(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.colorScheme.surfaceContainerHigh)
    val primary = MaterialTheme.colorScheme.primary
    val container = MaterialTheme.colorScheme.primaryContainer
    // One hue in two strengths, as the spending chart above: lightness tells the series
    // apart, which red beside green doesn't for everyone.
    val (incomeColor, spentColor) = remember(primary, container, surfaces) { tonalBarColors(primary, container, surfaces) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLargeIncreased,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                LegendEntry(incomeColor, stringResource(R.string.insights_income))
                LegendEntry(spentColor, stringResource(R.string.insights_spent))
            }
            IncomeSpendChart(
                cycles = cycles,
                currency = currency,
                incomeColor = incomeColor,
                spentColor = spentColor,
                surfaces = surfaces,
                selectedKey = selectedCycle,
                onSelect = onSelectCycle,
            )
            // The readout brings its own gap, which opens and closes with it.
            Column {
                Text(
                    text = stringResource(R.string.insights_flow_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChartSelectionReadout(
                    readout = incomeSpendReadout(cycles, selectedCycle, currency, onSeeSpending, onSeeIncome),
                    onClear = { onSelectCycle(null) },
                    modifier = Modifier.padding(top = Spacing.md),
                )
            }
        }
    }
}

@Composable
private fun LegendEntry(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Box(Modifier.size(Dimensions.Component.legendDot).clip(CircleShape).background(color))
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The selected cycle read out: what it kept (or spent past its income), then both figures
 * and the share of income kept. A cycle without income reads as its spending alone.
 */
@Composable
private fun incomeSpendReadout(
    cycles: List<CycleTotal>,
    selected: LocalDate?,
    currency: String,
    onSeeSpending: (CycleTotal) -> Unit,
    onSeeIncome: (CycleTotal) -> Unit,
): ChartReadout? {
    val cycle = cycles.firstOrNull { it.start == selected } ?: return null
    val days = periodDaysLabel(cycle.start, cycle.end)
    val income = CurrencyFormatter.formatCurrency(cycle.income, currency)
    val spent = CurrencyFormatter.formatCurrency(cycle.spent, currency)
    val saved = cycle.saved
    val seeSpending = ChartReadoutAction(stringResource(R.string.insights_flow_see_spending)) { onSeeSpending(cycle) }
    if (saved == null) {
        return ChartReadout(
            label = stringResource(R.string.insights_flow_spent_in, days),
            amount = spent,
            supporting = stringResource(R.string.insights_flow_no_income),
            primaryAction = seeSpending,
        )
    }
    val kept = saved.signum() >= 0
    // A cycle still running hasn't saved anything yet: what's left may still be spent.
    val running = !cycle.end.isBefore(LocalDate.now())
    return ChartReadout(
        label = stringResource(
            when {
                !kept -> R.string.insights_flow_overspent_in
                running -> R.string.insights_flow_left_so_far_in
                else -> R.string.insights_flow_saved_in
            },
            days,
        ),
        amount = CurrencyFormatter.formatCurrency(saved.abs(), currency),
        supporting = if (kept) {
            stringResource(
                R.string.insights_flow_figures_rate,
                income,
                spent,
                percent(InsightRules.savingsPercent(saved, cycle.income)),
            )
        } else {
            stringResource(R.string.insights_flow_figures, income, spent)
        },
        primaryAction = seeSpending,
        secondaryAction = ChartReadoutAction(stringResource(R.string.insights_flow_see_income)) { onSeeIncome(cycle) },
    )
}

/**
 * Two pills a cycle on one scale: what came in, then what went out, with what the cycle
 * kept above them and its month below. No axis: six pairs read at a glance, and a tap
 * reads a cycle out in full. A cycle with nothing recorded draws as two empty stubs; a
 * series with nothing in a cycle that has rows as a short stub that still shows.
 *
 * With [onSelect], a tap selects a cycle in place ([selectedKey]): a wash and a bold month
 * mark it, every bar keeps its fill, and the same cycle again clears it.
 */
@Composable
private fun IncomeSpendChart(
    cycles: List<CycleTotal>,
    currency: String,
    incomeColor: Color,
    spentColor: Color,
    surfaces: List<Color>,
    selectedKey: LocalDate?,
    onSelect: (LocalDate?) -> Unit,
) {
    if (cycles.isEmpty()) return
    val max = cycles.maxOf { maxOf(it.income, it.spent) }
    val selected = selectedKey?.takeIf { key -> cycles.any { it.start == key } }
    val tick = rememberSelectionHaptic()
    val latestRunning = !cycles.last().end.isBefore(LocalDate.now())
    // One chart per currency: another currency's amounts share no scale with these,
    // so a switch grows a fresh chart in instead of morphing the old bars.
    key(currency) {
        // Grow in once on first paint; later data changes retarget from where they stand.
        var grown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { grown = true }
        val outline = MaterialTheme.colorScheme.outline
        val zeroColor = remember(outline, surfaces) { zeroBarColor(outline, surfaces) }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            // A slot is its pair plus half the gap on each side, so the whole slot takes the tap.
            val slotWidth = maxOf(Dimensions.Icon.avatar * density.fontScale + Spacing.sm, Dimensions.Component.minTouchTarget)
            val chartWidth = maxOf(maxWidth, slotWidth * cycles.size)
            val scroll = rememberScrollState()
            // A fresh chart opens on the latest cycles; one coming back (scrolled back to,
            // rotated) keeps its place, with a selected cycle brought into view.
            var placed by rememberSaveable { mutableStateOf(false) }
            val selectedIndex = cycles.indexOfFirst { it.start == selected }.takeIf { it >= 0 }
            LaunchedEffect(chartWidth, maxWidth, selectedIndex) {
                if (chartWidth > maxWidth) {
                    val target = if (selectedIndex != null) {
                        val slot = with(density) { (chartWidth / cycles.size).toPx() }
                        scrollToShow(scroll.value, with(density) { maxWidth.toPx() }, selectedIndex * slot, slot)
                    } else if (!placed) {
                        scroll.maxValue
                    } else {
                        null
                    }
                    target?.let { scroll.scrollTo(it) }
                }
                placed = true
            }
            Row(
                modifier = Modifier
                    .horizontalScroll(scroll)
                    .width(chartWidth)
                    .height(Dimensions.Component.insightsChartHeight)
                    .selectableGroup(),
                verticalAlignment = Alignment.Bottom,
            ) {
                cycles.forEachIndexed { index, cycle ->
                    key(cycle.start) {
                        CycleColumn(
                            cycle = cycle,
                            incomeFraction = if (grown) barFraction(cycle.income, max) else 0f,
                            spentFraction = if (grown) barFraction(cycle.spent, max) else 0f,
                            isSelected = cycle.start == selected,
                            running = latestRunning && index == cycles.lastIndex,
                            currency = currency,
                            incomeColor = incomeColor,
                            spentColor = spentColor,
                            zeroColor = zeroColor,
                            onTap = {
                                tick()
                                onSelect(toggledSelection(selected, cycle.start))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.CycleColumn(
    cycle: CycleTotal,
    incomeFraction: Float,
    spentFraction: Float,
    isSelected: Boolean,
    running: Boolean,
    currency: String,
    incomeColor: Color,
    spentColor: Color,
    zeroColor: Color,
    onTap: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val hasData = cycle.hasChartActivity
    val saved = cycle.saved
    // Fades in from its own colour: from plain transparent the wash would pass through grey.
    val wash by animateColorAsState(
        targetValue = colors.surfaceContainerHigh.copy(alpha = if (isSelected) 1f else 0f),
        animationSpec = motion.fastEffectsSpec(),
        label = "cycle_wash",
    )
    val nameColor by animateColorAsState(
        targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
        animationSpec = motion.fastEffectsSpec(),
        label = "cycle_name",
    )
    val spoken = cycleSpokenLabel(cycle, currency)
    val runningLabel = stringResource(R.string.chart_period_current)
    val showLabel = stringResource(R.string.chart_period_show, DateRangeUtils.formatDateRange(cycle.start, cycle.end))
    val clearLabel = stringResource(R.string.chart_selection_clear)
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            // Outermost, so it replaces the column's own semantics (and its texts').
            .clearAndSetSemantics {
                contentDescription = spoken
                if (running) stateDescription = runningLabel
                role = Role.Button
                selected = isSelected
                if (hasData) {
                    onClick(if (isSelected) clearLabel else showLabel) {
                        onTap()
                        true
                    }
                } else {
                    disabled()
                }
            }
            .clip(MaterialTheme.shapes.medium)
            .background(wash)
            .selectable(selected = isSelected, enabled = hasData, role = Role.Button, onClick = onTap)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom,
    ) {
        // formatAbbreviated drops the sign; a cycle that spent past its income must still read
        // negative, with the minus kept on the amount's left in a right-to-left language.
        val kept = saved?.let { amount ->
            val abbreviated = CurrencyFormatter.formatAbbreviated(amount.toDouble(), currency)
            if (roundsBelowZero(amount)) CurrencyFormatter.signed("-", abbreviated) else abbreviated
        }.orEmpty()
        val label = PennyWiseText.chartLabel
        Text(
            text = kept,
            style = label,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = PennyWiseText.autoSizeFloor, maxFontSize = label.fontSize),
        )
        Spacer(Modifier.height(Spacing.xs))
        // The pair fills what's left after the labels; a fraction of the whole column
        // would push the month out on the tallest bars.
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xxs),
        ) {
            SeriesBar(cycle.income, incomeFraction, incomeColor, hasData, zeroColor)
            SeriesBar(cycle.spent, spentFraction, spentColor, hasData, zeroColor)
        }
        Spacer(Modifier.height(Spacing.sm))
        Text(
            text = cycle.start.format(AppDates.pattern("MMM")),
            style = MaterialTheme.typography.labelMedium,
            // With the wash, the selected cycle's bold month: colour is never the only mark.
            fontWeight = if (isSelected) FontWeight.SemiBold else null,
            color = nameColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One series' pill in a cycle's pair, or its stub when the series has nothing there. */
@Composable
private fun SeriesBar(amount: BigDecimal, fraction: Float, color: Color, hasData: Boolean, zeroColor: Color) {
    val shown by animateFloatAsState(
        targetValue = fraction,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "series_bar",
    )
    val stub = !hasData || amount.signum() <= 0
    val fill = when {
        !hasData -> MaterialTheme.colorScheme.surfaceContainerHighest
        stub -> zeroColor
        else -> color
    }
    Box(
        modifier = Modifier
            .width(Dimensions.Component.insightsPairedBarWidth)
            .then(
                if (stub) {
                    Modifier.height(Dimensions.Component.progressBarHeight)
                } else {
                    Modifier
                        .heightIn(min = Dimensions.Component.insightsBarMinHeight)
                        .fillMaxHeight(shown)
                }
            )
            .clip(CircleShape)
            .background(fill)
    )
}

/** A cycle as TalkBack says it: its days, both figures, and what it kept. */
@Composable
private fun cycleSpokenLabel(cycle: CycleTotal, currency: String): String {
    val days = DateRangeUtils.formatDateRange(cycle.start, cycle.end)
    if (!cycle.hasChartActivity) return "$days, ${stringResource(R.string.insights_no_transactions)}"
    val income = CurrencyFormatter.formatCurrency(cycle.income, currency)
    val spent = CurrencyFormatter.formatCurrency(cycle.spent, currency)
    val saved = cycle.saved
    return when {
        saved == null -> stringResource(R.string.insights_flow_spoken_no_income, days, spent)
        saved.signum() >= 0 -> stringResource(
            R.string.insights_flow_spoken_saved, days, income, spent, CurrencyFormatter.formatCurrency(saved, currency)
        )
        else -> stringResource(
            R.string.insights_flow_spoken_overspent, days, income, spent, CurrencyFormatter.formatCurrency(saved.abs(), currency)
        )
    }
}
