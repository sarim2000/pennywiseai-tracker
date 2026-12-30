package com.pennywiseai.tracker.presentation.analytics

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.contacts.LocalMerchantDisplay
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.chipLabel
import com.pennywiseai.tracker.presentation.common.label
import com.pennywiseai.tracker.presentation.common.shortLabel
import com.pennywiseai.tracker.ui.components.*
import com.pennywiseai.tracker.ui.components.OnTabReselect
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.DateRangeUtils
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate

private enum class CategoryViewType { CHART, LIST }

/** The Transactions slice an Analytics row drills into: its group plus the view's filters. */
data class TransactionsDrillDown(
    val category: String? = null,
    val merchant: String? = null,
    val account: String? = null,
    /** Accounts the figure left out. */
    val leftOutAccounts: Set<String> = emptySet(),
    val tag: String? = null,
    /** A second tag the rows must carry as well (see [drillDownTags]). */
    val alsoTag: String? = null,
    /** A [TransactionTypeFilter] name; null for all types. */
    val type: String? = null,
    /** A [TimePeriod] name; null for the period Analytics shows. CUSTOM takes both epoch days. */
    val period: String? = null,
    val currency: String? = null,
    val startDateEpochDay: Long? = null,
    val endDateEpochDay: Long? = null,
    /** Only [currency]'s own rows, even in unified mode: the figure was native. */
    val currencyOnly: Boolean = false,
    val unifiedCurrencyPinned: Boolean = false,
    /** The profile the figure was worked out in; null for all of them. */
    val profileId: Long? = null,
    /** Categories counted separately from this slice (the focused parent's own spending). */
    val excludedCategories: List<String> = emptyList()
)

/**
 * The Insights tab: the period switch and filters, a hero with the period's
 * total against the periods before it, where the money went (by category or
 * another grouping), the in-period trend and a way into Ask.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyticsScreen(
    viewModel: AnalyticsViewModel = hiltViewModel(),
    onNavigateToChat: () -> Unit = {},
    onNavigateToTransactions: (TransactionsDrillDown) -> Unit = {},
    onNavigateToHome: () -> Unit = {},
    onNavigateToCalendar: () -> Unit = {},
    onNavigateToInsights: () -> Unit = {},
    /** False when the Ask tab is hidden: the Ask card then has nowhere to go. */
    askAvailable: Boolean = true
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedPeriod by viewModel.selectedPeriod.collectAsStateWithLifecycle()
    val customDateRange by viewModel.customDateRange.collectAsStateWithLifecycle()
    val budgetCycleStartDay by viewModel.budgetCycleStartDay.collectAsStateWithLifecycle()
    val chartType by viewModel.selectedChartType.collectAsStateWithLifecycle()
    val isProEntitled by viewModel.isProEntitled.collectAsStateWithLifecycle()
    val groupBy by viewModel.groupBy.collectAsStateWithLifecycle()
    val hasAnyTransactions by viewModel.hasAnyTransactions.collectAsStateWithLifecycle()
    var showUpgradeSheet by remember { mutableStateOf(false) }
    var showDateRangePicker by rememberSaveable { mutableStateOf(false) }
    var categoryViewType by rememberSaveable { mutableStateOf(CategoryViewType.LIST) }
    var tagViewType by rememberSaveable { mutableStateOf(CategoryViewType.LIST) }
    // The category whose detail sheet is open, by name so it survives a rotation.
    var openCategory by rememberSaveable { mutableStateOf<String?>(null) }
    // The heatmap day or line point selected in the trend card, saved with the view it was
    // picked in: a selection only belongs to those figures, so another period, filter, currency,
    // profile or chart drops it, and a restored one is checked against the view once that has loaded.
    var trendSelection by rememberSaveable { mutableStateOf<String?>(null) }
    val hasData = uiState.topMerchants.isNotEmpty() || uiState.categoryBreakdown.isNotEmpty()
    val showTrend = hasData && uiState.dailyTrend.size >= 2 && !AmountPrivacy.hidden
    val trendScope = uiState.selectionScope(chartType)
    val trendBuckets = rememberBalanceBuckets(uiState.spendingTrend)
    val savedSelection = ScopedChartDate.decode(trendSelection)
    val selectedDay = if (!showTrend) null else when (chartType) {
        ChartType.HEATMAP -> savedSelection?.trendDayIn(uiState, trendScope)
        ChartType.LINE -> savedSelection?.dayAmong(trendBuckets, trendScope)
    }
    if (trendSelection != null && selectedDay == null && !uiState.isLoading) {
        LaunchedEffect(trendSelection) { trendSelection = null }
    }
    // The hero's selected bar, by its period's start, kept the same way; the chart type is no
    // part of it. One selection at a time: picking a bar or a day drops the other, so Back
    // clears whichever is showing. Gone with the chart, too (no hero, amounts hidden).
    var periodSelection by rememberSaveable { mutableStateOf<String?>(null) }
    val periodScope = uiState.selectionScope()
    val showHero = uiState.totalSpending > BigDecimal.ZERO || uiState.transactionCount > 0
    val heroSelection = ScopedChartDate.decode(periodSelection)?.periodIn(uiState, periodScope)
        ?.takeIf { showHero && !AmountPrivacy.hidden }
    if (periodSelection != null && heroSelection == null && !uiState.isLoading) {
        LaunchedEffect(periodSelection) { periodSelection = null }
    }
    // The donut slice selected in "Where it went", saved and checked the same way, with the
    // grouping it was picked in. Only the chart view holds one.
    var donutSelection by rememberSaveable { mutableStateOf<String?>(null) }
    val donutScope = uiState.selectionScope(grouping = groupBy)
    val donutShown = !AmountPrivacy.hidden && uiState.canShowDonut(groupBy) && when (groupBy) {
        AnalyticsGroupBy.CATEGORY -> categoryViewType == CategoryViewType.CHART
        AnalyticsGroupBy.TAG -> tagViewType == CategoryViewType.CHART
        else -> false
    }
    val selectedSlice = if (donutShown) {
        DonutSelection.decode(donutSelection)?.keyIn(uiState, groupBy, donutScope)
    } else null
    if (donutSelection != null && selectedSlice == null && !uiState.isLoading) {
        LaunchedEffect(donutSelection) { donutSelection = null }
    }
    // Hiding amounts takes the charts away; showing them again doesn't bring a selection back.
    LaunchedEffect(AmountPrivacy.hidden) {
        if (AmountPrivacy.hidden) {
            trendSelection = null
            donutSelection = null
            periodSelection = null
        }
    }
    // Here rather than in the cards, which leave composition when scrolled away. An open
    // sheet or dialog takes Back first; navigation only once nothing is selected.
    ClearSelectionOnBack(selected = selectedDay != null || selectedSlice != null || heroSelection != null) {
        trendSelection = null
        donutSelection = null
        periodSelection = null
    }
    val scope = rememberCoroutineScope()

    // Remember scroll position across navigation
    val listState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState()
    }
    OnTabReselect { listState.animateScrollToItem(0) }

    val focusCategory: ((CategoryData) -> Unit)? = if (uiState.categoryFilter == null) {
        { category ->
            openCategory = null
            donutSelection = null
            periodSelection = null
            trendSelection = null
            viewModel.setCategoryFilter(category.name)
            scope.launch { listState.animateScrollToItem(0) }
        }
    } else null

    val periodChipLabel = selectedPeriod.chipLabel(
        budgetCycleStartDay, DateRangeUtils.formatDateRange(customDateRange), selectedPeriod.label
    )
    // A tapped row uses the scope of the figures on screen while new data loads.
    val drillDown: (TransactionsDrillDown) -> Unit = { group ->
        onNavigateToTransactions(group.inScopeOf(uiState))
    }

    // Scroll behaviors for collapsible TopAppBar
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    PennyWiseScaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        customTopBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.nav_analytics),
                overline = stringResource(R.string.analytics_overline),
                hazeState = hazeState,
                actionContent = {
                    IconButton(onClick = onNavigateToCalendar, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.CalendarViewMonth, contentDescription = stringResource(R.string.calendar_open))
                    }
                }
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
                bottom = paddingValues.calculateBottomPadding() + Dimensions.Component.bottomBarHeight + Spacing.md
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            flingBehavior = rememberOverscrollFlingBehavior { listState }
        ) {
            item(key = "period") {
                InsightsPeriodSelector(
                    selected = selectedPeriod,
                    selectedMoreLabel = periodChipLabel,
                    onSelect = { period ->
                        if (period == TimePeriod.CUSTOM) {
                            showDateRangePicker = true
                        } else {
                            viewModel.selectPeriod(period)
                        }
                    }
                )
            }

            item(key = "filters") {
                AnalyticsFilters(viewModel, availableCategories = uiState.availableCategories)
            }

            if (showHero) {
                item(key = "hero") {
                    val history = uiState.periodHistory
                    val heroPeriod = if (
                        history?.kind == PeriodKind.CYCLE && history.periods.last().start.dayOfMonth == 1
                    ) {
                        history.periods.last().fullLabel(PeriodKind.CYCLE)
                    } else if (uiState.period.followsBudgetCycle || uiState.period == TimePeriod.CUSTOM) {
                        DateRangeUtils.formatDateRange(uiState.dateRange) ?: uiState.period.label
                    } else uiState.period.label
                    val heroLabel = if (uiState.typeFilter.isSpendView()) {
                        stringResource(R.string.analytics_hero_spent, heroPeriod)
                    } else {
                        stringResource(R.string.analytics_hero_type, uiState.typeFilter.label, heroPeriod)
                    }
                    AnalyticsSummaryCard(
                        label = heroLabel,
                        totalAmount = uiState.totalSpending,
                        currency = uiState.currency,
                        history = history,
                        typeFilter = uiState.typeFilter,
                        forecast = uiState.forecast,
                        selectedPeriod = heroSelection,
                        onSelectPeriod = { day ->
                            periodSelection = day?.let { ScopedChartDate(it, periodScope).encode() }
                            if (day != null) {
                                trendSelection = null
                                donutSelection = null
                            }
                        },
                        onSeePeriod = { period -> drillDown(daysDrillDown(period.start, period.end)) }
                    )
                }
            }

            item(key = "insights") { MoneyInsightsRow(onClick = onNavigateToInsights) }

            if (uiState.unratedCount > 0) {
                item(key = "unrated") {
                    Footnote(pluralStringResource(R.plurals.analytics_unrated_note, uiState.unratedCount, uiState.unratedCount))
                }
            }

            // Where it went: the grouping picked in the header (#422)
            if (hasData) {
                item(key = "breakdown") {
                    BreakdownSection(
                        uiState = uiState,
                        groupBy = groupBy,
                        isProEntitled = isProEntitled,
                        categoryViewType = categoryViewType,
                        tagViewType = tagViewType,
                        onToggleCategoryView = {
                            categoryViewType = categoryViewType.toggled()
                        },
                        onToggleTagView = { tagViewType = tagViewType.toggled() },
                        onGroupBySelected = { option ->
                            // A Pro grouping without Pro opens the upgrade sheet; the view stays put.
                            if (option.allowedFor(isProEntitled) == option) {
                                viewModel.setGroupBy(option)
                            } else {
                                showUpgradeSheet = true
                            }
                        },
                        drillDown = drillDown,
                        onCategoryClick = { openCategory = it.name },
                        onFocusCategory = focusCategory,
                        selectedSlice = selectedSlice,
                        onSelectSlice = { key ->
                            donutSelection = key?.let { DonutSelection(groupBy, it, donutScope).encode() }
                            if (key != null) {
                                trendSelection = null
                                periodSelection = null
                            }
                        }
                    )
                }
            }

            if (showTrend) {
                item(key = "trend") {
                    TrendSection(
                        chartType = chartType,
                        onChartTypeSelected = { type ->
                            if (type != chartType) trendSelection = null
                            viewModel.setChartType(type)
                        },
                        data = uiState.spendingTrend,
                        lineSpan = uiState.spendingTrendSpan,
                        selectionScope = trendScope,
                        buckets = trendBuckets,
                        currency = uiState.currency,
                        typeFilter = uiState.typeFilter,
                        dailyData = uiState.dailyTrend,
                        selectedDay = selectedDay,
                        onSelectDay = { day ->
                            trendSelection = day?.let { ScopedChartDate(it, trendScope).encode() }
                            if (day != null) {
                                periodSelection = null
                                donutSelection = null
                            }
                        },
                        drillDown = drillDown,
                        onOpenCalendar = onNavigateToCalendar
                    )
                }
            }

            if (askAvailable && hasData) {
                item(key = "ask") {
                    AskCard(onClick = onNavigateToChat)
                }
            }

            // Empty state
            if (!hasData && !uiState.isLoading) {
                item(key = "empty") {
                    EmptyAnalyticsState(hasHistory = hasAnyTransactions, onScanSmsClick = onNavigateToHome)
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

    openCategory?.let { name ->
        val category = uiState.categoryBreakdown.firstOrNull { it.name == name }
        if (category == null) {
            // Gone from the breakdown (another period or filter): nothing left to detail.
            if (!uiState.isLoading) LaunchedEffect(name) { openCategory = null }
        } else {
            CategoryDetailSheet(
                category = category,
                currency = uiState.currency,
                onMerchantClick = { merchant ->
                    openCategory = null
                    drillDown(uiState.categoryDrillDown(name, merchant))
                },
                onSeeTransactions = {
                    openCategory = null
                    drillDown(uiState.categoryDrillDown(name))
                },
                onFocus = focusCategory?.let { focus -> { focus(category) } },
                onDismiss = { openCategory = null }
            )
        }
    }

    if (showUpgradeSheet) {
        com.pennywiseai.tracker.presentation.paywall.UpgradeSheet(
            onDismiss = { showUpgradeSheet = false }
        )
    }
}

private fun CategoryViewType.toggled() =
    if (this == CategoryViewType.CHART) CategoryViewType.LIST else CategoryViewType.CHART

/** Views where less is better, so a drop shows green and the hero says "Spent". */
internal fun TransactionTypeFilter.isSpendView(): Boolean =
    this == TransactionTypeFilter.EXPENSE ||
        this == TransactionTypeFilter.SPENDING ||
        this == TransactionTypeFilter.CREDIT

@Composable
private fun BreakdownSection(
    uiState: AnalyticsUiState,
    groupBy: AnalyticsGroupBy,
    isProEntitled: Boolean,
    categoryViewType: CategoryViewType,
    tagViewType: CategoryViewType,
    onToggleCategoryView: () -> Unit,
    onToggleTagView: () -> Unit,
    onGroupBySelected: (AnalyticsGroupBy) -> Unit,
    drillDown: (TransactionsDrillDown) -> Unit,
    onCategoryClick: (CategoryData) -> Unit,
    onFocusCategory: ((CategoryData) -> Unit)?,
    selectedSlice: String?,
    onSelectSlice: (String?) -> Unit
) {
    val motion = MaterialTheme.motionScheme
    val currency = uiState.currency
    val chartOffered = !AmountPrivacy.hidden && uiState.canShowDonut(groupBy)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)) {
        SectionHeaderV2(
            title = stringResource(R.string.analytics_where_it_went),
            topSpacing = Spacing.none
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupByMenuButton(
                groupBy = groupBy,
                isProEntitled = isProEntitled,
                onSelected = onGroupBySelected,
                modifier = Modifier.weight(1f, fill = false)
            )
            val viewType = when (groupBy) {
                AnalyticsGroupBy.CATEGORY -> categoryViewType
                AnalyticsGroupBy.TAG -> tagViewType
                else -> null
            }
            if (viewType != null && chartOffered) {
                IconButton(
                    onClick = if (groupBy == AnalyticsGroupBy.CATEGORY) onToggleCategoryView else onToggleTagView,
                    shapes = IconButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = if (viewType == CategoryViewType.CHART)
                            Icons.AutoMirrored.Filled.List
                        else Icons.Default.PieChart,
                        contentDescription = stringResource(R.string.analytics_toggle_view),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        when (groupBy) {
            AnalyticsGroupBy.CATEGORY -> {
                val targetView = categoryViewType.takeIf { chartOffered } ?: CategoryViewType.LIST
                AnimatedContent(
                    targetState = targetView,
                    transitionSpec = {
                        fadeIn(motion.defaultEffectsSpec()) togetherWith
                            fadeOut(motion.fastEffectsSpec()) using
                            SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() }
                    },
                    label = "category_view_transition"
                ) { viewType ->
                    val active = viewType == targetView
                    Box(Modifier.inertWhileLeaving(active)) {
                        when (viewType) {
                            CategoryViewType.CHART -> if (chartOffered) ChartCard {
                                CategoryPieChart(
                                    categories = uiState.categoryBreakdown,
                                    currency = currency,
                                    selectedCategory = selectedSlice,
                                    onSelect = onSelectSlice,
                                    onDetails = onCategoryClick,
                                    onSeeTransactions = { drillDown(uiState.categoryDrillDown(it.name)) },
                                    onFocus = onFocusCategory,
                                    active = active
                                )
                            }
                            CategoryViewType.LIST -> CategoryBreakdownCard(
                                categories = uiState.categoryBreakdown,
                                currency = currency,
                                onCategoryClick = onCategoryClick,
                                enabled = active
                            )
                        }
                    }
                }
                // Explain why the bars can sum above the headline total: refunds are
                // netted in full off the total, but a category bar can't go negative (#704).
                if (uiState.refundNettedFromTotal > BigDecimal.ZERO) {
                    Footnote(
                        stringResource(
                            R.string.analytics_refund_note,
                            CurrencyFormatter.formatCurrency(uiState.refundNettedFromTotal, currency)
                        )
                    )
                } else if (uiState.categoryBreakdown.isNotEmpty() && !uiState.categorySharesReconcile) {
                    Footnote(stringResource(R.string.analytics_category_rounding_note))
                }
            }

            AnalyticsGroupBy.TAG -> {
                val targetView = tagViewType.takeIf { chartOffered } ?: CategoryViewType.LIST
                AnimatedContent(
                    targetState = targetView,
                    transitionSpec = {
                        fadeIn(motion.defaultEffectsSpec()) togetherWith
                            fadeOut(motion.fastEffectsSpec()) using
                            SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() }
                    },
                    label = "tag_view_transition"
                ) { viewType ->
                    val active = viewType == targetView
                    Box(Modifier.inertWhileLeaving(active)) {
                        when (viewType) {
                            CategoryViewType.CHART -> if (chartOffered) ChartCard {
                                TagPieChart(
                                    tags = uiState.tagBreakdown,
                                    currency = currency,
                                    selectedTag = selectedSlice,
                                    onSelect = onSelectSlice,
                                    onSeeTransactions = { tag -> drillDown(TransactionsDrillDown(tag = tag.name)) },
                                    active = active
                                )
                            }
                            CategoryViewType.LIST -> TagBreakdownCard(
                                tags = uiState.tagBreakdown,
                                currency = currency,
                                onTagClick = { tag -> drillDown(TransactionsDrillDown(tag = tag.name)) },
                                enabled = active
                            )
                        }
                    }
                }
                if (uiState.tagsOverlap) {
                    Footnote(stringResource(R.string.analytics_tag_overlap_note))
                } else if (uiState.tagBreakdown.isNotEmpty() && !uiState.tagSharesReconcile) {
                    Footnote(stringResource(R.string.analytics_tag_refund_note))
                }
            }

            // Day of week: there's no Transactions filter for a weekday, so rows don't drill in.
            AnalyticsGroupBy.DAY_OF_WEEK -> {
                val barColor = MaterialTheme.colorScheme.primary
                TagBreakdownCard(
                    tags = uiState.dayOfWeekBreakdown,
                    currency = currency,
                    visibleItemCount = uiState.dayOfWeekBreakdown.size,
                    barColor = { barColor },
                    icon = null,
                    onTagClick = null
                )
            }

            AnalyticsGroupBy.MERCHANT -> MerchantRows(
                merchants = uiState.topMerchants,
                currency = currency,
                visibleCount = 6,
                drillDown = drillDown
            )

            AnalyticsGroupBy.ACCOUNT -> {
                val accentColor = MaterialTheme.colorScheme.primary
                ExpandableGroupedList(items = uiState.accountBreakdown) { account, position ->
                    ShareRow(
                        position = position,
                        title = account.label,
                        amount = CurrencyFormatter.formatCurrency(account.amount, currency),
                        share = account.percentage,
                        barColor = accentColor,
                        onClick = { drillDown(TransactionsDrillDown(account = account.key)) },
                        leading = { TintBadge(Icons.Default.AccountBalanceWallet, accentColor) }
                    )
                }
            }
        }
    }
}

/** The grouping picker in the "Where it went" header (#422); a view choice, so Clear leaves it alone. */
@Composable
private fun GroupByMenuButton(
    groupBy: AnalyticsGroupBy,
    isProEntitled: Boolean,
    onSelected: (AnalyticsGroupBy) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { expanded = true }, shapes = ButtonDefaults.shapes()) {
            Text(groupBy.label(), modifier = Modifier.weight(1f, fill = false))
            Icon(
                Icons.Default.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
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
                                tint = yellow_dark.readableOn(listOf(MaterialTheme.colorScheme.surfaceContainer), GRAPHIC_CONTRAST),
                                modifier = Modifier.size(Dimensions.Icon.small)
                            )
                        }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelected(option)
                    }
                )
            }
        }
    }
}

/** Merchant rows: brand glyph, name and payment count, amount. */
@Composable
private fun MerchantRows(
    merchants: List<MerchantData>,
    currency: String,
    visibleCount: Int,
    drillDown: (TransactionsDrillDown) -> Unit
) {
    // Brand icon stays keyed on the raw merchant; only the label uses the alias (#583).
    val merchantDisplay = LocalMerchantDisplay.current
    ExpandableGroupedList(items = merchants, visibleCount = visibleCount) { merchant, position ->
        GroupedRow(
            position = position,
            onClick = { drillDown(TransactionsDrillDown(merchant = merchant.name)) },
            horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
        ) {
            BrandIcon(
                merchantName = merchant.name,
                size = Dimensions.Icon.avatar,
                showBackground = true
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
            ) {
                Text(text = merchantDisplay(merchant.name) ?: merchant.name, style = PennyWiseText.rowTitle)
                Text(
                    text = pluralStringResource(
                        if (merchant.isSubscription) R.plurals.analytics_transaction_count_subscription
                        else R.plurals.analytics_transaction_count,
                        merchant.transactionCount,
                        merchant.transactionCount
                    ),
                    style = PennyWiseText.rowSubtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = CurrencyFormatter.formatCurrency(merchant.amount, currency),
                    style = PennyWiseText.amountRow
                )
            }
        }
    }
}

/**
 * Activity within the selected period, grouped by day, month or year. A heatmap day or a line
 * point ([selectedDay], the point's first day) is selected in place and read out under the
 * chart, with a way to its list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrendSection(
    chartType: ChartType,
    onChartTypeSelected: (ChartType) -> Unit,
    data: List<BalancePoint>,
    lineSpan: PointSpan,
    selectionScope: String,
    buckets: List<BalanceBucket>,
    currency: String,
    typeFilter: TransactionTypeFilter,
    dailyData: List<BalancePoint>,
    selectedDay: LocalDate?,
    onSelectDay: (LocalDate?) -> Unit,
    drillDown: (TransactionsDrillDown) -> Unit,
    onOpenCalendar: () -> Unit
) {
    val label = when (typeFilter) {
        TransactionTypeFilter.EXPENSE, TransactionTypeFilter.SPENDING ->
            stringResource(R.string.insights_spending_trend)
        else -> stringResource(R.string.insights_type_trend, typeFilter.shortLabel())
    }
    val seeTransactions = stringResource(R.string.chart_selection_see_transactions)
    var showValues by rememberSaveable { mutableStateOf(false) }
    // A day the data no longer holds (a reload moved the range) shows as nothing selected.
    val selectedPoint = selectedDay?.takeIf { chartType == ChartType.HEATMAP }
        ?.let { day -> dailyData.firstOrNull { it.timestamp.toLocalDate() == day } }
    val selectedIndex = buckets.indexOfKey(selectedDay?.takeIf { chartType == ChartType.LINE }?.atStartOfDay())
    val trendDays = dailyData.first().timestamp.toLocalDate()..dailyData.last().timestamp.toLocalDate()
    val dayLabel = rememberDayReadoutLabel()
    val tick = rememberSelectionHaptic()
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)) {
        SectionHeaderV2(title = stringResource(R.string.analytics_trends), topSpacing = Spacing.none)
        ChartCard {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                ConnectedChoiceRow(
                    options = ChartType.entries,
                    selected = chartType,
                    onSelect = onChartTypeSelected,
                    label = { type ->
                        when (type) {
                            ChartType.LINE -> stringResource(R.string.analytics_chart_line)
                            ChartType.HEATMAP -> stringResource(R.string.analytics_chart_heatmap)
                        }
                    }
                )
                Column {
                    val selectedDate = selectedPoint?.timestamp?.toLocalDate()
                    Crossfade(
                        targetState = chartType,
                        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                        label = "chart_transition"
                    ) { type ->
                        when (type) {
                            ChartType.LINE -> key(selectionScope) {
                                BalanceChart(
                                    buckets = buckets,
                                    primaryCurrency = currency,
                                    selectedIndex = selectedIndex,
                                    onSelect = if (type == chartType) {
                                        { index -> onSelectDay(index?.let { buckets[it].from.toLocalDate() }) }
                                    } else null,
                                    span = lineSpan,
                                    label = label,
                                    height = Dimensions.Component.trendChartHeight
                                )
                            }
                            ChartType.HEATMAP -> SpendingHeatmap(
                                data = dailyData,
                                selectedDate = selectedDate,
                                // The heatmap fading out under the line chart takes no taps.
                                onDateClick = if (type == chartType) {
                                    { day ->
                                        tick()
                                        onSelectDay(toggledSelection(selectedDate, day))
                                    }
                                } else null,
                                spendView = typeFilter.isSpendView()
                            )
                        }
                    }
                    val lineReadout = selectedIndex?.let { index ->
                        val bucket = buckets[index]
                        val (dates, amount) = bucket.readout(lineSpan, dayLabel)
                        ChartReadout(
                            label = dates,
                            amount = amount,
                            primaryAction = ChartReadoutAction(seeTransactions) {
                                val (start, end) = trendLineDays(bucket, lineSpan.granularity(), trendDays)
                                drillDown(daysDrillDown(start, end))
                            }
                        )
                    }
                    ChartSelectionReadout(
                        readout = lineReadout ?: selectedPoint?.let { point ->
                            val day = point.timestamp.toLocalDate()
                            ChartReadout(
                                label = dayLabel(day),
                                amount = CurrencyFormatter.formatCurrency(point.balance, point.currency),
                                primaryAction = ChartReadoutAction(seeTransactions) { drillDown(daysDrillDown(day)) }
                            )
                        },
                        onClear = { onSelectDay(null) },
                        modifier = Modifier.padding(top = Spacing.md)
                    )
                }
                // Both actions share one row instead of stacking two text buttons.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    TextButton(onClick = { showValues = true }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.insights_chart_values))
                    }
                    if (chartType == ChartType.HEATMAP) {
                        TextButton(onClick = onOpenCalendar, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.calendar_open))
                        }
                    }
                }
            }
        }
    }
    if (showValues) {
        val heatmap = chartType == ChartType.HEATMAP
        val points = remember(heatmap, dailyData, data) { (if (heatmap) dailyData else data).sortedBy { it.timestamp } }
        val span = if (heatmap) PointSpan.DAY else lineSpan
        val fullDate = AppDates.dateFormatter()
        ModalBottomSheet(
            onDismissRequest = { showValues = false },
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
        ) {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = Dimensions.Padding.dialog,
                    end = Dimensions.Padding.dialog,
                    bottom = Dimensions.Padding.dialog
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
            ) {
                item {
                    SectionHeaderV2(title = label, topSpacing = Spacing.none)
                }
                items(points.size, key = { points[it].timestamp }) { i ->
                    val point = points[i]
                    val day = point.timestamp.toLocalDate()
                    GroupedRow(
                        position = ListItemPosition.from(i, points.size),
                        onClick = {
                            showValues = false
                            val (start, end) = trendBucketDays(day, span.granularity(), trendDays)
                            drillDown(daysDrillDown(start, end))
                        },
                        onClickLabel = seeTransactions
                    ) {
                        RowLabels(
                            title = span.readoutDate(day) { it.format(fullDate) },
                            subtitle = CurrencyFormatter.formatCurrency(point.balance, point.currency),
                            titleMaxLines = Int.MAX_VALUE
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.inline)
                        )
                    }
                }
            }
        }
    }
}

/** A selected day as the readout names it: "Tue, 14 Nov", with the year when it isn't this one. */
@Composable
private fun rememberDayReadoutLabel(): (LocalDate) -> String {
    val resources = LocalResources.current
    val style = AppDates.dateFormatStyle
    return remember(resources, style) {
        { day ->
            val date = if (day.year == LocalDate.now().year) AppDates.dayMonthFormatter() else AppDates.dateFormatter()
            resources.getString(R.string.calendar_day_date, day.format(AppDates.pattern("EEE")), day.format(date))
        }
    }
}

/** A view fading out under the next one: still drawn, but it takes no touches and leaves the accessibility tree. */
private fun Modifier.inertWhileLeaving(active: Boolean): Modifier =
    if (active) this else blockTouches().clearAndSetSemantics {}

/** A roomy flat card for a chart, matching the hero. */
@Composable
private fun ChartCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Box(modifier = Modifier.padding(Dimensions.Padding.card)) { content() }
    }
}

@Composable
private fun Footnote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.sm)
    )
}

/** The way to Money insights, named: as an icon in the top bar it said nothing. */
@Composable
private fun MoneyInsightsRow(onClick: () -> Unit) {
    GroupedRow(
        position = ListItemPosition.Single,
        onClick = onClick,
        horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
    ) {
        TintBadge(Icons.Default.Insights, MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(R.string.insights_title), style = PennyWiseText.rowTitle)
            Text(
                text = stringResource(R.string.insights_entry_body),
                style = PennyWiseText.rowSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(Dimensions.Icon.inline),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AskCard(onClick: () -> Unit) {
    GroupedRow(
        position = ListItemPosition.Single,
        onClick = onClick,
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
    ) {
        Text(
            text = stringResource(R.string.insights_ask),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.weight(1f)
        )
        Icon(
            Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer
        )
    }
}

@Composable
private fun AnalyticsGroupBy.label(): String = stringResource(
    when (this) {
        AnalyticsGroupBy.CATEGORY -> R.string.analytics_group_by_category
        AnalyticsGroupBy.MERCHANT -> R.string.analytics_group_by_merchant
        AnalyticsGroupBy.ACCOUNT -> R.string.analytics_group_by_account
        AnalyticsGroupBy.TAG -> R.string.analytics_group_by_tag
        AnalyticsGroupBy.DAY_OF_WEEK -> R.string.analytics_group_by_day_of_week
    }
)

private fun AnalyticsGroupBy.icon() = when (this) {
    AnalyticsGroupBy.CATEGORY -> Icons.Default.Category
    AnalyticsGroupBy.MERCHANT -> Icons.Default.Store
    AnalyticsGroupBy.ACCOUNT -> Icons.Default.AccountBalanceWallet
    AnalyticsGroupBy.TAG -> Icons.Default.Sell
    AnalyticsGroupBy.DAY_OF_WEEK -> Icons.Default.DateRange
}

@Composable
private fun EmptyAnalyticsState(
    hasHistory: Boolean,
    onScanSmsClick: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Dimensions.Padding.content),
        contentAlignment = Alignment.Center
    ) {
        if (hasHistory) {
            // Older transactions exist; this period or filter just has none.
            PennyWiseEmptyState(
                icon = Icons.AutoMirrored.Filled.ShowChart,
                headline = stringResource(R.string.analytics_empty_period_headline),
                description = stringResource(R.string.analytics_empty_period_description)
            )
        } else {
            PennyWiseEmptyState(
                icon = Icons.AutoMirrored.Filled.ShowChart,
                headline = stringResource(R.string.analytics_empty_headline),
                description = stringResource(R.string.analytics_empty_description),
                actionLabel = stringResource(R.string.analytics_empty_action),
                onAction = onScanSmsClick
            )
        }
    }
}
