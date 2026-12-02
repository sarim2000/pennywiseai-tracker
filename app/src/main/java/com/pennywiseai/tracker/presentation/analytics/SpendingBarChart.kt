package com.pennywiseai.tracker.presentation.analytics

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.ui.components.palestMark
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.contrastRatio
import com.pennywiseai.tracker.ui.theme.readableOn
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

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
 * The Insights hero chart: one rounded pill per period, tonal bars with the
 * selected (last) period solid, its compact amount above and its name below.
 * No axis: six bars read at a glance, and every bar carries its own figure.
 * A period with no data at all draws as a short empty stub.
 */
@Composable
fun PeriodBarChart(
    bars: List<PeriodBar>,
    currency: String,
    modifier: Modifier = Modifier
) {
    if (bars.isEmpty()) return
    val max = bars.maxOf { it.amount.toDouble() }.takeIf { it > 0.0 } ?: 1.0
    // One chart per currency: another currency's amounts share no axis with these,
    // so a switch grows a fresh chart in instead of morphing the old bars.
    key(currency) {
        // Grow in once on first paint; later data changes retarget from where they stand.
        var grown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { grown = true }
        // The Insights summary card is surfaceContainerLow.
        val barColors = rememberTonalBarColors(listOf(MaterialTheme.colorScheme.surfaceContainerLow))
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val minBarWidth = Dimensions.Icon.avatar * scale
            val chartWidth = maxOf(maxWidth, minBarWidth * bars.size + Spacing.sm * bars.lastIndex)
            val scroll = rememberScrollState()
            LaunchedEffect(chartWidth) {
                if (chartWidth > maxWidth) scroll.scrollTo(scroll.maxValue)
            }
            Row(
                modifier = Modifier
                    .horizontalScroll(scroll)
                    .width(chartWidth)
                    .height(Dimensions.Component.insightsChartHeight),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.Bottom
            ) {
                bars.forEachIndexed { index, bar ->
                    key(bar.key) {
                        PeriodBarColumn(
                            bar = bar,
                            fraction = if (grown) (bar.amount.toDouble() / max).toFloat().coerceIn(0f, 1f) else 0f,
                            selected = index == bars.lastIndex,
                            currency = currency,
                            barColors = barColors
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.PeriodBarColumn(
    bar: PeriodBar,
    fraction: Float,
    selected: Boolean,
    currency: String,
    barColors: Pair<Color, Color>
) {
    val (barColor, latestBarColor) = barColors
    val colors = MaterialTheme.colorScheme
    val shown by animateFloatAsState(
        targetValue = fraction,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "period_bar"
    )
    val label = PennyWiseText.chartLabel
    val spokenValue = if (bar.hasData) CurrencyFormatter.formatCurrency(bar.amount, currency)
    else stringResource(R.string.insights_no_transactions)
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clearAndSetSemantics { contentDescription = "${bar.spokenLabel}, $spokenValue" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        // The selected period's value already appears as the hero total.
        // formatAbbreviated drops the sign; a negative period (net outflow) must still read negative.
        val value = if (bar.hasData && !selected) {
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
            Box(
                modifier = Modifier
                    // widthIn before fillMaxWidth: the other way round the column's
                    // fixed width would win over the cap.
                    .widthIn(max = Dimensions.Component.insightsBarMaxWidth)
                    .fillMaxWidth()
                    .then(
                        if (bar.hasData && bar.amount.signum() > 0) {
                            Modifier
                                .heightIn(min = Dimensions.Component.insightsBarMinHeight)
                                .fillMaxHeight(shown)
                        } else {
                            Modifier.height(Dimensions.Component.progressBarHeight)
                        }
                    )
                    .clip(CircleShape)
                    .background(
                        when {
                            !bar.hasData || bar.amount.signum() <= 0 -> colors.surfaceContainerHighest
                            selected -> latestBarColor
                            else -> barColor
                        }
                    )
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        Text(
            text = bar.label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
