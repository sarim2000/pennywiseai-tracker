package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.ui.components.buildHeatmapMonthLabels
import com.pennywiseai.tracker.ui.components.rememberHeatmapSteps
import com.pennywiseai.tracker.ui.components.selectionRing
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.readableOn
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit

/** A month or less reads as a calendar; anything longer as a week-column strip. */
private const val CALENDAR_MAX_WEEKS = 6

/**
 * One rounded cell per day. Tapping a day selects it ([onDateClick]; null while the chart is
 * on its way out): [selectedDate] keeps its colour and gains a ring, the other days stay as
 * they are. Each day reads its date and amount to TalkBack, with its selected state, in the
 * month grid and in the strip alike. [spendView] words that amount as spent.
 */
@Composable
fun SpendingHeatmap(
    data: List<BalancePoint>,
    modifier: Modifier = Modifier,
    selectedDate: LocalDate? = null,
    onDateClick: ((LocalDate) -> Unit)? = null,
    spendView: Boolean = true
) {
    if (data.isEmpty()) return

    val amounts = remember(data) { data.associate { it.timestamp.toLocalDate() to it.balance.toDouble() } }
    val points = remember(data) { data.associateBy { it.timestamp.toLocalDate() } }
    val maxAmount = remember(amounts) { amounts.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0 }
    val firstDate = data.first().timestamp.toLocalDate()
    val startDate = firstDate.with(DayOfWeek.MONDAY)
    val endDate = data.last().timestamp.toLocalDate()
    val totalWeeks = ChronoUnit.WEEKS.between(startDate, endDate).toInt() + 1
    val monthLabels = remember(startDate, endDate) { buildHeatmapMonthLabels(startDate, endDate).toMap() }
    val locale = LocalConfiguration.current.locales[0]
    val dayLabels = remember(locale) { DayOfWeek.entries.map { it.getDisplayName(TextStyle.NARROW, locale) } }
    val colors = MaterialTheme.colorScheme
    // The grid sits on the Insights chart card (surfaceContainerLow).
    val steps = rememberHeatmapSteps(colors.surfaceContainerHighest, listOf(colors.surfaceContainerLow))
    val textStyle = MaterialTheme.typography.labelSmall
    val gap = Spacing.xs

    fun cellColor(date: LocalDate): Color {
        val intensity = (amounts[date] ?: 0.0) / maxAmount
        return when {
            date < firstDate || date > endDate -> colors.surfaceContainerLow
            intensity == 0.0 -> colors.surfaceContainerHighest
            intensity < 0.25 -> steps[0]
            intensity < 0.5 -> steps[1]
            intensity < 0.75 -> steps[2]
            else -> steps[3]
        }
    }

    // One day's touch slot: the whole pitch, its half of the gap on every side included, so
    // the slots tile the grid and a touch anywhere on it lands on exactly one day.
    @Composable
    fun Day(date: LocalDate, modifier: Modifier, content: @Composable BoxScope.() -> Unit = {}) {
        val inRange = date in firstDate..endDate
        DaySlot(
            fill = cellColor(date),
            selected = date == selectedDate,
            description = if (inRange) dayDescription(date, points[date], spendView) else null,
            onSelect = if (inRange) onDateClick?.let { click -> { click(date) } } else null,
            inset = gap / 2,
            modifier = modifier,
            content = content
        )
    }

    if (totalWeeks <= CALENDAR_MAX_WEEKS) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val minWidth = Dimensions.Component.minTouchTarget * 7
            val gridWidth = maxOf(maxWidth, minWidth)
            val scroll = if (gridWidth > maxWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
            Box(scroll) {
                Column(modifier = Modifier.width(gridWidth)) {
                    // Each day reads its own weekday out, so the header is for the eye only.
                    Row(modifier = Modifier.clearAndSetSemantics {}.padding(bottom = gap / 2)) {
                        dayLabels.forEach { label ->
                            Text(
                                text = label,
                                modifier = Modifier.weight(1f),
                                style = textStyle,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    repeat(totalWeeks) { week ->
                        Row {
                            repeat(7) { day ->
                                val date = startDate.plusWeeks(week.toLong()).plusDays(day.toLong())
                                val strong = ((amounts[date] ?: 0.0) / maxAmount) >= 0.5
                                Day(date, Modifier.weight(1f).height(Dimensions.Component.minTouchTarget)) {
                                    if (date in firstDate..endDate) {
                                        Text(
                                            text = date.dayOfMonth.toString(),
                                            style = textStyle,
                                            color = (if (strong) colors.onPrimary else colors.onSurfaceVariant)
                                                .readableOn(listOf(cellColor(date)))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val availableWidth = maxWidth - Dimensions.Icon.medium - gap / 2
        // A pitch is a cell plus a gap, the touch slot of one day.
        val pitchHeight = Dimensions.Component.minTouchTarget
        val pitchWidth = (availableWidth / totalWeeks).coerceAtLeast(pitchHeight)
        val gridFits = pitchWidth * totalWeeks <= availableWidth + gap / 2
        val scrollState = rememberLazyListState()
        LaunchedEffect(totalWeeks, gridFits) {
            if (!gridFits) scrollState.scrollToItem(totalWeeks - 1)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(gap / 2)) {
            Column(modifier = Modifier.clearAndSetSemantics {}) {
                dayLabels.forEach { label ->
                    Box(
                        modifier = Modifier.width(Dimensions.Icon.medium).height(pitchHeight),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, style = textStyle, color = colors.onSurfaceVariant)
                    }
                }
            }
            // Lazy, so TalkBack only walks the weeks composed.
            LazyRow(state = scrollState) {
                items(totalWeeks) { week ->
                    Column(modifier = Modifier.width(pitchWidth)) {
                        repeat(7) { day ->
                            val date = startDate.plusWeeks(week.toLong()).plusDays(day.toLong())
                            Day(date, Modifier.width(pitchWidth).height(pitchHeight))
                        }

                        Text(
                            text = monthLabels[week].orEmpty(),
                            modifier = Modifier
                                .clearAndSetSemantics {}
                                .padding(start = gap / 2)
                                .wrapContentWidth(Alignment.Start, unbounded = true),
                            style = textStyle,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * A day's touch slot around its visible cell, [inset] in on every side: selectable over the
 * whole slot, with the ripple and the selection ring on the cell itself. [description] null
 * leaves a day outside the data silent; [onSelect] null leaves it unselectable.
 */
@Composable
private fun DaySlot(
    fill: Color,
    selected: Boolean,
    description: String?,
    onSelect: (() -> Unit)?,
    inset: Dp,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.small
    val selectLabel = stringResource(R.string.chart_selection_select)
    val clearLabel = stringResource(R.string.chart_selection_clear)
    Box(
        modifier = modifier
            // Outermost, so it replaces the slot's own semantics (and its text's).
            .clearAndSetSemantics {
                if (description != null) {
                    contentDescription = description
                    role = Role.Button
                    this.selected = selected
                    if (onSelect != null) {
                        onClick(if (selected) clearLabel else selectLabel) {
                            onSelect()
                            true
                        }
                    }
                }
            }
            .then(
                if (onSelect != null) {
                    Modifier.selectable(
                        selected = selected,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onSelect
                    )
                } else {
                    Modifier
                }
            )
            .padding(inset)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .indication(interaction, ripple())
                .selectionRing(selected, shape, MaterialTheme.colorScheme.onSurface)
                .background(fill, shape),
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}

/** What TalkBack says for a day: its weekday and date, then its amount (masked while hidden). */
@Composable
private fun dayDescription(date: LocalDate, point: BalancePoint?, spendView: Boolean): String {
    val day = stringResource(
        R.string.calendar_day_date,
        date.format(AppDates.pattern("EEEE")),
        date.format(AppDates.dayMonthFormatter())
    )
    point ?: return day
    val amount = CurrencyFormatter.formatCurrency(point.balance, point.currency)
    return "$day. " + if (spendView) stringResource(R.string.calendar_day_spent, amount) else amount
}
