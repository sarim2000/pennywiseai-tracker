package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.ui.res.pluralStringResource
import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import android.view.HapticFeedbackConstants
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import com.pennywiseai.tracker.utils.findFragmentActivity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.chipLabel
import com.pennywiseai.tracker.presentation.common.label
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.ui.components.*
import com.pennywiseai.tracker.ui.components.cards.ListItemCardV2
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.filterIcon
import com.pennywiseai.tracker.ui.components.shortLabel
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.DateRangeUtils
import androidx.compose.ui.graphics.Color
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.math.BigDecimal
import com.pennywiseai.tracker.ui.icons.categoryLabel

private enum class CategoryViewType { CHART, LIST }

/** The Transactions slice an Analytics row drills into: its group plus the view's filters. */
data class TransactionsDrillDown(
    val category: String? = null,
    val merchant: String? = null,
    val account: String? = null,
    val tag: String? = null,
    /** A [TransactionTypeFilter] name; null (all types) for Spending, which Transactions can't show. */
    val type: String? = null,
    val period: String? = null,
    val currency: String? = null,
    val startDateEpochDay: Long? = null,
    val endDateEpochDay: Long? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyticsScreen(
    viewModel: AnalyticsViewModel = hiltViewModel(),
    onNavigateToChat: () -> Unit = {},
    onNavigateToTransactions: (TransactionsDrillDown) -> Unit = {},
    onShowTransactions: ((TransactionsDrillDown) -> Unit)? = null,
    isTransactionsTabVisible: Boolean = true,
    onScanSms: (() -> Unit)? = null,
    onNavigateToHome: () -> Unit = {},
    onNavigateToSecuritySettings: (() -> Unit)? = null,
    onNavigateToAppearanceSetting: ((String) -> Unit)? = null,
    onNavigateToSettings: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedPeriod by viewModel.selectedPeriod.collectAsStateWithLifecycle()
    val defaultTypeFilter by viewModel.defaultTypeFilter.collectAsStateWithLifecycle()
    val typesFilter by viewModel.typesFilter.collectAsStateWithLifecycle()
    val transactionTypeFilter by viewModel.transactionTypeFilter.collectAsStateWithLifecycle()
    val selectedCurrency by viewModel.selectedCurrency.collectAsStateWithLifecycle()
    val availableCurrencies by viewModel.availableCurrencies.collectAsStateWithLifecycle()
    val customDateRange by viewModel.customDateRange.collectAsStateWithLifecycle()
    val budgetCycleStartDay by viewModel.budgetCycleStartDay.collectAsStateWithLifecycle()
    val isUnifiedMode by viewModel.isUnifiedMode.collectAsStateWithLifecycle()
    val chartType by viewModel.selectedChartType.collectAsStateWithLifecycle()
    val categoriesFilter by viewModel.categoriesFilter.collectAsStateWithLifecycle()
    val categoryFilter by viewModel.categoryFilter.collectAsStateWithLifecycle()
    val selectedProfileId by viewModel.selectedProfileId.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val accountsFilter by viewModel.accountsFilter.collectAsStateWithLifecycle()
    val accountFilter by viewModel.accountFilter.collectAsStateWithLifecycle()
    val accountOptions by viewModel.accountOptions.collectAsStateWithLifecycle()
    val tagsFilter by viewModel.tagsFilter.collectAsStateWithLifecycle()
    val availableTags by viewModel.availableTags.collectAsStateWithLifecycle()
    val isProEntitled by viewModel.isProEntitled.collectAsStateWithLifecycle()
    val groupBy by viewModel.groupBy.collectAsStateWithLifecycle()
    val trendGranularity by viewModel.trendGranularity.collectAsStateWithLifecycle()
    val trendBuckets by viewModel.trendBuckets.collectAsStateWithLifecycle()
    val selectedTrendBucket by viewModel.selectedTrendBucket.collectAsStateWithLifecycle()
    val multiSeriesTrend by viewModel.multiSeriesTrend.collectAsStateWithLifecycle()
    val cumulativeState by viewModel.cumulativeState.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle()
    var showUpgradeSheet by remember { mutableStateOf(false) }
    var showDateRangePicker by rememberSaveable { mutableStateOf(false) }
    var categoryViewType by rememberSaveable { mutableStateOf(CategoryViewType.CHART) }
    var tagViewType by rememberSaveable { mutableStateOf(CategoryViewType.CHART) }
    var showChartTypeSelector by remember { mutableStateOf(false) }
    var showCurrencyMenu by remember { mutableStateOf(false) }
    var showGroupByMenu by remember { mutableStateOf(false) }

    // Remember scroll position across navigation
    val listState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState()
    }

    // Cache expensive operations
    val timePeriods = remember { TimePeriod.values().toList() }
    val customRangeLabel = remember(customDateRange, AppDates.dateFormatStyle) {
        DateRangeUtils.formatDateRange(customDateRange)
    }
    val periodLabel = selectedPeriod.label
    val periodChipLabel = remember(selectedPeriod, budgetCycleStartDay, customRangeLabel, periodLabel) {
        selectedPeriod.chipLabel(budgetCycleStartDay, customRangeLabel, periodLabel)
    }
    // Carry the custom range through drill-down navigation so the Transactions
    // screen (and its CSV export) shows exactly the slice being viewed here.
    val navStartEpochDay = if (selectedPeriod == TimePeriod.CUSTOM) customDateRange?.first?.toEpochDay() else null
    val navEndEpochDay = if (selectedPeriod == TimePeriod.CUSTOM) customDateRange?.second?.toEpochDay() else null
    // Drill into Transactions for one group, keeping this view's period, currency,
    // type and category filter so the list matches the figure that was tapped.
    val drillDown: (TransactionsDrillDown) -> Unit = { group ->
        onNavigateToTransactions(
            group.copy(
                category = group.category ?: categoriesFilter?.firstOrNull() ?: categoryFilter,
                account = group.account ?: accountsFilter?.firstOrNull(),
                tag = group.tag ?: tagsFilter?.firstOrNull(),
                type = typesFilter.filter { it.inTransactionsList }.joinToString(",") { it.name }.ifEmpty { null } ?: transactionTypeFilter.takeIf { it.inTransactionsList }?.name,
                period = selectedPeriod.name,
                currency = selectedCurrency,
                startDateEpochDay = navStartEpochDay,
                endDateEpochDay = navEndEpochDay
            )
        )
    }
    val primaryVisibleCurrency = availableCurrencies.firstOrNull() ?: selectedCurrency
    val hasCurrencyFilter = !isUnifiedMode &&
            availableCurrencies.size > 1 &&
            selectedCurrency.isNotBlank() &&
            !selectedCurrency.equals(primaryVisibleCurrency, ignoreCase = true)
    val defaultTypes by viewModel.defaultTypes.collectAsStateWithLifecycle()
    val defaultPeriod by viewModel.defaultPeriodFlow.collectAsStateWithLifecycle()
    val defaultGroupBy by viewModel.defaultGroupByFlow.collectAsStateWithLifecycle()
    val defaultCategories by viewModel.defaultCategories.collectAsStateWithLifecycle()
    val defaultAccounts by viewModel.defaultAccounts.collectAsStateWithLifecycle()
    val defaultTags by viewModel.defaultTags.collectAsStateWithLifecycle()
    val isAllTypesSelected = typesFilter.isEmpty() || TransactionTypeFilter.ALL in typesFilter
    val isAllTypesDefault = defaultTypes.isEmpty() || TransactionTypeFilter.ALL in defaultTypes
    val isTypesDefault = if (isAllTypesSelected) isAllTypesDefault else (!isAllTypesDefault && typesFilter == defaultTypes)

    val hasActiveAnalyticsFilter = groupBy != defaultGroupBy ||
            selectedPeriod != defaultPeriod ||
            customDateRange != null ||
            !isTypesDefault ||
            (categoriesFilter ?: emptySet()) != defaultCategories ||
            (accountsFilter ?: emptySet()) != defaultAccounts ||
            (tagsFilter ?: emptySet()) != defaultTags ||
            selectedProfileId != null ||
            hasCurrencyFilter

    val context = LocalContext.current
    val onUnlockIncome: () -> Unit = {
        context.findFragmentActivity()?.let { act ->
            viewModel.unlockIncome(act)
        }
    }
    val isIncomeMasked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
    val isSensitiveFilter = typesFilter.contains(TransactionTypeFilter.INCOME) || typesFilter.contains(TransactionTypeFilter.INVESTMENT)
    val isAllFilter = typesFilter.isEmpty() || typesFilter.contains(TransactionTypeFilter.ALL)
    val isSensitiveOnly = typesFilter.isNotEmpty() && typesFilter.all {
        it == TransactionTypeFilter.INCOME || it == TransactionTypeFilter.INVESTMENT
    }
    val isSummaryMasked = isIncomeMasked && (isSensitiveFilter || isAllFilter)

    // Scroll behaviors for collapsible TopAppBar
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle()
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.analytics_title),
                titleTrailingContent = {
                    if (isIncomeHiddenByDefault) {
                        com.pennywiseai.tracker.ui.components.PrivacyLockIconButton(
                            isLocked = isIncomeMasked,
                            onLock = {
                                com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked = false
                                viewModel.refreshPrivacy()
                            },
                            onUnlock = onUnlockIncome,
                            onLongClick = onNavigateToSecuritySettings
                        )
                    }
                },
                actionContent = {
                    if (onNavigateToSettings != null) {
                        IconButton(onClick = onNavigateToSettings, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.settings_title)
                            )
                        }
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .hazeSource(hazeState)
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(
            start = Dimensions.Padding.content,
            end = Dimensions.Padding.content,
            top = paddingValues.calculateTopPadding() + Spacing.md,
            bottom = Dimensions.Component.bottomBarHeight + Spacing.md
        ),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
        flingBehavior = rememberOverscrollFlingBehavior { listState }
    ) {
        item {
            AnalyticsFilterBar(
                groupBy = groupBy,
                isProEntitled = isProEntitled,
                showGroupByMenu = showGroupByMenu,
                onGroupByClick = { showGroupByMenu = true },
                onGroupByDismiss = { showGroupByMenu = false },
                onGroupBySelected = { option ->
                    showGroupByMenu = false
                    // A Pro grouping without Pro opens the upgrade sheet; the view stays put.
                    if (option.allowedFor(isProEntitled) == option) {
                        viewModel.setGroupBy(option)
                    } else {
                        showUpgradeSheet = true
                    }
                },
                selectedPeriod = selectedPeriod,
                periodChipLabel = periodChipLabel,
                timePeriods = timePeriods,
                onPeriodSelected = { period ->
                    if (period == TimePeriod.CUSTOM) {
                        showDateRangePicker = true
                    } else {
                        viewModel.selectPeriod(period)
                    }
                },
                hasCustomRange = customDateRange != null,
                typesFilter = typesFilter,
                onToggleType = { viewModel.toggleType(it) },
                onClearTypes = { viewModel.clearTypeFilter() },
                availableCategories = uiState.availableCategories,
                selectedCategories = categoriesFilter,
                onToggleCategory = { viewModel.toggleCategory(it) },
                onClearCategories = { viewModel.clearCategoryFilter() },
                availableTags = availableTags,
                selectedTags = tagsFilter,
                onToggleTag = { viewModel.toggleTag(it) },
                onClearTags = { viewModel.clearTagFilter() },
                accountOptions = accountOptions,
                selectedAccounts = accountsFilter,
                onToggleAccount = { viewModel.toggleAccount(it) },
                onClearAccounts = { viewModel.clearAccountFilter() },
                profiles = profiles,
                selectedProfileId = selectedProfileId,
                onProfileSelected = { viewModel.selectProfile(it) },
                availableCurrencies = availableCurrencies,
                selectedCurrency = selectedCurrency,
                isUnifiedMode = isUnifiedMode,
                showCurrencyMenu = showCurrencyMenu,
                onCurrencyClick = { showCurrencyMenu = true },
                onCurrencyDismiss = { showCurrencyMenu = false },
                onCurrencySelected = { currency ->
                    viewModel.selectCurrency(currency)
                    showCurrencyMenu = false
                },
                hasActiveFilter = hasActiveAnalyticsFilter,
                onResetFilters = {
                    viewModel.resetFilters()
                    if (!isUnifiedMode && primaryVisibleCurrency.isNotBlank()) {
                        viewModel.selectCurrency(primaryVisibleCurrency)
                    }
                },
                onSaveFiltersAsDefault = { viewModel.saveFiltersAsDefault() },
                onNavigateToAppearanceSetting = onNavigateToAppearanceSetting,
                defaultPeriod = defaultPeriod,
                defaultGroupBy = defaultGroupBy,
                defaultTypes = defaultTypes,
                defaultCategories = defaultCategories,
                defaultTags = defaultTags,
                defaultAccounts = defaultAccounts
            )
        }

        // Analytics Summary Card
        if (uiState.totalSpending > BigDecimal.ZERO || uiState.transactionCount > 0) {
            item {
                AnalyticsSummaryCard(
                    totalAmount = uiState.totalSpending,
                    transactionCount = uiState.transactionCount,
                    averageAmount = uiState.averageAmount,
                    topCategory = uiState.topCategory,
                    topCategoryPercentage = uiState.topCategoryPercentage,
                    currency = uiState.currency,
                    isLoading = uiState.isLoading,
                    forecast = uiState.forecast,
                    isAmountMasked = isSummaryMasked,
                    onUnlock = onUnlockIncome
                )
            }
        }

        // Chart Section with Type Selector
        if (uiState.spendingTrend.size >= 2 || ((chartType == ChartType.BAR || chartType == ChartType.LINE) && trendBuckets.isNotEmpty())) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SectionHeaderV2(
                        title = stringResource(R.string.analytics_trends)
                    )
                    val isDark = com.pennywiseai.tracker.ui.theme.isDarkTheme()
                    val setAsDefaultColor = if (isDark) Color(0xFF4ADE80) else Color(0xFF15803D)
                    val setAsDefaultBg = if (isDark) Color(0xFF4ADE80).copy(alpha = 0.15f) else Color(0xFF15803D).copy(alpha = 0.12f)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (chartType == ChartType.BAR || chartType == ChartType.LINE) {
                                var showGranularityMenu by remember { mutableStateOf(false) }
                                val defaultTrendGranularity by viewModel.defaultTrendGranularityFlow.collectAsStateWithLifecycle()

                                Box {
                                    Button(
                                        onClick = { showGranularityMenu = !showGranularityMenu },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                            contentColor = MaterialTheme.colorScheme.onSurface
                                        ),
                                        contentPadding = PaddingValues(horizontal = Spacing.smd, vertical = Spacing.xs),
                                        shapes = ButtonDefaults.shapes()
                                    ) {
                                        Text(
                                            text = stringResource(trendGranularity.labelRes),
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                        Spacer(modifier = Modifier.width(Spacing.xxs))
                                        Icon(
                                            imageVector = Icons.Default.ArrowDropDown,
                                            contentDescription = null,
                                            modifier = Modifier.size(Dimensions.Icon.small)
                                        )
                                    }

                                    DropdownMenu(
                                        expanded = showGranularityMenu,
                                        onDismissRequest = { showGranularityMenu = false }
                                    ) {
                                        TrendGranularity.entries.forEach { gran ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = stringResource(gran.labelRes),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = if (trendGranularity == gran)
                                                            MaterialTheme.colorScheme.primary
                                                        else MaterialTheme.colorScheme.onSurface
                                                    )
                                                },
                                                onClick = {
                                                    viewModel.setTrendGranularity(gran)
                                                    showGranularityMenu = false
                                                },
                                                trailingIcon = if (trendGranularity == gran) {
                                                    {
                                                        Icon(
                                                            Icons.Default.Check,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(Dimensions.Icon.medium)
                                                        )
                                                    }
                                                } else null
                                            )
                                        }
                                    }
                                }

                                if (trendGranularity != defaultTrendGranularity) {
                                    Button(
                                        onClick = { viewModel.saveDefaultTrendGranularity(trendGranularity) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = setAsDefaultBg,
                                            contentColor = setAsDefaultColor
                                        ),
                                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                                        shapes = ButtonDefaults.shapes()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(Dimensions.Icon.small),
                                            tint = setAsDefaultColor
                                        )
                                        Spacer(modifier = Modifier.width(Spacing.xxs))
                                        Text(
                                            text = stringResource(R.string.filter_set_default),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = setAsDefaultColor
                                        )
                                    }
                                }
                            }
                        }

                        Button(
                            onClick = { showChartTypeSelector = !showChartTypeSelector },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            contentPadding = PaddingValues(horizontal = Spacing.smd, vertical = Spacing.xs),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(
                                imageVector = when (chartType) {
                                    ChartType.LINE -> Icons.AutoMirrored.Filled.ShowChart
                                    ChartType.BAR -> Icons.Default.BarChart
                                },
                                contentDescription = null,
                                modifier = Modifier.size(Dimensions.Icon.small)
                            )
                        }
                    }

                    // Expandable chart type selector card
                    AnimatedVisibility(visible = showChartTypeSelector) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = Spacing.sm),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            ChartType.entries.forEach { type ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.medium)
                                        .clickable {
                                            viewModel.setChartType(type)
                                            showChartTypeSelector = false
                                        }
                                        .padding(horizontal = Spacing.md, vertical = Dimensions.Padding.listRowVertical),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(Spacing.smd),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = when (type) {
                                                ChartType.LINE -> Icons.AutoMirrored.Filled.ShowChart
                                                ChartType.BAR -> Icons.Default.BarChart
                                            },
                                            contentDescription = null,
                                            tint = if (chartType == type)
                                                MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = when (type) {
                                                ChartType.LINE -> stringResource(R.string.analytics_chart_line_full)
                                                ChartType.BAR -> stringResource(R.string.analytics_chart_bar_full)
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (chartType == type)
                                                MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    if (chartType == type) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(Dimensions.Icon.medium)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (isSensitiveOnly && isIncomeMasked) {
                        AnalyticsPrivacyLockedCard(
                            title = stringResource(R.string.analytics_income_locked_title),
                            subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                            onUnlock = onUnlockIncome
                        )
                    } else {
                        // Chart display with crossfade transition
                        Crossfade(
                            targetState = chartType,
                            label = "chart_transition"
                        ) { type ->
                            when (type) {
                                ChartType.LINE -> {
                                    val lineChartColor = if (typesFilter.size == 1) {
                                        when (typesFilter.first()) {
                                            TransactionTypeFilter.EXPENSE -> MaterialTheme.colorScheme.primary
                                            TransactionTypeFilter.INCOME -> Color(0xFF4CAF50)
                                            TransactionTypeFilter.INVESTMENT -> Color(0xFF9E9E9E)
                                            TransactionTypeFilter.CREDIT -> Color(0xFF009688)
                                            TransactionTypeFilter.SPENDING -> Color(0xFFFF9800)
                                            TransactionTypeFilter.TRANSFER -> Color(0xFFB0BEC5)
                                            else -> null
                                        }
                                    } else null
                                    val visibleMultiSeries = remember(multiSeriesTrend, isIncomeMasked) {
                                        if (isIncomeMasked) {
                                            multiSeriesTrend.filter { it.label != "Income" && it.label != "Investments" }
                                        } else multiSeriesTrend
                                    }
                                    val singleLineLabel = if (typesFilter.size == 1) {
                                        cumulativeSeriesLabel(typesFilter.first())
                                    } else null
                                    BalanceChart(
                                        primaryCurrency = selectedCurrency,
                                        balanceHistory = uiState.spendingTrend,
                                        multiSeries = if (typesFilter.isEmpty() || typesFilter.size > 1 || TransactionTypeFilter.ALL in typesFilter) visibleMultiSeries else null,
                                        lineColor = lineChartColor,
                                        lineLabel = singleLineLabel,
                                        height = 220,
                                        showTimeInTooltip = false,
                                        isAmountMasked = isSensitiveOnly && isIncomeMasked
                                    )
                                }
                                ChartType.BAR -> {
                                    ScrollableTrendsChart(
                                        buckets = trendBuckets,
                                        selectedBucket = selectedTrendBucket,
                                        onSelectBucket = { viewModel.selectTrendBucket(it) },
                                        onShowTransactions = { start, end ->
                                            val drill = TransactionsDrillDown(
                                                category = categoriesFilter?.firstOrNull() ?: categoryFilter,
                                                account = accountsFilter?.firstOrNull(),
                                                tag = tagsFilter?.firstOrNull(),
                                                period = TimePeriod.CUSTOM.name,
                                                startDateEpochDay = start.toEpochDay(),
                                                endDateEpochDay = end.toEpochDay(),
                                                currency = selectedCurrency,
                                                type = typesFilter.filter { it.inTransactionsList }.joinToString(",") { it.name }.ifEmpty { null }
                                            )
                                            if (onShowTransactions != null) {
                                                onShowTransactions(drill)
                                            } else {
                                                onNavigateToTransactions(drill)
                                            }
                                        },
                                        primaryCurrency = selectedCurrency,
                                        typesFilter = typesFilter,
                                        isTransactionsTabVisible = isTransactionsTabVisible,
                                        isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                                        onUnlockIncome = onUnlockIncome
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Cumulative Section (all-time running total windowed to selected filters/timeframe)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                SectionHeaderV2(
                    title = stringResource(R.string.analytics_cumulative)
                )

                val cumulativeLocked = cumulativeState.isPrivacyLocked || (isSensitiveOnly && isIncomeMasked)
                val visibleCumulativeSeries = remember(cumulativeState.series, isIncomeMasked) {
                    if (isIncomeMasked) {
                        cumulativeState.series.filter { it.label != "Income" && it.label != "Investments" }
                    } else {
                        cumulativeState.series
                    }
                }

                when {
                    cumulativeLocked -> {
                        AnalyticsPrivacyLockedCard(
                            title = stringResource(R.string.analytics_income_locked_title),
                            subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                            onUnlock = onUnlockIncome
                        )
                    }
                    visibleCumulativeSeries.isEmpty() && !cumulativeState.isLoading -> {
                        PennyWiseCardV2(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = Dimensions.Padding.card
                        ) {
                            Text(
                                text = stringResource(R.string.analytics_cumulative_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = Spacing.md)
                            )
                        }
                    }
                    visibleCumulativeSeries.isNotEmpty() -> {
                        val singleType = cumulativeState.singleType
                        val singleColor = when (singleType) {
                            TransactionTypeFilter.EXPENSE -> MaterialTheme.colorScheme.primary
                            null -> null
                            else -> cumulativeSeriesColor(singleType)
                        }
                        val isSingle = visibleCumulativeSeries.size == 1 && singleType != null
                        BalanceChart(
                            primaryCurrency = selectedCurrency,
                            balanceHistory = if (isSingle) visibleCumulativeSeries.first().points else emptyList(),
                            multiSeries = if (isSingle) null else visibleCumulativeSeries,
                            lineColor = if (isSingle) singleColor else null,
                            lineLabel = if (isSingle) visibleCumulativeSeries.first().label else null,
                            height = 220,
                            showTimeInTooltip = true,
                            isAmountMasked = isSensitiveOnly && isIncomeMasked
                        )
                    }
                }
            }
        }

        // Category Breakdown Section with Pie/List toggle
        if (groupBy == AnalyticsGroupBy.CATEGORY) {
            if (isSensitiveOnly && isIncomeMasked) {
                item {
                    AnalyticsPrivacyLockedCard(
                        title = stringResource(R.string.analytics_income_locked_title),
                        subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                        onUnlock = onUnlockIncome
                    )
                }
            } else if (uiState.categoryBreakdown.isNotEmpty()) {
                val visibleCategories = if (isIncomeMasked) {
                    uiState.categoryBreakdown.filter { !it.isSensitive }
                } else uiState.categoryBreakdown

                if (visibleCategories.isEmpty() && isIncomeMasked) {
                    item {
                        AnalyticsPrivacyLockedCard(
                            title = stringResource(R.string.analytics_income_locked_title),
                            subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                            onUnlock = onUnlockIncome
                        )
                    }
                } else if (visibleCategories.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            SectionHeaderV2(
                                title = stringResource(R.string.analytics_top_categories),
                                action = {
                                    IconButton(onClick = {
                                        categoryViewType = if (categoryViewType == CategoryViewType.CHART) {
                                            CategoryViewType.LIST
                                        } else {
                                            CategoryViewType.CHART
                                        }
                                    }, shapes = IconButtonDefaults.shapes()) {
                                        Icon(
                                            imageVector = if (categoryViewType == CategoryViewType.CHART)
                                                Icons.AutoMirrored.Filled.List
                                            else Icons.Default.PieChart,
                                            contentDescription = stringResource(R.string.analytics_toggle_view),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            )

                            // Animated content swap
                            AnimatedContent(
                                targetState = categoryViewType,
                                transitionSpec = {
                                    if (targetState == CategoryViewType.CHART) {
                                        (slideInHorizontally { -it } + fadeIn()) togetherWith
                                            (slideOutHorizontally { it } + fadeOut()) using
                                            SizeTransform(clip = false)
                                    } else {
                                        (slideInHorizontally { it } + fadeIn()) togetherWith
                                            (slideOutHorizontally { -it } + fadeOut()) using
                                            SizeTransform(clip = false)
                                    }
                                },
                                label = "category_view_transition"
                            ) { viewType ->
                                when (viewType) {
                                    CategoryViewType.CHART -> CategoryPieChart(
                                        categories = visibleCategories,
                                        currency = selectedCurrency,
                                        isIncomeMasked = isIncomeMasked,
                                        onCategoryClick = { category ->
                                            drillDown(TransactionsDrillDown(category = category.name))
                                        }
                                    )
                                    CategoryViewType.LIST -> CategoryBreakdownCard(
                                        categories = visibleCategories,
                                        currency = selectedCurrency,
                                        isIncomeMasked = isIncomeMasked,
                                        onCategoryClick = { category ->
                                            drillDown(TransactionsDrillDown(category = category.name))
                                        }
                                    )
                                }
                            }

                            // Explain why the bars can sum above the headline total: refunds are
                            // netted in full off the total, but a category bar can't go negative (#704).
                            if (uiState.refundNettedFromTotal > BigDecimal.ZERO) {
                                Text(
                                    text = stringResource(
                                        R.string.analytics_refund_note,
                                        CurrencyFormatter.formatCurrency(uiState.refundNettedFromTotal, selectedCurrency)
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = Spacing.sm)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Tag Breakdown Section with Pie/List toggle
        if (groupBy == AnalyticsGroupBy.TAG) {
            if (isSensitiveOnly && isIncomeMasked) {
                item {
                    AnalyticsPrivacyLockedCard(
                        title = stringResource(R.string.analytics_income_locked_title),
                        subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                        onUnlock = onUnlockIncome
                    )
                }
            } else if (uiState.tagBreakdown.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SectionHeaderV2(
                            title = stringResource(R.string.analytics_top_tags),
                            action = {
                                IconButton(onClick = {
                                    tagViewType = if (tagViewType == CategoryViewType.CHART) {
                                        CategoryViewType.LIST
                                    } else {
                                        CategoryViewType.CHART
                                    }
                                }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(
                                        imageVector = if (tagViewType == CategoryViewType.CHART)
                                            Icons.AutoMirrored.Filled.List
                                        else Icons.Default.PieChart,
                                        contentDescription = stringResource(R.string.analytics_toggle_view),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        )

                        AnimatedContent(
                            targetState = tagViewType,
                            transitionSpec = {
                                if (targetState == CategoryViewType.CHART) {
                                    (slideInHorizontally { -it } + fadeIn()) togetherWith
                                        (slideOutHorizontally { it } + fadeOut()) using
                                        SizeTransform(clip = false)
                                } else {
                                    (slideInHorizontally { it } + fadeIn()) togetherWith
                                        (slideOutHorizontally { -it } + fadeOut()) using
                                        SizeTransform(clip = false)
                                }
                            },
                            label = "tag_view_transition"
                        ) { viewType ->
                            when (viewType) {
                                CategoryViewType.CHART -> TagPieChart(
                                    tags = uiState.tagBreakdown,
                                    currency = selectedCurrency,
                                    onTagClick = { tag ->
                                        if (!tag.isUntagged) drillDown(TransactionsDrillDown(tag = tag.name))
                                    }
                                )
                                CategoryViewType.LIST -> TagBreakdownCard(
                                    tags = uiState.tagBreakdown,
                                    currency = selectedCurrency,
                                    onTagClick = { tag ->
                                        drillDown(TransactionsDrillDown(tag = tag.name))
                                    }
                                )
                            }
                        }

                        if (uiState.tagsOverlap) {
                            Text(
                                text = stringResource(R.string.analytics_tag_overlap_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = Spacing.sm)
                            )
                        }
                    }
                }
            }
        }

        // Day-of-week breakdown: there's no Transactions filter for a weekday, so rows don't drill in.
        if (groupBy == AnalyticsGroupBy.DAY_OF_WEEK) {
            if (isSensitiveOnly && isIncomeMasked) {
                item {
                    AnalyticsPrivacyLockedCard(
                        title = stringResource(R.string.analytics_income_locked_title),
                        subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                        onUnlock = onUnlockIncome
                    )
                }
            } else if (uiState.dayOfWeekBreakdown.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SectionHeaderV2(title = stringResource(R.string.analytics_by_day_of_week))
                        val barColor = MaterialTheme.colorScheme.primary
                        TagBreakdownCard(
                            tags = uiState.dayOfWeekBreakdown,
                            currency = selectedCurrency,
                            title = null,
                            visibleItemCount = uiState.dayOfWeekBreakdown.size,
                            barColor = { barColor },
                            onTagClick = null
                        )
                    }
                }
            }
        }

        // Top Merchants Section
        if (groupBy == AnalyticsGroupBy.MERCHANT) {
            if (isSensitiveOnly && isIncomeMasked) {
                item {
                    AnalyticsPrivacyLockedCard(
                        title = stringResource(R.string.analytics_income_locked_title),
                        subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                        onUnlock = onUnlockIncome
                    )
                }
            } else if (uiState.topMerchants.isNotEmpty()) {
                val visibleMerchants = if (isIncomeMasked) {
                    uiState.topMerchants.filter { !it.isSensitive }
                } else uiState.topMerchants

                if (visibleMerchants.isEmpty() && isIncomeMasked) {
                    item {
                        AnalyticsPrivacyLockedCard(
                            title = stringResource(R.string.analytics_income_locked_title),
                            subtitle = stringResource(R.string.analytics_income_locked_subtitle),
                            onUnlock = onUnlockIncome
                        )
                    }
                } else if (visibleMerchants.isNotEmpty()) {
                    item {
                        SectionHeaderV2(
                            title = stringResource(R.string.analytics_top_merchants)
                        )
                    }

                    // All Merchants with expandable list
                    item {
                        ExpandableList(
                            items = visibleMerchants,
                            visibleItemCount = 3,
                            modifier = Modifier.fillMaxWidth()
                        ) { merchant ->
                            MerchantListItem(
                                merchant = merchant,
                                currency = selectedCurrency,
                                isIncomeMasked = isIncomeMasked,
                                onClick = {
                                    drillDown(TransactionsDrillDown(merchant = merchant.name))
                                }
                            )
                        }
                    }
                }
            }
        }


        // By Account Section
        if (groupBy == AnalyticsGroupBy.ACCOUNT) {
            if (isIncomeMasked) {
                item {
                    AnalyticsPrivacyLockedCard(
                        title = stringResource(R.string.analytics_accounts_locked_title),
                        subtitle = stringResource(R.string.analytics_accounts_locked_subtitle),
                        onUnlock = onUnlockIncome
                    )
                }
            } else if (uiState.accountBreakdown.isNotEmpty()) {
                item {
                    SectionHeaderV2(
                        title = stringResource(R.string.analytics_by_account)
                    )
                }

                item {
                    ExpandableList(
                        items = uiState.accountBreakdown,
                        visibleItemCount = 3,
                        modifier = Modifier.fillMaxWidth()
                    ) { account ->
                        AccountBreakdownListItem(
                            account = account,
                            currency = selectedCurrency,
                            onClick = { drillDown(TransactionsDrillDown(account = account.key)) }
                        )
                    }
                }
            }
        }

        // Empty state
        if (uiState.topMerchants.isEmpty() && uiState.categoryBreakdown.isEmpty() && !uiState.isLoading && !(isIncomeMasked && isSensitiveOnly)) {
            item {
                EmptyAnalyticsState(
                    onScanSmsClick = {
                        if (onScanSms != null) {
                            onScanSms()
                        } else {
                            onNavigateToHome()
                        }
                    }
                )
            }
        }
    }
    }

    if (showDateRangePicker) {
        CustomDateRangePickerDialog(
            onDismiss = { showDateRangePicker = false },
            onConfirm = { startDate, endDate ->
                viewModel.setCustomDateRange(startDate, endDate)
                showDateRangePicker = false
            },
            initialStartDate = customDateRange?.first,
            initialEndDate = customDateRange?.second
        )
    }

    if (showUpgradeSheet) {
        com.pennywiseai.tracker.presentation.paywall.UpgradeSheet(
            onDismiss = { showUpgradeSheet = false }
        )
    }
}

@Composable
private fun AnalyticsFilterBar(
    groupBy: AnalyticsGroupBy,
    isProEntitled: Boolean,
    showGroupByMenu: Boolean,
    onGroupByClick: () -> Unit,
    onGroupByDismiss: () -> Unit,
    onGroupBySelected: (AnalyticsGroupBy) -> Unit,
    selectedPeriod: TimePeriod,
    periodChipLabel: String,
    timePeriods: List<TimePeriod>,
    onPeriodSelected: (TimePeriod) -> Unit,
    hasCustomRange: Boolean,
    typesFilter: Set<TransactionTypeFilter>,
    onToggleType: (TransactionTypeFilter) -> Unit,
    onClearTypes: () -> Unit,
    availableCategories: List<String>,
    selectedCategories: Set<String>?,
    onToggleCategory: (String) -> Unit,
    onClearCategories: () -> Unit,
    availableTags: List<String>,
    selectedTags: Set<String>?,
    onToggleTag: (String) -> Unit,
    onClearTags: () -> Unit,
    accountOptions: List<com.pennywiseai.tracker.presentation.common.AccountOption>,
    selectedAccounts: Set<String>?,
    onToggleAccount: (String) -> Unit,
    onClearAccounts: () -> Unit,
    profiles: List<ProfileEntity>,
    selectedProfileId: Long?,
    onProfileSelected: (Long?) -> Unit,
    availableCurrencies: List<String>,
    selectedCurrency: String,
    isUnifiedMode: Boolean,
    showCurrencyMenu: Boolean,
    onCurrencyClick: () -> Unit,
    onCurrencyDismiss: () -> Unit,
    onCurrencySelected: (String) -> Unit,
    hasActiveFilter: Boolean,
    onResetFilters: () -> Unit,
    onSaveFiltersAsDefault: () -> Unit = {},
    onNavigateToAppearanceSetting: ((String) -> Unit)? = null,
    defaultPeriod: TimePeriod = TimePeriod.THIS_MONTH,
    defaultGroupBy: AnalyticsGroupBy = AnalyticsGroupBy.CATEGORY,
    defaultTypes: Set<TransactionTypeFilter> = emptySet(),
    defaultCategories: Set<String> = emptySet(),
    defaultTags: Set<String> = emptySet(),
    defaultAccounts: Set<String> = emptySet(),
    modifier: Modifier = Modifier
) {
    val filterListState = rememberLazyListState()
    var openMenuKey by remember { mutableStateOf<String?>(null) }
    val isAnyMenuOpen = openMenuKey != null || showGroupByMenu || showCurrencyMenu
    var showActionChips by remember { mutableStateOf(false) }
    var wasShowingActionChips by remember { mutableStateOf(false) }

    LaunchedEffect(isAnyMenuOpen, hasActiveFilter) {
        if (!isAnyMenuOpen) {
            showActionChips = hasActiveFilter
        }
    }

    LaunchedEffect(showActionChips) {
        if (showActionChips && !wasShowingActionChips) {
            filterListState.scrollToItem(
                index = filterListState.firstVisibleItemIndex + 2,
                scrollOffset = filterListState.firstVisibleItemScrollOffset
            )
        } else if (!showActionChips && wasShowingActionChips) {
            filterListState.scrollToItem(
                index = (filterListState.firstVisibleItemIndex - 2).coerceAtLeast(0),
                scrollOffset = filterListState.firstVisibleItemScrollOffset
            )
        }
        wasShowingActionChips = showActionChips
    }

    com.pennywiseai.tracker.ui.components.FilterRowWithScrollIndicators(
        state = filterListState,
        hasActionChips = showActionChips,
        modifier = modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val horizontalPaddingPx = Dimensions.Padding.content.roundToPx()
                val targetWidth = constraints.maxWidth + 2 * horizontalPaddingPx
                val placeable = measurable.measure(
                    constraints.copy(
                        minWidth = targetWidth,
                        maxWidth = targetWidth
                    )
                )
                layout(constraints.maxWidth, placeable.height) {
                    placeable.place(-horizontalPaddingPx, 0)
                }
            },
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        if (showActionChips) {
            item {
                AssistChip(
                    onClick = onResetFilters,
                    label = { Text(stringResource(R.string.analytics_filter_clear)) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    },
                    colors = AssistChipDefaults.assistChipColors(
                        labelColor = MaterialTheme.colorScheme.error,
                        leadingIconContentColor = MaterialTheme.colorScheme.error
                    )
                )
            }
            item {
                val isDark = com.pennywiseai.tracker.ui.theme.isDarkTheme()
                val setAsDefaultColor = if (isDark) Color(0xFF4ADE80) else Color(0xFF15803D)
                AssistChip(
                    onClick = onSaveFiltersAsDefault,
                    label = { Text(stringResource(R.string.filter_set_as_default)) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small)
                        )
                    },
                    colors = AssistChipDefaults.assistChipColors(
                        labelColor = setAsDefaultColor,
                        leadingIconContentColor = setAsDefaultColor
                    )
                )
            }
        }

        // Group by (#422) — supports Clear / Set as Default like the other analytics filter chips.
        item {
            Box {
                ExpressiveFilterChip(
                    colors = analyticsFilterChipColors(),
                    border = analyticsFilterChipBorder(selected = groupBy != defaultGroupBy),
                    selected = groupBy != defaultGroupBy,
                    text = groupBy.label(),
                    icon = groupBy.icon(),
                    onClick = onGroupByClick
                )

                DropdownMenu(
                    expanded = showGroupByMenu,
                    onDismissRequest = onGroupByDismiss,
                    shape = MaterialTheme.shapes.large
                ) {
                    AnalyticsGroupBy.entries.forEachIndexed { index, option ->
                        SelectableDropdownMenuItem(
                            selected = groupBy == option,
                            text = { Text(option.label()) },
                            shapes = MenuDefaults.itemShape(index, AnalyticsGroupBy.entries.size),
                            colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                            leadingIcon = { Icon(option.icon(), contentDescription = null) },
                            selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                            // Subtle Pro hint for free users; picking it opens the upgrade sheet.
                            trailingContent = if (option.isPro && !isProEntitled) {
                                {
                                    Icon(
                                        Icons.Default.Lock,
                                        contentDescription = stringResource(R.string.analytics_group_by_pro),
                                        tint = yellow_dark,
                                        modifier = Modifier.size(Dimensions.Icon.small)
                                    )
                                }
                            } else null,
                            onClick = { onGroupBySelected(option) }
                        )
                    }
                }
            }
        }

        item {
            PeriodFilterChip(
                selectedPeriod = selectedPeriod,
                periodChipLabel = periodChipLabel,
                timePeriods = timePeriods,
                onPeriodSelected = onPeriodSelected,
                defaultPeriod = defaultPeriod,
                hasCustomRange = hasCustomRange,
                onMenuToggle = { open -> openMenuKey = if (open) "period" else null }
            )
        }

        item {
            TransactionTypeFilterChip(
                selectedTypes = typesFilter,
                onToggleType = onToggleType,
                onClearTypes = onClearTypes,
                defaultTypes = defaultTypes,
                typeOptions = listOf(
                    TransactionTypeFilter.EXPENSE,
                    TransactionTypeFilter.INCOME,
                    TransactionTypeFilter.INVESTMENT,
                    TransactionTypeFilter.CREDIT,
                    TransactionTypeFilter.TRANSFER
                ),
                onMenuToggle = { open -> openMenuKey = if (open) "type" else null }
            )
        }

        item {
            CategoryFilterChip(
                availableCategories = availableCategories,
                selectedCategories = selectedCategories,
                onToggleCategory = onToggleCategory,
                onClearCategories = onClearCategories,
                defaultCategories = defaultCategories,
                onMenuToggle = { open -> openMenuKey = if (open) "category" else null }
            )
        }

        item {
            TagFilterChip(
                availableTags = availableTags,
                selectedTags = selectedTags,
                onToggleTag = onToggleTag,
                onClearTags = onClearTags,
                defaultTags = defaultTags,
                onMenuToggle = { open -> openMenuKey = if (open) "tag" else null }
            )
        }

        item {
            AccountFilterChip(
                accountOptions = accountOptions,
                selectedAccounts = selectedAccounts,
                onToggleAccount = onToggleAccount,
                onClearAccounts = onClearAccounts,
                defaultAccounts = defaultAccounts,
                onMenuToggle = { open -> openMenuKey = if (open) "account" else null }
            )
        }

        if (profiles.isNotEmpty()) {
            item {
                ProfileFilterChip(
                    profiles = profiles,
                    selectedProfileId = selectedProfileId,
                    onProfileSelected = onProfileSelected,
                    onMenuToggle = { open -> openMenuKey = if (open) "profile" else null }
                )
            }
        }

        if (availableCurrencies.size > 1 && !isUnifiedMode) {
            item {
                Box {
                    ExpressiveFilterChip(
                        colors = analyticsFilterChipColors(),
                        border = analyticsFilterChipBorder(
                            selected = selectedCurrency != availableCurrencies.firstOrNull()
                        ),
                        selected = selectedCurrency != availableCurrencies.firstOrNull(),
                        text = selectedCurrency.ifBlank { stringResource(R.string.analytics_filter_currency) },
                        icon = Icons.Default.CurrencyExchange,
                        onClick = onCurrencyClick
                    )

                    DropdownMenu(
                        expanded = showCurrencyMenu,
                        onDismissRequest = onCurrencyDismiss,
                        shape = MaterialTheme.shapes.large
                    ) {
                        availableCurrencies.forEachIndexed { index, currency ->
                            SelectableDropdownMenuItem(
                                selected = selectedCurrency == currency,
                                text = { Text(currency) },
                                shapes = MenuDefaults.itemShape(index, availableCurrencies.size),
                                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                                selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                                onClick = { onCurrencySelected(currency) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsGroupBy.label(): String = stringResource(labelRes)

private fun AnalyticsGroupBy.icon() = when (this) {
    AnalyticsGroupBy.CATEGORY -> Icons.Default.Category
    AnalyticsGroupBy.MERCHANT -> Icons.Default.Store
    AnalyticsGroupBy.ACCOUNT -> Icons.Default.AccountBalanceWallet
    AnalyticsGroupBy.TAG -> Icons.Default.Sell
    AnalyticsGroupBy.DAY_OF_WEEK -> Icons.Default.DateRange
}

@Composable
private fun analyticsFilterChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    labelColor = MaterialTheme.colorScheme.onSurface,
    iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
    selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
    selectedTrailingIconColor = MaterialTheme.colorScheme.onSecondaryContainer
)

@Composable
private fun analyticsFilterChipBorder(selected: Boolean) = FilterChipDefaults.filterChipBorder(
    selected = selected,
    enabled = true,
    borderWidth = Dimensions.Elevation.none,
    selectedBorderWidth = Dimensions.Elevation.none
)

@Composable
private fun CategoryListItem(
    category: CategoryData,
    currency: String
) {
    val categoryInfo = CategoryMapping.categories[category.name]
        ?: CategoryMapping.categories["Others"]!!

    ListItemCardV2(
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(Dimensions.Icon.avatar)
                    .clip(CircleShape)
                    .background(CategoryMapping.colorFor(category.name).copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center
            ) {
                CategoryIcon(
                    category = category.name,
                    size = Dimensions.Icon.medium,
                    tint = CategoryMapping.colorFor(category.name)
                )
            }
        },
        title = categoryLabel(category.name),
        subtitle = pluralStringResource(
            R.plurals.analytics_transaction_count,
            category.transactionCount,
            category.transactionCount
        ),
        amount = CurrencyFormatter.formatCurrency(category.amount, currency),
        trailingContent = {
            Text(
                text = stringResource(R.string.analytics_percent, category.percentage.toInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    )
}

@Composable
private fun MerchantListItem(
    merchant: MerchantData,
    currency: String,
    isIncomeMasked: Boolean = false,
    onClick: () -> Unit = {}
) {
    val subtitle = pluralStringResource(
        if (merchant.isSubscription) R.plurals.analytics_transaction_count_subscription
        else R.plurals.analytics_transaction_count,
        merchant.transactionCount,
        merchant.transactionCount
    )

    // Brand icon stays keyed on the raw merchant; only the label uses the alias (#583).
    val merchantDisplay = LocalMerchantDisplay.current
    val amountText = if (merchant.isSensitive && isIncomeMasked) {
        com.pennywiseai.tracker.utils.AmountPrivacy.MASK
    } else {
        CurrencyFormatter.formatCurrency(merchant.amount, currency)
    }

    ListItemCardV2(
        leadingContent = {
            BrandIcon(
                merchantName = merchant.name,
                size = Dimensions.Icon.avatarLarge,
                showBackground = true
            )
        },
        title = merchantDisplay(merchant.name) ?: merchant.name,
        subtitle = subtitle,
        amount = amountText,
        onClick = onClick
    )
}

@Composable
private fun AccountBreakdownListItem(
    account: AccountBreakdownData,
    currency: String,
    onClick: () -> Unit
) {
    ListItemCardV2(
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(Dimensions.Icon.avatar)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AccountBalanceWallet,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(Dimensions.Icon.medium)
                )
            }
        },
        title = account.label,
        subtitle = pluralStringResource(
            R.plurals.analytics_transaction_count,
            account.transactionCount,
            account.transactionCount
        ),
        amount = CurrencyFormatter.formatCurrency(account.amount, currency),
        onClick = onClick,
        // Amount and share: a trailing slot replaces the card's own amount text.
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = CurrencyFormatter.formatCurrency(account.amount, currency),
                    style = PennyWiseText.amountRow,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Text(
                    text = stringResource(R.string.analytics_percent, account.percentage.toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

@Composable
private fun AnalyticsPrivacyLockedCard(
    title: String,
    subtitle: String,
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier
) {
    PennyWiseCardV2(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onUnlock),
        contentPadding = Spacing.lg
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onUnlock,
                modifier = Modifier.padding(top = Spacing.xs)
            ) {
                Icon(
                    imageVector = Icons.Default.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text(text = stringResource(R.string.income_privacy_locked_tooltip))
            }
        }
    }
}

@Composable
private fun EmptyAnalyticsState(
    onScanSmsClick: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Dimensions.Padding.content),
        contentAlignment = Alignment.Center
    ) {
        PennyWiseEmptyState(
            icon = Icons.AutoMirrored.Filled.ShowChart,
            headline = stringResource(R.string.analytics_empty_headline),
            description = stringResource(R.string.analytics_empty_description),
            actionLabel = stringResource(R.string.analytics_empty_action),
            onAction = onScanSmsClick
        )
    }
}
