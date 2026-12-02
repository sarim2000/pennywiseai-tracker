package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.ui.components.palestMark
import com.pennywiseai.tracker.ui.components.rememberSelectionHaptic
import com.pennywiseai.tracker.ui.components.selectionRing
import com.pennywiseai.tracker.ui.components.toggledSelection
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.contrastRatio
import com.pennywiseai.tracker.ui.theme.readableOn
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.DateRangeUtils
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** One bar of [PeriodBarChart]: a whole period's total, already labelled. */
@Immutable
data class PeriodBar(
    val key: LocalDate,
    val label: String,
    val spokenLabel: String,
    val amount: BigDecimal,
    val hasData: Boolean
)

/**
 * The hero chart of Analytics and Insights: one rounded pill per period, tonal bars
 * with the last one (the period in the hero's total) solid, its compact amount above
 * and its name below. No axis: six bars read at a glance, and every bar carries its own
 * figure. A period with no data at all draws as a short empty stub; one with data that
 * nets to nothing as a short stub that still shows.
 *
 * With [onSelect], a tap selects a period in place ([selectedKey]): a ring and a bold
 * name mark it, every bar keeps its fill, and the same bar again clears it. [latestRunning]
 * says whether the last period is still going, for what TalkBack calls it.
 */
@Composable
fun PeriodBarChart(
    bars: List<PeriodBar>,
    currency: String,
    modifier: Modifier = Modifier,
    selectedKey: LocalDate? = null,
    onSelect: ((LocalDate?) -> Unit)? = null,
    latestRunning: Boolean = true
) {
    if (bars.isEmpty()) return
    val max = bars.maxOf { it.amount.toDouble() }.takeIf { it > 0.0 } ?: 1.0
    val selected = selectedKey?.takeIf { key -> bars.any { it.key == key } }
    val tick = rememberSelectionHaptic()
    // One chart per currency: another currency's amounts share no axis with these,
    // so a switch grows a fresh chart in instead of morphing the old bars.
    key(currency) {
        // Grow in once on first paint; later data changes retarget from where they stand.
        var grown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { grown = true }
        // The Insights summary card is surfaceContainerLow.
        val cards = listOf(MaterialTheme.colorScheme.surfaceContainerLow)
        val barColors = rememberTonalBarColors(cards)
        val outline = MaterialTheme.colorScheme.outline
        val zeroColor = remember(outline, cards) { zeroBarColor(outline, cards) }
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            // A slot is its bar plus half the gap on each side, so the whole slot takes the tap.
            val slotWidth = maxOf(Dimensions.Icon.avatar * density.fontScale + Spacing.sm, Dimensions.Component.minTouchTarget)
            val chartWidth = maxOf(maxWidth, slotWidth * bars.size)
            val scroll = rememberScrollState()
            // A fresh chart opens on the latest bars; one coming back (scrolled back to,
            // rotated) keeps its place, with a selected bar brought into view.
            var placed by rememberSaveable { mutableStateOf(false) }
            val selectedIndex = bars.indexOfFirst { it.key == selected }.takeIf { it >= 0 }
            LaunchedEffect(chartWidth, maxWidth) {
                if (chartWidth > maxWidth) {
                    val target = if (selectedIndex != null) {
                        val slot = with(density) { (chartWidth / bars.size).toPx() }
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
                verticalAlignment = Alignment.Bottom
            ) {
                bars.forEachIndexed { index, bar ->
                    key(bar.key) {
                        PeriodBarColumn(
                            bar = bar,
                            fraction = if (grown) (bar.amount.toDouble() / max).toFloat().coerceIn(0f, 1f) else 0f,
                            isSelected = bar.key == selected,
                            latest = index == bars.lastIndex,
                            latestRunning = latestRunning,
                            currency = currency,
                            barColors = barColors,
                            zeroColor = zeroColor,
                            onTap = onSelect?.let { select ->
                                {
                                    tick()
                                    select(toggledSelection(selected, bar.key))
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Where a scroll at [value] over a [viewport] wide must go to show the slot at
 * [slotStart] (from the row's start edge) [slotWidth] wide in full, or null when it does.
 */
internal fun scrollToShow(value: Int, viewport: Float, slotStart: Float, slotWidth: Float): Int? = when {
    slotStart < value -> slotStart.roundToInt()
    slotStart + slotWidth > value + viewport -> (slotStart + slotWidth - viewport).roundToInt()
    else -> null
}

@Composable
private fun RowScope.PeriodBarColumn(
    bar: PeriodBar,
    fraction: Float,
    isSelected: Boolean,
    latest: Boolean,
    latestRunning: Boolean,
    currency: String,
    barColors: Pair<Color, Color>,
    zeroColor: Color,
    onTap: (() -> Unit)?
) {
    val (barColor, latestBarColor) = barColors
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val shown by animateFloatAsState(
        targetValue = fraction,
        animationSpec = motion.slowEffectsSpec(),
        label = "period_bar"
    )
    val stub = !bar.hasData || bar.amount.signum() <= 0
    val fill = when {
        !bar.hasData -> colors.surfaceContainerHighest
        stub -> zeroColor
        latest -> latestBarColor
        else -> barColor
    }
    val nameColor by animateColorAsState(
        targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
        animationSpec = motion.fastEffectsSpec(),
        label = "period_bar_name"
    )
    val label = PennyWiseText.chartLabel
    val spokenValue = if (bar.hasData) CurrencyFormatter.formatCurrency(bar.amount, currency)
    else stringResource(R.string.insights_no_transactions)
    val latestLabel = stringResource(if (latestRunning) R.string.chart_period_current else R.string.chart_period_summary)
    val showLabel = stringResource(R.string.chart_period_show, bar.spokenLabel)
    val clearLabel = stringResource(R.string.chart_selection_clear)
    val enabled = onTap != null && bar.hasData
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            // Outermost, so it replaces the column's own semantics (and its texts').
            .clearAndSetSemantics {
                contentDescription = "${bar.spokenLabel}, $spokenValue"
                if (latest) stateDescription = latestLabel
                if (onTap != null) {
                    role = Role.Button
                    selected = isSelected
                    if (enabled) {
                        onClick(if (isSelected) clearLabel else showLabel) {
                            onTap()
                            true
                        }
                    } else {
                        disabled()
                    }
                }
            }
            .then(
                if (onTap != null) {
                    Modifier
                        .clip(MaterialTheme.shapes.medium)
                        .selectable(selected = isSelected, enabled = enabled, role = Role.Button, onClick = onTap)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        // The last period's value already appears as the hero total.
        // formatAbbreviated drops the sign; a negative period (net outflow) must still read negative.
        val value = if (bar.hasData && !latest) {
            val abbreviated = CurrencyFormatter.formatAbbreviated(bar.amount.toDouble(), currency)
            if (bar.amount.signum() < 0 && !com.pennywiseai.tracker.utils.AmountPrivacy.hidden) "-$abbreviated" else abbreviated
        } else ""
        Text(
            text = value,
            style = label,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(
                minFontSize = PennyWiseText.autoSizeFloor,
                maxFontSize = label.fontSize
            )
        )
        Spacer(Modifier.height(Spacing.xs))
        // The bar fills a fraction of what's left after the labels; a fraction of the whole
        // column would push the month label out on the tallest bars.
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            // Every bar keeps the ring's inset, so a selected bar is drawn to the same scale.
            Box(Modifier.selectionRing(isSelected, CircleShape, colors.onSurface, keepInset = onTap != null)) {
                Box(
                    modifier = Modifier
                        // widthIn before fillMaxWidth: the other way round the column's
                        // fixed width would win over the cap.
                        .widthIn(max = Dimensions.Component.insightsBarMaxWidth)
                        .fillMaxWidth()
                        .then(
                            if (!stub) {
                                Modifier
                                    .heightIn(min = Dimensions.Component.insightsBarMinHeight)
                                    .fillMaxHeight(shown)
                            } else {
                                Modifier.height(Dimensions.Component.progressBarHeight)
                            }
                        )
                        .clip(CircleShape)
                        .background(fill)
                )
            }
        }
        Spacer(Modifier.height(Spacing.sm))
        Text(
            text = bar.label,
            style = MaterialTheme.typography.labelMedium,
            // With the ring, the selected period's bold name: colour is never the only mark.
            fontWeight = if (isSelected) FontWeight.SemiBold else null,
            color = nameColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * A selected period's readout label: its days in full, "1 Oct – 31 Oct", with the year
 * when they aren't this year's.
 */
@Composable
internal fun periodDaysLabel(start: LocalDate, end: LocalDate): String {
    val year = LocalDate.now().year
    val formatter = if (start.year == year && end.year == year) AppDates.dayMonthFormatter() else AppDates.dateFormatter()
    return DateRangeUtils.formatDateRange(start, end, formatter)
}

/**
 * A finished period against the one before it ("12% more than September"), or null
 * when that one spent nothing to compare with.
 */
@Composable
internal fun periodComparison(amount: BigDecimal, previous: BigDecimal, previousLabel: String): String? {
    if (previous.signum() <= 0) return null
    val percent = (amount - previous).abs()
        .multiply(BigDecimal(100))
        .divide(previous, 0, RoundingMode.HALF_UP)
        .toInt()
    return when {
        percent == 0 -> stringResource(R.string.analytics_change_same, previousLabel)
        amount > previous -> stringResource(R.string.analytics_change_more, percent, previousLabel)
        else -> stringResource(R.string.analytics_change_less, percent, previousLabel)
    }
}

/** How far apart (as a contrast ratio) the latest bar and the older ones must stay. */
private const val DISTINCT_BARS = 1.5f

/**
 * The older bars' colour and the latest bar's, for bars on [cards]. Older bars keep
 * primaryContainer's tone, nudged to 3:1 (it was 1.2:1 on the default light card). Where a
 * palette makes primaryContainer about as strong as primary (Rosé Pine dark, Tako…), they
 * take the palest mix of primary that still shows, so the latest bar still stands out
 * ([DISTINCT_BARS] apart).
 */
@Composable
private fun rememberTonalBarColors(cards: List<Color>): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val primary = scheme.primary
    val container = scheme.primaryContainer
    return remember(primary, container, cards) { tonalBarColors(primary, container, cards) }
}

/** [rememberTonalBarColors]' rule: older bars first, then the latest. */
internal fun tonalBarColors(primary: Color, container: Color, cards: List<Color>): Pair<Color, Color> {
    val latest = primary.readableOn(cards, GRAPHIC_CONTRAST)
    val older = container.readableOn(cards, GRAPHIC_CONTRAST)
    if (contrastRatio(older, latest) >= DISTINCT_BARS) return older to latest
    val paler = latest.palestMark(cards.first(), cards)
    // The palest mark stops at 3:1 on the hardest surface, which can leave it a hair under
    // the gap; the latest bar then moves further from it. The cards are in the list so it
    // moves away from them too: against the paler bar alone it went dark on Rosé Pine
    // dark's card (under 3:1).
    return paler to latest.readableOn(listOf(paler) + cards, DISTINCT_BARS)
}

/**
 * The stub of a period with rows that net to nothing: it can be selected, so it must show
 * (3:1 on [cards]) where an empty one is only a hint. A neutral mark, not an accent: no spend.
 */
internal fun zeroBarColor(outline: Color, cards: List<Color>): Color = outline.readableOn(cards, GRAPHIC_CONTRAST)

internal enum class BarGranularity { DAY, MONTH, YEAR }

internal data class Bar(val key: LocalDateTime, val label: String, val value: Double)

internal data class BarFrame(
    val currency: String,
    val granularity: BarGranularity,
    val bars: List<Bar>
) {
    companion object {
        fun from(data: List<BalancePoint>, currency: String): BarFrame {
            val sorted = data.sortedBy { it.timestamp }
            val isYearly = sorted.size > 1 && sorted.all { it.timestamp.dayOfYear == 1 }
            val isMonthly = !isYearly && sorted.all { it.timestamp.dayOfMonth == 1 }
            val spansMultipleYears = sorted.isNotEmpty() &&
                sorted.first().timestamp.year != sorted.last().timestamp.year
            val bars = sorted.map { point ->
                val label = when {
                    isYearly -> point.timestamp.format(DateTimeFormatter.ofPattern("yyyy"))
                    isMonthly && spansMultipleYears -> point.timestamp.format(AppDates.pattern("MMM yy"))
                    isMonthly -> point.timestamp.format(AppDates.pattern("MMM"))
                    else -> point.timestamp.format(AppDates.pattern("dd MMM"))
                }
                Bar(key = point.timestamp, label = label, value = point.balance.toDouble())
            }
            val granularity = when {
                isYearly -> BarGranularity.YEAR
                isMonthly -> BarGranularity.MONTH
                else -> BarGranularity.DAY
            }
            return BarFrame(currency, granularity, bars)
        }
    }
}
