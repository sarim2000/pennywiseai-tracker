package com.pennywiseai.tracker.ui.components.cards

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.AnimatedCurrencyText
import com.pennywiseai.tracker.ui.components.HideableMeter
import com.pennywiseai.tracker.ui.components.WavyMeter
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.GRAPHIC_CONTRAST
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.clickableFillFor
import com.pennywiseai.tracker.ui.theme.expense
import com.pennywiseai.tracker.ui.theme.expense_dark
import com.pennywiseai.tracker.ui.theme.expense_light
import com.pennywiseai.tracker.ui.theme.income
import com.pennywiseai.tracker.ui.theme.income_dark
import com.pennywiseai.tracker.ui.theme.income_light
import com.pennywiseai.tracker.ui.theme.money
import com.pennywiseai.tracker.ui.theme.onColoredFill
import com.pennywiseai.tracker.ui.theme.onSurfaceWash
import com.pennywiseai.tracker.ui.theme.readableToneOn
import com.pennywiseai.tracker.ui.theme.stateLayer
import com.pennywiseai.tracker.ui.theme.tabular
import com.pennywiseai.tracker.ui.theme.warning
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.format.TextStyle as DateTextStyle

/**
 * The overall budget Home's hero leads with: one spending limit on all expenses that
 * runs today, every figure in its one [currency].
 */
@Immutable
data class HomeHeroBudget(
    /** The budget's id, so the budget carousel can leave out the one the hero already shows. */
    val budgetId: Long,
    /** The budget's own name; null when the window is exactly a calendar month. */
    val name: String?,
    val windowStart: LocalDate,
    val spent: BigDecimal,
    val limit: BigDecimal,
    val currency: String,
    /** Days until the window ends, including today. */
    val daysLeft: Int,
    /** Where the window should end at this pace: under (+) or over (−) the limit; null too early to say. */
    val pace: BigDecimal? = null,
) {
    val remaining: BigDecimal get() = limit - spent

    val fractionUsed: Float
        get() = if (limit.signum() > 0) (spent.toFloat() / limit.toFloat()).coerceIn(0f, 1f) else 1f
}

/**
 * Home's hero: a big tonal card with one figure. With an overall [budget] it leads with
 * what's left to spend, a wavy meter and the days left; without one, with this month's
 * spending in [currency] and how it compares to last month. [footer] (Safe to spend) sits
 * at its foot. Tapping it opens the month's detail (the limit, the pace, sparkline,
 * income/expenses/saved, balance) with links to that budget or the month's transactions
 * ([onOpen]); Income and Expenses there open their own rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BalanceCard(
    totalBalance: BigDecimal,
    monthlyChange: BigDecimal,
    /** Null hides the change line (no last-month spending to compare with). */
    monthlyChangePercent: Int?,
    currency: String,
    currentMonthIncome: BigDecimal,
    currentMonthExpenses: BigDecimal,
    currentMonthLent: BigDecimal = BigDecimal.ZERO,
    /** Card purchases left out of [currentMonthExpenses]: a budget's spent counts them. 0 hides the figure. */
    currentMonthOnCards: BigDecimal = BigDecimal.ZERO,
    currentMonthTotal: BigDecimal,
    spendingHistory: List<BigDecimal> = emptyList(),
    lastMonthSpendingHistory: List<BigDecimal> = emptyList(),
    lastMonthSpending: BigDecimal = BigDecimal.ZERO,
    availableCurrencies: List<String>,
    isUnifiedMode: Boolean = false,
    isApproximate: Boolean = false,
    onCurrencySelected: (String) -> Unit,
    isBalanceHidden: Boolean = false,
    onToggleBalanceVisibility: () -> Unit = {},
    /** Shows the accounts' total in the opened card when there are any. */
    hasAccounts: Boolean = false,
    /** Leads with what's left of this budget when set; this month's spending otherwise. */
    budget: HomeHeroBudget? = null,
    /** The last day of the spending cycle, for "days left" without a budget. */
    cycleEnd: LocalDate? = null,
    /** The labelled action: the budget with a [budget], the month's transactions without. */
    onOpen: () -> Unit = {},
    /** Open the rows behind the opened card's Income and Expenses; null leaves the figure inert. */
    onOpenIncome: (() -> Unit)? = null,
    onOpenExpenses: (() -> Unit)? = null,
    onOpenOnCards: (() -> Unit)? = null,
    /** Opens Net worth from a labelled link in the expanded card; null hides the link. */
    onOpenNetWorth: (() -> Unit)? = null,
    /** A row at the card's foot, under the opened detail: Home's Safe to spend. */
    footer: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // The month's figure is Home's hero: a tonal primary card, its text and chips
    // retoned to sit on it.
    val outer = MaterialTheme.colorScheme
    // Nudged a touch where needed, so the card's text still reads while it's pressed or focused.
    // Remembered: a new scheme each frame (the chevron animates) would invalidate the whole card.
    val fill = remember(outer) { outer.primaryContainer.clickableFillFor(outer.onPrimaryContainer) }
    val cardScheme = remember(outer, fill) { outer.onColoredFill(fill, outer.onPrimaryContainer) }
    MaterialTheme(colorScheme = cardScheme) {
        var isExpanded by rememberSaveable { mutableStateOf(false) }
        val view = LocalView.current
        val chevronRotation by animateFloatAsState(
            targetValue = if (isExpanded) 180f else 0f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "chevronRotation"
        )
        val hidden: (BigDecimal, String) -> String = { amount, code ->
            if (isBalanceHidden) MASK else CurrencyFormatter.formatCurrency(amount, code)
        }
        val toggleHidden = {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onToggleBalanceVisibility()
        }
        val changeText = monthlyChangePercent?.let { percent ->
            when {
                isBalanceHidden -> MASK
                monthlyChange >= BigDecimal.ZERO ->
                    stringResource(R.string.balance_card_change_more_same_point, kotlin.math.abs(percent))
                else -> stringResource(R.string.balance_card_change_less_same_point, kotlin.math.abs(percent))
            }
        }
        // Inverted for spending: more spent = red, less = green, each nudged until it reads on
        // the card (a saturated teal card turned the red to 1.3:1); the words say it either way.
        // Text on a mid-tone card can only be near white or black, so a trend arrow (a mark,
        // 3:1) keeps the hue there and says the direction without colour.
        val change = when {
            monthlyChangePercent == 0 || isBalanceHidden -> null
            monthlyChange >= BigDecimal.ZERO -> ChangeTrend(outer.expense, ExpenseTones, up = true)
            else -> ChangeTrend(outer.income, IncomeTones, up = false)
        }
        val changeColor = change?.let { it.color.textOn(fill, it.tones) } ?: MaterialTheme.colorScheme.onSurfaceVariant
        val changeIcon: (@Composable () -> Unit)? = change?.let { trend -> { ChangeArrow(trend, fill) } }
        val showCurrencyChip = availableCurrencies.size > 1 && !isUnifiedMode

        Surface(
            onClick = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                isExpanded = !isExpanded
            },
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = fill,
            // The card's ink, as onColoredFill nudged it: it's also the press and focus layer.
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                HeroHeader(
                    label = heroLabel(budget),
                    isBalanceHidden = isBalanceHidden,
                    onToggleBalanceVisibility = toggleHidden,
                    // With a budget the hero's figures are all in its currency; the
                    // month's currency picker sits with the month's spending, when opened.
                    currencyChip = if (budget == null && showCurrencyChip) {
                        { OnWash(outer, fill) { CurrencyChip(currency, availableCurrencies, onCurrencySelected) } }
                    } else {
                        null
                    },
                )
                val heroStyle = PennyWiseText.heroAmount
                // A different figure is a first show, not a change of value, so it swaps
                // without rolling: another currency (amounts can't be compared), month spend
                // vs a budget's remainder, another budget, or crossing from left to over.
                val heroCurrency = budget?.currency ?: currency
                key(heroCurrency, budget?.budgetId, budget?.let { it.remaining.signum() < 0 }) {
                    AnimatedCurrencyText(
                        text = if (budget != null) {
                            hidden(budget.remaining.abs(), budget.currency)
                        } else {
                            hidden(currentMonthExpenses, currency)
                        },
                        style = heroStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        // A long amount shrinks to fit rather than wrapping mid-number.
                        autoSize = TextAutoSize.StepBased(PennyWiseText.autoSizeFloor, heroStyle.fontSize),
                        decimalSeparator = CurrencyFormatter.decimalSeparator(heroCurrency),
                    )
                }
                // Hidden amounts hide the meter too: a known limit and its fill give the spend away.
                if (budget != null) HideableMeter(hidden = isBalanceHidden) { BudgetMeter(budget = budget, outer = outer, containerColor = fill) }
                HeroFooter(
                    line = if (budget != null) daysLeftText(budget.daysLeft) else monthLine(cycleEnd),
                    lineColor = MaterialTheme.colorScheme.onSurface,
                    trailing = when {
                        budget == null -> changeText
                        // Over: how far is above, so say of what. Opened, the details below say it.
                        budget.remaining.signum() < 0 && !isExpanded && !isBalanceHidden -> stringResource(
                            R.string.budget_card_spent_of,
                            hidden(budget.spent, budget.currency),
                            hidden(budget.limit, budget.currency),
                        )
                        else -> null
                    },
                    trailingColor = if (budget == null) changeColor else MaterialTheme.colorScheme.onSurface,
                    trailingIcon = if (budget == null) changeIcon else null,
                    chevronRotation = chevronRotation,
                    isExpanded = isExpanded,
                )

                AnimatedVisibility(
                    visible = isExpanded,
                    enter = com.pennywiseai.tracker.ui.animations.pwExpand(),
                    exit = com.pennywiseai.tracker.ui.animations.pwCollapse(),
                ) {
                    Column {
                        if (budget != null) {
                            Spacer(modifier = Modifier.height(Spacing.md))
                            Text(
                                text = stringResource(
                                    R.string.budget_card_spent_of,
                                    hidden(budget.spent, budget.currency),
                                    hidden(budget.limit, budget.currency),
                                ),
                                style = MaterialTheme.typography.bodyLarge.tabular(),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            paceText(budget, hidden)?.let { pace ->
                                Text(
                                    text = pace,
                                    style = MaterialTheme.typography.bodyMedium,
                                    // The card's own ink: red isn't checked against this fill, and the
                                    // wording already says it's over.
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            // The month's spending is under Expenses below; only its currency
                            // and the change on last month are new here.
                            if (showCurrencyChip || changeText != null) {
                                Spacer(modifier = Modifier.height(Spacing.md))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (showCurrencyChip) OnWash(outer, fill) { CurrencyChip(currency, availableCurrencies, onCurrencySelected) }
                                    if (changeText != null) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                        ) {
                                            changeIcon?.invoke()
                                            Text(text = changeText, style = MaterialTheme.typography.bodyMedium, color = changeColor)
                                        }
                                    }
                                }
                            }
                        }
                        MonthDetails(
                            fill = fill,
                            totalBalance = totalBalance,
                            currency = currency,
                            currentMonthIncome = currentMonthIncome,
                            currentMonthExpenses = currentMonthExpenses,
                            currentMonthLent = currentMonthLent,
                            currentMonthOnCards = currentMonthOnCards,
                            currentMonthTotal = currentMonthTotal,
                            spendingHistory = spendingHistory,
                            lastMonthSpendingHistory = lastMonthSpendingHistory,
                            lastMonthSpending = lastMonthSpending,
                            isApproximate = isApproximate,
                            isBalanceHidden = isBalanceHidden,
                            hasAccounts = hasAccounts,
                            onOpenNetWorth = onOpenNetWorth,
                            onOpenIncome = onOpenIncome,
                            onOpenExpenses = onOpenExpenses,
                            onOpenOnCards = onOpenOnCards,
                            actionLabel = stringResource(
                                if (budget != null) R.string.home_hero_view_budget else R.string.home_hero_see_transactions
                            ),
                            onAction = onOpen,
                        )
                    }
                }
                // Safe to spend draws on the app's own surface, so it takes the app's inks, not the card's.
                if (footer != null) MaterialTheme(colorScheme = outer, content = footer)
            }
        }
    }
}

/** Where the budget's window should end at the pace so far; null too early (or too late) to say. */
@Composable
private fun paceText(budget: HomeHeroBudget, format: (BigDecimal, String) -> String): String? {
    val pace = budget.pace ?: return null
    return if (pace.signum() >= 0) {
        stringResource(R.string.home_nudge_under_budget, format(pace, budget.currency))
    } else {
        stringResource(R.string.home_nudge_over_budget, format(pace.abs(), budget.currency))
    }
}

/** "11 days left" in the spending cycle, or null once it's over. */
@Composable
private fun monthLine(cycleEnd: LocalDate?): String? {
    val today = LocalDate.now()
    val days = cycleEnd?.takeIf { !it.isBefore(today) }?.let { ChronoUnit.DAYS.between(today, it).toInt() + 1 }
    return days?.let { daysLeftText(it) }
}

/**
 * The hero's last row: one status line (pace, or days left and the change on last month)
 * and the chevron that says the card opens. The line wraps; the chevron keeps the end.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroFooter(
    line: String?,
    lineColor: Color,
    trailing: String?,
    trailingColor: Color,
    trailingIcon: (@Composable () -> Unit)?,
    chevronRotation: Float,
    isExpanded: Boolean,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        FlowRow(
            modifier = Modifier.weight(1f, fill = false),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (line != null) {
                Text(
                    text = if (trailing != null) "$line ·" else line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = lineColor
                )
            }
            if (trailing != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    trailingIcon?.invoke()
                    Text(text = trailing, style = MaterialTheme.typography.bodyMedium, color = trailingColor)
                }
            }
        }
        // Keep the affordance next to the status, clear of the dock action in landscape.
        Icon(
            imageVector = Icons.Default.KeyboardArrowDown,
            contentDescription = stringResource(if (isExpanded) R.string.card_collapse else R.string.card_expand),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(Dimensions.Icon.inline)
                .rotate(chevronRotation)
        )
    }
}

/** "Left to spend in November", "Over in Groceries", or "Spent this month". */
@Composable
private fun heroLabel(budget: HomeHeroBudget?): String {
    if (budget == null) return stringResource(R.string.balance_card_spent_this_month)
    val over = budget.remaining.signum() < 0
    val name = budget.name
    return if (name == null) {
        val month = budget.windowStart.month.getDisplayName(DateTextStyle.FULL, AppDates.locale())
        stringResource(if (over) R.string.home_hero_over_in_month else R.string.home_hero_left_in_month, month)
    } else {
        stringResource(if (over) R.string.home_hero_over_in_budget else R.string.home_hero_left_in_budget, name)
    }
}

@Composable
private fun daysLeftText(days: Int): String =
    if (days <= 1) stringResource(R.string.home_hero_last_day)
    else pluralStringResource(R.plurals.home_hero_days_left, days, days)

@Composable
private fun HeroHeader(
    label: String,
    isBalanceHidden: Boolean,
    onToggleBalanceVisibility: () -> Unit,
    currencyChip: (@Composable () -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        currencyChip?.invoke()
        IconButton(onClick = onToggleBalanceVisibility, shapes = IconButtonDefaults.shapes()) {
            Icon(
                imageVector = if (isBalanceHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                contentDescription = stringResource(if (isBalanceHidden) R.string.balance_show else R.string.balance_hide),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Dimensions.Icon.inline)
            )
        }
    }
}

/** The budget's wavy meter, standing still: warning from 70% used, error from 90%. */
@Composable
private fun BudgetMeter(budget: HomeHeroBudget, outer: ColorScheme, containerColor: Color) {
    // The app's own colours and track: where they read on the card (the default palettes) they
    // stay. Where primary is the card's own colour (Tako dark) WavyMeter nudges it, and moves
    // the track to a wash of the card's ink.
    // The figures sit right under it, so the meter itself needs no text.
    WavyMeter(
        fraction = budget.fractionUsed,
        color = when {
            budget.remaining.signum() < 0 -> outer.error
            budget.fractionUsed >= WARNING_AT -> outer.warning
            else -> outer.primary
        },
        trackColor = outer.surfaceContainerHighest,
        containerColor = containerColor,
        keepColor = false,
        modifier = Modifier.clearAndSetSemantics { }
    )
}

/** The currency pill on the hero; opens the currency list. */
@Composable
private fun HeroChip(text: String, onClick: () -> Unit, trailingLabel: String) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = Dimensions.Component.chipHeight)
                .padding(horizontal = Spacing.smd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(text = text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = trailingLabel, modifier = Modifier.size(Dimensions.Icon.small))
        }
    }
}

/** The spending currency, as a chip that opens the list of the user's currencies. */
@Composable
private fun CurrencyChip(
    currency: String,
    currencies: List<String>,
    onCurrencySelected: (String) -> Unit,
) {
    Box {
        var showMenu by remember { mutableStateOf(false) }
        HeroChip(
            text = currency,
            onClick = { showMenu = true },
            trailingLabel = stringResource(R.string.balance_card_change_currency)
        )
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
            shape = MaterialTheme.shapes.large
        ) {
            currencies.forEachIndexed { index, code ->
                SelectableDropdownMenuItem(
                    selected = code == currency,
                    text = { Text(code) },
                    onClick = {
                        if (code != currency) onCurrencySelected(code)
                        showMenu = false
                    },
                    shapes = MenuDefaults.itemShape(index, currencies.size),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                )
            }
        }
    }
}

/** The opened card: the month's sparkline, income / expenses / saved, and the accounts' total. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MonthDetails(
    /** The hero's fill: the series colours are nudged to 3:1 on it. */
    fill: Color,
    totalBalance: BigDecimal,
    currency: String,
    currentMonthIncome: BigDecimal,
    currentMonthExpenses: BigDecimal,
    currentMonthLent: BigDecimal,
    currentMonthOnCards: BigDecimal,
    currentMonthTotal: BigDecimal,
    spendingHistory: List<BigDecimal>,
    lastMonthSpendingHistory: List<BigDecimal>,
    lastMonthSpending: BigDecimal,
    isApproximate: Boolean,
    isBalanceHidden: Boolean,
    hasAccounts: Boolean,
    onOpenNetWorth: (() -> Unit)?,
    onOpenIncome: (() -> Unit)?,
    onOpenExpenses: (() -> Unit)?,
    onOpenOnCards: (() -> Unit)?,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(modifier = Modifier.height(Spacing.sm))
        Text(
            text = stringResource(
                R.string.balance_card_last_month_amount,
                if (isBalanceHidden) "••••" else CurrencyFormatter.formatCurrency(lastMonthSpending, currency)
            ),
            style = MaterialTheme.typography.bodyMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Spending sparkline
        if (!isBalanceHidden && spendingHistory.isNotEmpty()) {
            Spacer(modifier = Modifier.height(Spacing.md))
            val expenseColor = MaterialTheme.colorScheme.expense.markOn(fill, ExpenseTones)
            val comparisonColor = MaterialTheme.colorScheme.outline
            BalanceSparkline(
                data = spendingHistory,
                lineColor = expenseColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SPARKLINE_HEIGHT),
                currency = currency,
                isBalanceHidden = isBalanceHidden,
                comparisonData = lastMonthSpendingHistory.ifEmpty { null },
                comparisonLineColor = comparisonColor
            )
            if (lastMonthSpendingHistory.isNotEmpty()) {
                Spacer(modifier = Modifier.height(Spacing.xs))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(Spacing.sm)
                            .background(expenseColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(
                        text = stringResource(R.string.balance_card_this_month),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(Spacing.md))
                    Box(
                        modifier = Modifier
                            .width(Spacing.smd)
                            .height(Spacing.xxs)
                            .background(comparisonColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(
                        text = stringResource(R.string.balance_card_last_month),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(Spacing.md))

        // Income | Expenses | On cards | Lent | Saved: figure over label, no bars or arrows — the card's
        // title already names the month, and the tappable ones ripple. FlowRow so long
        // amounts (a 3-letter "MZN" prefix on big numbers) wrap onto a second line
        // instead of crushing the last column into one character per line.
        FlowRow(
            // Pulled back by the figures' ripple padding, so their text lines up with the card's.
            modifier = Modifier.fillMaxWidth().offset(x = -Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            SummaryItem(
                label = stringResource(R.string.balance_card_summary_income),
                value = if (isBalanceHidden) "••••" else CurrencyFormatter.formatCurrency(currentMonthIncome, currency),
                onClick = onOpenIncome,
            )
            SummaryItem(
                label = stringResource(R.string.balance_card_summary_expenses),
                value = if (isBalanceHidden) "••••" else CurrencyFormatter.formatCurrency(currentMonthExpenses, currency),
                onClick = onOpenExpenses,
            )
            if (currentMonthOnCards > BigDecimal.ZERO) {
                SummaryItem(
                    label = stringResource(R.string.balance_card_summary_on_cards),
                    value = if (isBalanceHidden) "••••" else CurrencyFormatter.formatCurrency(currentMonthOnCards, currency),
                    onClick = onOpenOnCards,
                )
            }
            if (currentMonthLent > BigDecimal.ZERO) {
                SummaryItem(
                    label = stringResource(R.string.balance_card_summary_lent),
                    value = if (isBalanceHidden) "••••" else CurrencyFormatter.formatCurrency(currentMonthLent, currency),
                )
            }
            SummaryItem(
                label = stringResource(R.string.balance_card_summary_saved),
                value = if (isBalanceHidden) "••••" else CurrencyFormatter.formatCurrency(currentMonthTotal, currency),
            )
        }

        // The accounts' total; each account is a tap away under Accounts, not repeated here.
        if (hasAccounts) {
            Spacer(modifier = Modifier.height(Spacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.manage_accounts_summary_held),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    // Wraps at a large font, so the amount keeps its line.
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (isBalanceHidden) {
                        MASK
                    } else {
                        "${CurrencyFormatter.formatCurrency(totalBalance, currency)}${if (isApproximate) "*" else ""}"
                    },
                    style = MaterialTheme.typography.titleSmall.money(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (isApproximate) {
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = stringResource(R.string.balance_card_other_currency_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        // Where to go from here, in one row: the budget or the month's transactions, and Net worth (named for where it goes: it takes off cards and
        // loans, so its figure isn't the total above).
        Spacer(modifier = Modifier.height(Spacing.sm))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.End),
        ) {
            HeroLink(actionLabel, onAction)
            if (onOpenNetWorth != null) HeroLink(stringResource(R.string.net_worth_title), onOpenNetWorth)
        }
        Spacer(modifier = Modifier.height(Spacing.sm))
    }
}

@Composable
private fun HeroLink(label: String, onClick: () -> Unit) {
    // The hero's primary is nudged onto the card (onColoredFill), under its own ripple too.
    TextButton(onClick = onClick, shapes = ButtonDefaults.shapes()) {
        Text(label)
    }
}

/** Expense's light and dark bases: on a coloured card the one that suits the card's tone can still read as red. */
private val ExpenseTones = listOf(expense_light, expense_dark)

/** Income's light and dark bases, as [ExpenseTones]. */
private val IncomeTones = listOf(income_light, income_dark)

/**
 * A semantic colour as a mark on the hero's [fill], at 3:1 there and under the card's press
 * layer: unchanged where it reads, else the most colourful of [tones] that does.
 */
@Composable
private fun Color.markOn(fill: Color, tones: List<Color>) =
    readableToneOn(fill, tones, GRAPHIC_CONTRAST, listOf(MaterialTheme.colorScheme.onSurface.stateLayer()))

/** A semantic colour as text on the hero's [fill], as [markOn] but at 4.5:1. */
@Composable
private fun Color.textOn(fill: Color, tones: List<Color>) =
    readableToneOn(fill, tones, layers = listOf(MaterialTheme.colorScheme.onSurface.stateLayer()))

/** Which way spending moved on last month, in its semantic colour (expense up, income down) and that colour's [tones]. */
private class ChangeTrend(val color: Color, val tones: List<Color>, val up: Boolean)

/** The change's direction as an arrow: a mark, so it keeps more of [ChangeTrend.color]'s hue than text can. */
@Composable
private fun ChangeArrow(trend: ChangeTrend, fill: Color) {
    Icon(
        imageVector = if (trend.up) Icons.AutoMirrored.Filled.TrendingUp else Icons.AutoMirrored.Filled.TrendingDown,
        // The sentence beside it says which way.
        contentDescription = null,
        tint = trend.color.markOn(fill, trend.tones),
        modifier = Modifier.size(Dimensions.Icon.small)
    )
}

/** [content] on the hero's surface wash (the currency chip), in [outer]'s own inks. */
@Composable
private fun OnWash(outer: ColorScheme, fill: Color, content: @Composable () -> Unit) {
    val cardInk = MaterialTheme.colorScheme.onSurface
    val scheme = remember(outer, fill, cardInk) { outer.onSurfaceWash(fill, cardInk) }
    MaterialTheme(colorScheme = scheme, content = content)
}

/**
 * "31 Oct" — day and short month, in the user's locale. A getter, not a cached val: a
 * formatter built once keeps the locale the process started in, so after switching the
 * app language the month stayed in the old one.
 */
internal val SHORT_DATE: DateTimeFormatter get() = AppDates.dayMonthFormatter()

/** One of the opened card's figures over its label; with [onClick], a target that opens its rows. */
@Composable
private fun SummaryItem(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    val target = if (onClick != null) {
        Modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                onClickLabel = stringResource(R.string.home_figure_open_rows),
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }
    // Every figure keeps the touch-target height and padding, so the inert ones line up with the tappable ones.
    Column(
        modifier = target
            .heightIn(min = Dimensions.Component.minTouchTarget)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.money(),
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            // Keep the amount on one line — never break a "MZN52,245.26" into
            // one-character-per-line text when the column gets narrow.
            maxLines = 1,
            softWrap = false,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// The formatter's own mask: the app-wide switch can land a frame before Home's
// isBalanceHidden, and a second, longer mask would flash in between.
private const val MASK = AmountPrivacy.MASK

/** The meter turns warning at this fraction of the limit, and error only over it. */
private const val WARNING_AT = 0.7f

/** Height of the inline spending sparkline inside the expanded card. */
private val SPARKLINE_HEIGHT = Spacing.xxl + Spacing.xl
