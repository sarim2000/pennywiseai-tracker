package com.pennywiseai.tracker.presentation.accounts

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.TransferRows
import com.pennywiseai.tracker.domain.model.AccountType
import com.pennywiseai.tracker.domain.spending.CardTotals
import com.pennywiseai.tracker.ui.animations.pwCollapse
import com.pennywiseai.tracker.ui.animations.pwExpand
import com.pennywiseai.tracker.ui.components.*
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.cards.TransactionCornerBadge
import com.pennywiseai.tracker.ui.components.cards.needsCategory
import com.pennywiseai.tracker.ui.components.skeleton.TransactionItemSkeleton
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.spending
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountDetailScreen(
    onNavigateBack: () -> Unit,
    onTransactionClick: (Long) -> Unit,
    /** This account's transactions from the first day to the last, in the currency given. */
    onOpenTransactions: (accountKey: String, start: LocalDate, end: LocalDate, currency: String) -> Unit = { _, _, _, _ -> },
    /** Opens the form for a new bill, such as a loan's EMI. */
    onAddBill: () -> Unit = {},
    viewModel: AccountDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedDateRange by viewModel.selectedDateRange.collectAsStateWithLifecycle()
    val splitCounts by viewModel.splitCounts.collectAsStateWithLifecycle()
    val today by viewModel.today.collectAsStateWithLifecycle()

    // The balance chart's state lives here, not in its card, which leaves composition when
    // scrolled away. A selected point is saved with the range and currency it was picked in,
    // so another range drops it, and it goes with the chart (collapsed, or amounts hidden).
    var chartExpanded by rememberSaveable { mutableStateOf(false) }
    var showUpdateValue by rememberSaveable { mutableStateOf(false) }
    var balanceSelection by rememberSaveable { mutableStateOf<String?>(null) }
    val chartReady = uiState.balanceChartRange == selectedDateRange
    val balanceBuckets = rememberBalanceBuckets(uiState.balanceChartData)
    val balanceScope = "${selectedDateRange.name}|${uiState.balanceChartData.firstOrNull()?.currency}"
    val selectedBalance = balanceSelection
        ?.takeIf { chartReady && chartExpanded && !AmountPrivacy.hidden }
        ?.takeIf { it.substringBeforeLast('|') == balanceScope }
        ?.let { runCatching { LocalDateTime.parse(it.substringAfterLast('|')) }.getOrNull() }
        .let(balanceBuckets::indexOfKey)
    val clearBalanceSelection = AmountPrivacy.hidden || !chartExpanded || (chartReady && selectedBalance == null)
    LaunchedEffect(clearBalanceSelection) {
        if (clearBalanceSelection) balanceSelection = null
    }
    ClearSelectionOnBack(selected = selectedBalance != null) { balanceSelection = null }

    // A new day can close a statement or make a bill overdue, with nothing else changing.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        viewModel.refreshDate()
        onPauseOrDispose { }
    }

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    uiState.currentBalance?.takeIf { showUpdateValue }?.let { account ->
        UpdateInvestmentDialog(
            account = account,
            invested = uiState.invested,
            onDismiss = { showUpdateValue = false },
            onConfirm = { value, invested ->
                viewModel.updateInvestment(value, invested)
                showUpdateValue = false
            }
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = AccountBalanceEntity.accountLabel(uiState.bankName, uiState.accountLast4),
                hasBackButton = true,
                navigationContent = {
                    BackButton(onNavigateBack)
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        val lazyListState = rememberLazyListState()
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .background(MaterialTheme.colorScheme.background)
                .overScrollVertical(),
            contentPadding = PaddingValues(
                start = Dimensions.Padding.content,
                end = Dimensions.Padding.content,
                top = Dimensions.Padding.content + paddingValues.calculateTopPadding(),
                bottom = paddingValues.calculateBottomPadding() + Spacing.Layout.scrollBottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            flingBehavior = rememberOverscrollFlingBehavior { lazyListState }
        ) {
            // Current Balance Card
            item {
                CurrentBalanceCard(
                    balance = uiState.currentBalance?.balance ?: BigDecimal.ZERO,
                    creditLimit = uiState.currentBalance?.takeIf(CardTotals::hasLimit)?.creditLimit,
                    isLoan = uiState.currentBalance?.isLoan == true,
                    isCard = uiState.currentBalance?.isCreditCard == true,
                    bankName = uiState.bankName,
                    accountLast4 = uiState.accountLast4,
                    accountCurrency = uiState.accountCurrency,
                    billedOutstanding = uiState.billedOutstanding,
                    unbilledOutstanding = uiState.unbilledOutstanding,
                    isInvestment = uiState.currentBalance?.isInvestment == true,
                    invested = uiState.invested,
                    onUpdateValue = { showUpdateValue = true }
                )
            }

            uiState.cardBill?.let { status ->
                item(key = "card_bill") {
                    CardBillCard(status = status, onSave = viewModel::setCardBill, onClear = viewModel::clearCardBill)
                }
            }

            uiState.loanEmi?.let { emi ->
                item(key = "loan_emi") {
                    LoanEmiCard(emi = emi, today = today, onLink = viewModel::linkEmi, onAddBill = onAddBill)
                }
            }

            // Date Range Filter
            item {
                DateRangeFilter(
                    selectedRange = selectedDateRange,
                    onRangeSelected = { range ->
                        if (range != selectedDateRange) balanceSelection = null
                        viewModel.selectDateRange(range)
                    }
                )
            }

            // Balance Chart (Expandable) - Updates based on selected timeframe.
            // Its line and axis show the balance, so it goes while amounts are hidden.
            if (chartReady && balanceBuckets.isNotEmpty() && !AmountPrivacy.hidden) {
                item {
                    val accountKey = TransferRows.accountKey(uiState.bankName, uiState.accountLast4)
                    ExpandableBalanceChart(
                        // The balances' own currency, which the display currency isn't in unified mode.
                        primaryCurrency = uiState.balanceChartData.first().currency,
                        buckets = balanceBuckets,
                        selectedTimeframe = stringResource(selectedDateRange.labelRes),
                        expanded = chartExpanded,
                        onToggleExpanded = {
                            chartExpanded = !chartExpanded
                            if (!chartExpanded) balanceSelection = null
                        },
                        selectedIndex = selectedBalance,
                        onSelect = { index ->
                            balanceSelection = index?.let { "$balanceScope|${balanceBuckets[it].from}" }
                        },
                        onOpenTransactions = { bucket ->
                            onOpenTransactions(
                                accountKey,
                                bucket.from.toLocalDate(),
                                bucket.to.toLocalDate(),
                                bucket.point.currency
                            )
                        }
                    )
                }
            }

            // Summary Statistics: income and spending, which an investment account has none of.
            if (uiState.currentBalance?.isInvestment != true) {
                item {
                    SummaryStatistics(
                        totalIncome = uiState.totalIncome,
                        totalExpenses = uiState.totalExpenses,
                        netBalance = uiState.netBalance,
                        period = stringResource(selectedDateRange.labelRes),
                        primaryCurrency = uiState.primaryCurrency,
                        hasMultipleCurrencies = uiState.hasMultipleCurrencies
                    )
                }
            }

            // Transactions Header
            item {
                SectionHeaderV2(
                    title = stringResource(R.string.account_detail_transactions_header, uiState.transactions.size)
                )
            }

            // Transaction List
            if (uiState.transactions.isEmpty() && !uiState.isLoading) {
                item {
                    PennyWiseEmptyState(
                        icon = Icons.Outlined.Receipt,
                        headline = stringResource(R.string.account_detail_empty_title),
                        description = stringResource(R.string.account_detail_empty_description)
                    )
                }
            } else {
                items(
                    items = uiState.transactions,
                    key = { it.id }
                ) { transaction ->
                    AccountTransactionItem(
                        transaction = transaction,
                        splitCount = splitCounts[transaction.id] ?: 0,
                        viewedAccountKey = TransferRows.accountKey(uiState.bankName, uiState.accountLast4),
                        accountCurrency = uiState.accountCurrency,
                        onClick = { onTransactionClick(transaction.id) },
                        modifier = Modifier.animateItem()
                    )
                }
            }

            // Loading State
            if (uiState.isLoading) {
                item {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        repeat(5) {
                            TransactionItemSkeleton()
                        }
                    }
                }
            }
        }
    }
}

/**
 * The balance chart in a card that opens from its header, so a tap or drag on the chart reads
 * a point instead of closing the card. A selected point is read out under the chart.
 */
@Composable
private fun ExpandableBalanceChart(
    primaryCurrency: String,
    buckets: List<BalanceBucket>,
    selectedTimeframe: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    selectedIndex: Int?,
    onSelect: (Int?) -> Unit,
    onOpenTransactions: (BalanceBucket) -> Unit
) {
    val seeTransactions = stringResource(R.string.chart_selection_see_transactions)
    val fullDate = AppDates.dateFormatter()
    PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dimensions.Component.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onToggleExpanded),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ShowChart,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(Dimensions.Icon.medium)
                        )
                        Text(
                            text = stringResource(R.string.account_detail_balance_trend),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = selectedTimeframe,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 28.dp)
                    )
                }

                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) stringResource(R.string.accounts_collapse) else stringResource(R.string.accounts_expand),
                    modifier = Modifier
                        .size(Dimensions.Icon.medium)
                        .rotate(if (expanded) 180f else 0f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = pwExpand(),
                exit = pwCollapse()
            ) {
                Column {
                    Spacer(modifier = Modifier.height(Spacing.md))
                    BalanceChart(
                        buckets = buckets,
                        primaryCurrency = primaryCurrency,
                        selectedIndex = selectedIndex,
                        // Closing: the chart is on its way out and takes no touches.
                        onSelect = if (expanded) onSelect else null
                    )
                    ChartSelectionReadout(
                        readout = selectedIndex?.takeIf { expanded }?.let { index ->
                            val bucket = buckets[index]
                            val (dates, amount) = bucket.readout(PointSpan.DAY) { it.format(fullDate) }
                            ChartReadout(
                                label = dates,
                                amount = amount,
                                primaryAction = ChartReadoutAction(seeTransactions) { onOpenTransactions(bucket) }
                            )
                        },
                        onClear = { onSelect(null) },
                        modifier = Modifier.padding(top = Spacing.md)
                    )
                }
            }
        }
    }
}

@Composable
private fun CurrentBalanceCard(
    balance: BigDecimal,
    creditLimit: BigDecimal? = null,
    isLoan: Boolean = false,
    isCard: Boolean = false,
    bankName: String,
    accountLast4: String,
    accountCurrency: String,
    billedOutstanding: BigDecimal? = null,
    unbilledOutstanding: BigDecimal? = null,
    isInvestment: Boolean = false,
    invested: BigDecimal? = null,
    onUpdateValue: () -> Unit = {}
) {
    // A limit left over from an account re-typed from credit card to another type is ignored (#792).
    val isCreditCard = creditLimit != null && !isLoan && !isInvestment

    val billedSplit: @Composable () -> Unit = {
        // Show billed/unbilled split when statement day is configured
        if (billedOutstanding != null && unbilledOutstanding != null) {
            Spacer(modifier = Modifier.height(Spacing.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = CurrencyFormatter.formatCurrency(billedOutstanding, accountCurrency),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = stringResource(R.string.account_detail_billed),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = CurrencyFormatter.formatCurrency(unbilledOutstanding, accountCurrency),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.credit
                    )
                    Text(
                        text = stringResource(R.string.account_detail_unbilled),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (isCreditCard) {
                // Credit card layout
                Text(
                    text = stringResource(R.string.account_detail_available_credit),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    // creditLimit is the card's TOTAL limit; the figure labelled
                    // "Available Credit" must be what's left of it after the
                    // outstanding shown below, as on the Manage Accounts card.
                    text = CurrencyFormatter.formatCurrency(
                        BalanceCalculator.availableCredit(creditLimit, balance),
                        accountCurrency
                    ),
                    style = MaterialTheme.typography.headlineMedium.money(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                // Show outstanding balance if any
                if (balance > BigDecimal.ZERO) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = stringResource(R.string.account_detail_outstanding, CurrencyFormatter.formatCurrency(balance, accountCurrency)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    billedSplit()
                } else if (showsAsCredit(balance)) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = stringResource(R.string.card_credit_balance_amount, CurrencyFormatter.formatCurrency(balance.abs(), accountCurrency)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.income
                    )
                }
            } else {
                val inCredit = isCard && showsAsCredit(balance)
                // Regular account layout
                Text(
                    text = stringResource(
                        when {
                            inCredit -> R.string.card_credit_balance
                            // A card with no limit set owes its balance too.
                            isLoan || isCard -> R.string.manage_accounts_outstanding
                            isInvestment -> R.string.investment_current_value
                            else -> R.string.account_detail_current_balance
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = CurrencyFormatter.formatCurrency(if (inCredit) balance.abs() else balance, accountCurrency),
                    style = MaterialTheme.typography.headlineMedium.money(),
                    fontWeight = FontWeight.Bold,
                    color = if (inCredit) MaterialTheme.colorScheme.income else MaterialTheme.colorScheme.onSurface
                )
                if (isInvestment && invested != null) InvestedAndGain(invested, balance, accountCurrency)
                if (isCard && balance > BigDecimal.ZERO) billedSplit()
            }

            Spacer(modifier = Modifier.height(if (isInvestment) Spacing.md else Spacing.xs))
            Row(
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when {
                        isCreditCard || isCard -> Icons.Default.CreditCard
                        isLoan -> AccountType.LOAN.icon
                        isInvestment -> AccountType.INVESTMENT.icon
                        else -> Icons.Default.AccountBalance
                    },
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.small),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = AccountBalanceEntity.accountLabel(bankName, accountLast4),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isInvestment) {
                Spacer(modifier = Modifier.height(Spacing.md))
                FilledTonalButton(onClick = onUpdateValue, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.investment_update_value))
                }
                Spacer(modifier = Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(R.string.investment_transfers_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** What was put into an investment, and what it made or lost on top of that. */
@Composable
private fun InvestedAndGain(invested: BigDecimal, value: BigDecimal, currency: String) {
    val gain = value - invested
    Spacer(modifier = Modifier.height(Spacing.md))
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        LabelledAmount(
            stringResource(R.string.investment_invested),
            CurrencyFormatter.formatCurrency(invested, currency),
            MaterialTheme.colorScheme.onSurface
        )
        LabelledAmount(
            stringResource(if (gain.signum() < 0) R.string.investment_loss else R.string.investment_gain),
            CurrencyFormatter.formatCurrency(gain.abs(), currency),
            when (gain.signum()) {
                1 -> MaterialTheme.colorScheme.income
                -1 -> MaterialTheme.colorScheme.expense
                else -> MaterialTheme.colorScheme.onSurface
            }
        )
    }
}

@Composable
private fun LabelledAmount(label: String, amount: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(amount, style = MaterialTheme.typography.titleMedium.money(), color = color)
    }
}

@Composable
private fun SummaryStatistics(
    totalIncome: BigDecimal,
    totalExpenses: BigDecimal,
    netBalance: BigDecimal,
    period: String,
    primaryCurrency: String,
    hasMultipleCurrencies: Boolean = false
) {
    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content)
        ) {
            Text(
                text = period,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(Spacing.md))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatisticItem(
                    label = stringResource(R.string.account_detail_income),
                    value = formatWithEstimatedDisplay(totalIncome, primaryCurrency, hasMultipleCurrencies),
                    icon = Icons.AutoMirrored.Filled.TrendingUp,
                    color = MaterialTheme.colorScheme.income
                )
                StatisticItem(
                    label = stringResource(R.string.account_detail_expenses),
                    value = formatWithEstimatedDisplay(totalExpenses, primaryCurrency, hasMultipleCurrencies),
                    icon = Icons.AutoMirrored.Filled.TrendingDown,
                    color = MaterialTheme.colorScheme.spending
                )
                StatisticItem(
                    label = stringResource(R.string.account_detail_net),
                    value = formatWithEstimatedDisplay(netBalance, primaryCurrency, hasMultipleCurrencies),
                    icon = Icons.Default.AccountBalanceWallet,
                    color = if (netBalance >= BigDecimal.ZERO) {
                        MaterialTheme.colorScheme.income
                    } else {
                        MaterialTheme.colorScheme.expense
                    }
                )
            }
        }
    }
}

/**
 * Formats currency with estimated display for multi-currency accounts
 */
@Composable
private fun formatWithEstimatedDisplay(
    amount: BigDecimal,
    currency: String,
    hasMultipleCurrencies: Boolean
): String {
    val formattedAmount = CurrencyFormatter.formatCurrency(amount, currency)
    return if (hasMultipleCurrencies) {
        stringResource(R.string.account_detail_estimated_amount, formattedAmount)
    } else {
        formattedAmount
    }
}

@Composable
private fun StatisticItem(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    color: Color
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.Icon.medium),
            tint = color
        )
        Spacer(modifier = Modifier.height(Spacing.xs))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = color
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRangeFilter(
    selectedRange: DateRange,
    onRangeSelected: (DateRange) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        contentPadding = PaddingValues(horizontal = 0.dp)
    ) {
        items(DateRange.values().toList()) { range ->
            FilterChip(
                selected = selectedRange == range,
                shapes = FilterChipDefaults.shapes(),
                onClick = { onRangeSelected(range) },
                label = { Text(stringResource(range.labelRes)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    }
}

@Composable
private fun AccountTransactionItem(
    transaction: TransactionEntity,
    splitCount: Int,
    /** This screen's account, `"${bankName}_${accountLast4}"`: signs a transfer by its direction. */
    viewedAccountKey: String,
    accountCurrency: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val amountColor = when (transaction.transactionType) {
        TransactionType.INCOME -> MaterialTheme.colorScheme.income
        TransactionType.EXPENSE -> MaterialTheme.colorScheme.spending
        TransactionType.CREDIT -> MaterialTheme.colorScheme.credit
        TransactionType.TRANSFER -> MaterialTheme.colorScheme.transfer
        TransactionType.INVESTMENT -> MaterialTheme.colorScheme.investment
    }
    // Same sign convention as TransactionItem, so expense vs income reads without colour.
    val amountPrefix = when (transaction.transactionType) {
        TransactionType.INCOME -> "+"
        TransactionType.EXPENSE, TransactionType.CREDIT, TransactionType.INVESTMENT -> "-"
        TransactionType.TRANSFER -> TransferRows.transferSign(transaction, viewedAccountKey)
    }
    // "Transfer ••5202 → ••0100" names both sides, so a transfer reads the same in either account's list.
    val title = TransferRows.routeTitle(transaction, stringResource(R.string.txn_item_tag_transfer))
        ?: transaction.merchantName

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onClick() },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    BrandIcon(
                        merchantName = transaction.merchantName,
                        category = transaction.category,
                        size = Dimensions.Icon.avatarLarge,
                        showBackground = true
                    )
                    // The row names neither category nor status, so the badge says it.
                    TransactionCornerBadge(
                        merchantName = transaction.merchantName,
                        category = transaction.category,
                        backdrop = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.align(Alignment.BottomEnd),
                        unsorted = transaction.needsCategory(splitCount),
                        splitCount = splitCount,
                        transfer = transaction.transactionType == TransactionType.TRANSFER,
                        describe = true
                    )
                }

                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = transaction.dateTime.format(
                                AppDates.dayMonthTimeFormatter()
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Show balance after if available, and only when it's this account's:
                        // a transfer listed here by its other side carries that side's balance.
                        transaction.balanceAfter?.takeIf { TransferRows.balanceAfterBelongsTo(transaction, viewedAccountKey) }?.let { balance ->
                            Text(
                                text = stringResource(R.string.account_detail_balance_after, CurrencyFormatter.formatCurrency(balance, accountCurrency)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = CurrencyFormatter.signed(amountPrefix, CurrencyFormatter.formatCurrency(transaction.amount, transaction.currency)),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = amountColor
                )

                // Transaction type indicator
                when (transaction.transactionType) {
                    TransactionType.CREDIT -> Icon(
                        Icons.Default.CreditCard,
                        contentDescription = stringResource(R.string.account_detail_type_credit),
                        modifier = Modifier.size(Dimensions.Icon.small),
                        tint = amountColor
                    )
                    TransactionType.TRANSFER -> Icon(
                        Icons.Default.SwapHoriz,
                        contentDescription = stringResource(R.string.account_detail_type_transfer),
                        modifier = Modifier.size(Dimensions.Icon.small),
                        tint = amountColor
                    )
                    TransactionType.INVESTMENT -> Icon(
                        Icons.AutoMirrored.Filled.ShowChart,
                        contentDescription = stringResource(R.string.account_detail_type_investment),
                        modifier = Modifier.size(Dimensions.Icon.small),
                        tint = amountColor
                    )
                    else -> {}
                }
            }
        }
    }
}
