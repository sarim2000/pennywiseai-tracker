package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.AmountPrivacy
import java.math.BigDecimal

@Composable
fun TransactionTotalsCard(
    income: BigDecimal,
    expenses: BigDecimal,
    netBalance: BigDecimal,
    currency: String,
    availableCurrencies: List<String> = emptyList(),
    onCurrencySelected: (String) -> Unit = {},
    isUnifiedMode: Boolean = false,
    isLoading: Boolean = false,
    // Optional fourth tile: a total the Income/Expenses/Net tiles leave out —
    // credit-card spend, or the transfers/investments a type filter shows
    // (#634, #893). See [extraTotalFor].
    extra: ExtraTotal? = null,
    // Optional heading, e.g. "3 selected".
    title: String? = null,
    isIncomeHiddenByDefault: Boolean = false,
    onUnlockIncome: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val incomeAlpha by animateFloatAsState(
        targetValue = if (isLoading) 0.5f else 1f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "income_alpha"
    )

    val expenseAlpha by animateFloatAsState(
        targetValue = if (isLoading) 0.5f else 1f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "expense_alpha"
    )

    val netAlpha by animateFloatAsState(
        targetValue = if (isLoading) 0.5f else 1f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "net_alpha"
    )

    // The bottom inset only exists to host the optional [CurrencyPickerPill],
    // which floats at BottomEnd of the parent Box. When no pill is rendered
    // (single-currency case) keep the card flush — otherwise a phantom blank
    // band sits under the totals.
    val hasCurrencyPill = availableCurrencies.size > 1 && !isUnifiedMode
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            if (title != null || hasCurrencyPill) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (title != null) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    if (hasCurrencyPill) {
                        CurrencyPickerPill(
                            selectedCurrency = currency,
                            availableCurrencies = availableCurrencies,
                            onCurrencySelected = onCurrencySelected
                        )
                    }
                }
            }
            val dark = isDarkTheme()
            val isIncomeMasked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
            val netColor = when {
                isIncomeMasked -> MaterialTheme.colorScheme.onSurface
                netBalance > BigDecimal.ZERO -> if (!dark) income_light else income_dark
                netBalance < BigDecimal.ZERO -> if (!dark) expense_light else expense_dark
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val incomeColor = if (isIncomeMasked) MaterialTheme.colorScheme.onSurface else if (!dark) income_light else income_dark
            val incomeText = if (isIncomeMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(income, currency)
            val tiles = buildList {
                add(TotalTileData(Icons.AutoMirrored.Filled.TrendingUp, stringResource(R.string.txn_totals_income),
                    incomeText, incomeColor, incomeAlpha, onClick = if (isIncomeMasked) onUnlockIncome else null))
                add(TotalTileData(Icons.AutoMirrored.Filled.TrendingDown, stringResource(R.string.txn_totals_expenses),
                    CurrencyFormatter.formatCurrency(expenses, currency), if (!dark) expense_light else expense_dark, expenseAlpha))
                if (extra != null) {
                    val (extraIcon, extraLabel, extraColor) = when (extra.kind) {
                        ExtraTotalKind.CREDIT -> Triple(Icons.Filled.CreditCard, stringResource(R.string.txn_totals_credit), if (dark) credit_dark else credit_light)
                        ExtraTotalKind.TRANSFER -> Triple(Icons.Filled.SwapHoriz, stringResource(R.string.txn_totals_transfer), if (dark) transfer_dark else transfer_light)
                        ExtraTotalKind.INVESTMENT -> Triple(Icons.AutoMirrored.Filled.ShowChart, stringResource(R.string.txn_totals_invest), if (dark) investment_dark else investment_light)
                    }
                    val isExtraMasked = extra.kind == ExtraTotalKind.INVESTMENT && isIncomeMasked
                    val extraDisplayColor = if (isExtraMasked) MaterialTheme.colorScheme.onSurface else extraColor
                    val extraDisplayText = if (isExtraMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(extra.amount, currency)
                    add(TotalTileData(extraIcon, extraLabel, extraDisplayText, extraDisplayColor, expenseAlpha, onClick = if (isExtraMasked) onUnlockIncome else null))
                }
                val netPrefix = if (netBalance > BigDecimal.ZERO) "+" else ""
                val netText = if (isIncomeMasked) AmountPrivacy.MASK else CurrencyFormatter.signed(netPrefix, CurrencyFormatter.formatCurrency(netBalance, currency))
                add(TotalTileData(Icons.Filled.SettingsEthernet, stringResource(R.string.txn_totals_net),
                    netText, netColor, netAlpha, onClick = if (isIncomeMasked) onUnlockIncome else null))
            }

            // Stack figures one below the other in compact rows so longer numbers
            // never marquee scroll inside narrow tile columns.
            tiles.forEachIndexed { index, tile ->
                if (index == tiles.lastIndex) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        modifier = Modifier.padding(vertical = Spacing.xxs)
                    )
                }
                CompactTotalRow(tile = tile)
            }
        }
    }
}

@Composable
private fun CompactTotalRow(
    tile: TotalTileData,
    modifier: Modifier = Modifier
) {
    val clickMod = if (tile.onClick != null) Modifier.clickable(onClick = tile.onClick) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickMod)
            .padding(vertical = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Icon(
                imageVector = tile.icon,
                contentDescription = tile.label,
                modifier = Modifier.size(Dimensions.Icon.small),
                tint = tile.color
            )
            Text(
                text = tile.label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = tile.amount,
            style = PennyWiseText.amountRow,
            color = tile.color,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.alpha(tile.alpha)
        )
    }
}


@Composable
private fun CurrencyPickerPill(
    selectedCurrency: String,
    availableCurrencies: List<String>,
    onCurrencySelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = Dimensions.Elevation.none,
            modifier = Modifier.clickable { expanded = true }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = selectedCurrency,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = stringResource(R.string.txn_totals_select_currency),
                    modifier = Modifier.size(Dimensions.Icon.small),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = MaterialTheme.shapes.large
        ) {
            availableCurrencies.forEachIndexed { index, currency ->
                SelectableDropdownMenuItem(
                    selected = currency == selectedCurrency,
                    text = { Text(currency) },
                    onClick = {
                        onCurrencySelected(currency)
                        expanded = false
                    },
                    shapes = MenuDefaults.itemShape(index, availableCurrencies.size),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    selectedLeadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null
                        )
                    }
                )
            }
        }
    }
}

enum class ExtraTotalKind { CREDIT, TRANSFER, INVESTMENT }

data class ExtraTotal(val kind: ExtraTotalKind, val amount: BigDecimal)

/**
 * The fourth tile for the totals card. Income/Expenses/Net never include
 * credit-card spend, transfers or investments (Net is cash flow), so a list of
 * only those read ₹0 / ₹0 / ₹0 (#893). Transfer and Investment filters show
 * their own total; the Credit filter and a selection (#634) always show the
 * credit tile, even at zero; otherwise it shows whenever the shown rows have
 * card spend.
 */
internal fun extraTotalFor(totals: FilteredTotals, typeFilter: TransactionTypeFilter, selectionMode: Boolean): ExtraTotal? = when {
    !selectionMode && typeFilter == TransactionTypeFilter.TRANSFER -> ExtraTotal(ExtraTotalKind.TRANSFER, totals.transfer)
    !selectionMode && typeFilter == TransactionTypeFilter.INVESTMENT -> ExtraTotal(ExtraTotalKind.INVESTMENT, totals.investment)
    selectionMode || typeFilter == TransactionTypeFilter.CREDIT || totals.credit.signum() != 0 -> ExtraTotal(ExtraTotalKind.CREDIT, totals.credit)
    else -> null
}

private data class TotalTileData(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val label: String,
    val amount: String,
    val color: androidx.compose.ui.graphics.Color,
    val alpha: Float,
    val onClick: (() -> Unit)? = null
)


