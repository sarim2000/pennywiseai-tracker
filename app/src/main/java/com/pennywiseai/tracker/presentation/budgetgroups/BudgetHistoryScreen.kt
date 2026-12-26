package com.pennywiseai.tracker.presentation.budgetgroups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.repository.PastWindowSpending
import com.pennywiseai.tracker.data.repository.budgetPercentUsed
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.HideableMeter
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.WavyMeter
import com.pennywiseai.tracker.ui.components.cards.CadencePill
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.RolloverLine
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.cards.message
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.success
import com.pennywiseai.tracker.ui.theme.warning
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * Per-budget history drill-down. Opened from the Budgets page via the
 * 3-dots menu "View this period history" item. Lists every window for
 * the selected (year, month) — for a Weekly budget that's the per-week
 * sub-list; for Monthly / One-time it's a single entry.
 *
 * Each row carries a "Live" or "Frozen as of …" badge so the user can
 * see which weeks are still accumulating spend (current week in the
 * current month) vs which are frozen snapshots.
 */
@Composable
fun BudgetHistoryScreen(
    onNavigateBack: () -> Unit,
    onNavigateToExchangeRates: () -> Unit = {},
    viewModel: BudgetHistoryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PennyWiseScaffold(
        title = state.budget?.name ?: stringResource(R.string.budget_history_title),
        navigationIcon = {
            IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.budgets_back)
                )
            }
        }
    ) { padding ->
        if (state.isLoading) {
            Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            return@PennyWiseScaffold
        }
        val budget = state.budget
        if (budget == null) {
            Box(modifier = Modifier.padding(padding).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.budget_history_not_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@PennyWiseScaffold
        }

        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxWidth(),
            contentPadding = PaddingValues(
                start = Dimensions.Padding.content,
                end = Dimensions.Padding.content,
                top = Dimensions.Padding.content,
                bottom = Dimensions.Component.bottomBarHeight + Spacing.md
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
        ) {
            // Summary card — period, total spent, displayed window range
            item {
                PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            CadencePill(periodType = budget.periodType)
                            Text(text = monthLabel(state.yearMonth), style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        Text(
                            text = stringResource(
                                R.string.budgets_amount_of,
                                CurrencyFormatter.formatCurrency(state.totalSpent, state.currency),
                                CurrencyFormatter.formatCurrency(state.budgetAmount, state.currency)
                            ),
                            style = PennyWiseText.amountLarge
                        )
                        if (state.budgetAmount.signum() > 0) HideableMeter(hidden = AmountPrivacy.hidden) {
                            val fraction = state.totalSpent.toFloat() / state.budgetAmount.toFloat()
                            WavyMeter(
                                fraction = fraction,
                                color = usedColor(fraction * 100f),
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                        }
                        val longFormatter = AppDates.dateFormatter()
                        Text(
                            text = stringResource(
                                R.string.budget_history_window,
                                state.displayedWindowStart.format(longFormatter),
                                state.displayedWindowEnd.format(longFormatter)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (state.displayedIsLive) {
                            Spacer(modifier = Modifier.height(Spacing.xs))
                            LiveBadge()
                        } else {
                            Spacer(modifier = Modifier.height(Spacing.xs))
                            FrozenBadge(state.displayedCapDate)
                        }
                    }
                }
            }

            // Per-window list
            item {
                SectionHeaderV2(
                    title = when (budget.periodType) {
                        BudgetPeriodType.WEEKLY -> stringResource(R.string.budget_history_per_week)
                        BudgetPeriodType.MONTHLY -> stringResource(R.string.budget_history_cycle)
                        BudgetPeriodType.CUSTOM -> stringResource(R.string.budget_history_range)
                    },
                    modifier = Modifier.padding(top = Spacing.sm, bottom = Spacing.Layout.headerToContent)
                )
            }
            itemsIndexed(state.windowHistory) { index, window ->
                HistoryRow(
                    window = window,
                    position = ListItemPosition.from(index, state.windowHistory.size),
                    currency = state.currency,
                    isDisplayed = window.window.start == state.displayedWindowStart &&
                        window.window.end == state.displayedWindowEnd,
                    isCurrentPeriod = state.yearMonth == YearMonth.now(),
                    onClick = { viewModel.loadBreakdown(window.window) }
                )
            }
        }

        // Per-window breakdown sheet — rendered when a row is tapped.
        // ModalBottomSheet is hosted at the screen level (not inside
        // the LazyColumn) so it doesn't get clipped by the scroll
        // container and so the dismiss gesture covers the full screen.
        if (state.breakdown != null || state.isLoadingBreakdown) {
            BreakdownSheet(
                breakdown = state.breakdown,
                isLoading = state.isLoadingBreakdown,
                currency = state.currency,
                onDismiss = { viewModel.dismissBreakdown() },
                onAddRate = onNavigateToExchangeRates
            )
        }
    }
}

@Composable
private fun HistoryRow(
    window: PastWindowSpending,
    position: ListItemPosition,
    currency: String,
    isDisplayed: Boolean,
    isCurrentPeriod: Boolean,
    onClick: () -> Unit
) {
    val shortFormatter = AppDates.dayMonthFormatter()
    GroupedRow(position = position, onClick = onClick) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        R.string.budgets_date_range,
                        window.window.start.format(shortFormatter),
                        window.window.end.format(shortFormatter)
                    ),
                    style = PennyWiseText.rowTitle,
                    modifier = Modifier.weight(1f)
                )
                if (isDisplayed) {
                    Text(
                        text = stringResource(R.string.budget_history_current),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .background(
                                color = MaterialTheme.colorScheme.primary,
                                shape = CircleShape
                            )
                            .padding(horizontal = Spacing.sm, vertical = Spacing.xxs)
                    )
                }
            }
            Text(
                text = CurrencyFormatter.formatCurrency(window.spent, currency),
                style = PennyWiseText.amountMedium
            )
            // As on the cards: a carry of exactly 0 isn't worth a line.
            window.carry?.takeIf { it.incomplete || it.amount.amount.signum() != 0 }?.let { carry ->
                Text(
                    text = if (carry.gap != null) {
                        stringResource(carry.gap.message)
                    } else {
                        stringResource(
                            R.string.budget_history_carried,
                            carry.amount.format(signPrefix = if (carry.amount.isPositive) "+" else "")
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when {
                window.isLive && isCurrentPeriod -> LiveBadge()
                window.window.start.isAfter(LocalDate.now()) -> StatusBadge(stringResource(R.string.budget_history_not_started))
                else -> FrozenBadge(window.capDate)
            }
        }
    }
}

@Composable
private fun LiveBadge() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Box(
            modifier = Modifier
                .size(Spacing.sm)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
        )
        Text(
            text = stringResource(R.string.budget_history_live),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun FrozenBadge(capDate: LocalDate) {
    StatusBadge(stringResource(R.string.budget_history_frozen, capDate.format(AppDates.dateFormatter())))
}

@Composable
private fun StatusBadge(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Box(
            modifier = Modifier
                .size(Spacing.sm)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurfaceVariant)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun monthLabel(yearMonth: YearMonth): String {
    val formatter = AppDates.pattern("MMMM yyyy")
    return yearMonth.format(formatter)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BreakdownSheet(
    breakdown: com.pennywiseai.tracker.data.repository.WindowBreakdown?,
    isLoading: Boolean,
    currency: String,
    onDismiss: () -> Unit,
    onAddRate: () -> Unit = {}
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val longFormatter = AppDates.dateFormatter()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = Dimensions.Padding.content,
                    end = Dimensions.Padding.content,
                    bottom = Dimensions.Component.bottomBarHeight + Spacing.md
                ),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (isLoading || breakdown == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.lg),
                    contentAlignment = Alignment.Center
                ) {
                    LoadingIndicator()
                }
                return@Column
            }

            val window = breakdown.window
            val totalActual = breakdown.totalActual
            val totalBudget = breakdown.totalBudget
            val pctUsed = budgetPercentUsed(totalActual, totalBudget, breakdown.carry?.amount?.amount ?: BigDecimal.ZERO)
            val remaining = totalBudget - totalActual
            val isOver = totalActual > totalBudget

            Text(
                text = stringResource(
                    R.string.budgets_date_range,
                    window.start.format(longFormatter),
                    window.end.format(longFormatter)
                ),
                style = MaterialTheme.typography.titleMedium
            )
            // The limit, and how rollover made it up, so "X remaining" below has context.
            if (breakdown.hasLimit) {
                Text(
                    text = stringResource(
                        R.string.budgets_amount_of,
                        CurrencyFormatter.formatCurrency(totalActual, currency),
                        CurrencyFormatter.formatCurrency(totalBudget, currency)
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            breakdown.carry?.let { carry ->
                RolloverLine(
                    limit = totalBudget,
                    carry = carry.amount.amount,
                    gap = carry.gap,
                    currency = currency,
                    onAddRate = onAddRate
                )
            }
            if (breakdown.isTrackingAll) {
                Text(
                    text = stringResource(R.string.budgets_tracking_all),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Per-category list. For Tracking-All budgets the list is
            // empty (no per-cat allocations); we show the total instead
            // and skip the list.
            if (!breakdown.isTrackingAll && breakdown.categorySpending.isNotEmpty()) {
                Spacer(modifier = Modifier.height(Spacing.xs))
                SectionHeaderV2(title = stringResource(R.string.budget_history_categories), topSpacing = Spacing.none)
                GroupedList {
                    breakdown.categorySpending.forEachIndexed { index, cat ->
                        GroupedRow(position = ListItemPosition.from(index, breakdown.categorySpending.size)) {
                            Box(
                                Modifier.size(Dimensions.Icon.avatar).clip(CircleShape)
                                    .background(CategoryMapping.colorFor(cat.categoryName).copy(alpha = Dimensions.Alpha.categoryTint)),
                                contentAlignment = Alignment.Center
                            ) {
                                CategoryIcon(
                                    category = cat.categoryName,
                                    size = Dimensions.Icon.inline,
                                    washAlpha = Dimensions.Alpha.categoryTint,
                                    decorative = true
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                Text(categoryLabel(cat.categoryName), style = PennyWiseText.rowTitle)
                                val actual = CurrencyFormatter.formatCurrency(cat.actualAmount, currency)
                                val hasLimit = cat.budgetAmount.signum() > 0
                                Text(
                                    if (hasLimit) stringResource(
                                        R.string.budgets_amount_of,
                                        actual,
                                        CurrencyFormatter.formatCurrency(cat.budgetAmount, currency)
                                    ) else actual,
                                    style = PennyWiseText.rowSubtitle
                                )
                                if (hasLimit && !AmountPrivacy.hidden) {
                                    WavyMeter(
                                        fraction = cat.percentageUsed / 100f,
                                        color = usedColor(cat.percentageUsed),
                                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        dense = true
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(Spacing.xs))
            // "Over by ••••" vs "•••• left" tells the status the hidden figures would; the "X of Y" line above stays.
            if (!AmountPrivacy.hidden) Text(
                text = when {
                    isOver -> stringResource(R.string.budgets_over_by, CurrencyFormatter.formatCurrency(-remaining, currency))
                    remaining > BigDecimal.ZERO -> stringResource(R.string.budgets_remaining, CurrencyFormatter.formatCurrency(remaining, currency))
                    else -> stringResource(R.string.budget_history_zero_remaining)
                },
                style = MaterialTheme.typography.titleSmall,
                color = if (isOver) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface
            )
            if (breakdown.hasLimit) HideableMeter(hidden = AmountPrivacy.hidden) {
                WavyMeter(
                    fraction = pctUsed / 100f,
                    color = usedColor(pctUsed),
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
            }
        }
    }
}

/** A spending meter's colour by how much is used: the thresholds the budget cards turn at. */
@Composable
private fun usedColor(percentUsed: Float): Color = when {
    percentUsed >= 90f -> MaterialTheme.colorScheme.error
    percentUsed >= 70f -> MaterialTheme.colorScheme.warning
    else -> MaterialTheme.colorScheme.success
}
