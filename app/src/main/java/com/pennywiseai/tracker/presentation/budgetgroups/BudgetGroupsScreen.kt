package com.pennywiseai.tracker.presentation.budgetgroups

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.repository.BudgetGroupSpending
import com.pennywiseai.tracker.domain.spending.budgetPace
import com.pennywiseai.tracker.presentation.home.heroBudget
import com.pennywiseai.tracker.presentation.home.rememberToday
import com.pennywiseai.tracker.presentation.plan.PlanTabHost
import com.pennywiseai.tracker.presentation.plan.PlanTopBar
import com.pennywiseai.tracker.presentation.plan.planOverline
import com.pennywiseai.tracker.ui.animations.StaggeredEntrance
import com.pennywiseai.tracker.ui.animations.pwCollapse
import com.pennywiseai.tracker.ui.animations.pwExpand
import com.pennywiseai.tracker.ui.animations.rememberEntranceDone
import com.pennywiseai.tracker.ui.animations.staggerDelayMs
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.ClearSelectionOnBack
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.DockNavAction
import com.pennywiseai.tracker.ui.components.LocalNavDock
import com.pennywiseai.tracker.ui.components.NavDockAction
import com.pennywiseai.tracker.ui.components.OnTabReselect
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.PinWidgetMenu
import com.pennywiseai.tracker.ui.components.ScrubLineChart
import com.pennywiseai.tracker.ui.components.WavyMeter
import com.pennywiseai.tracker.ui.components.cards.BudgetStatusContent
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.RolloverLine
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.needsExchangeRate
import com.pennywiseai.tracker.ui.components.celebration.Celebration
import com.pennywiseai.tracker.ui.components.celebration.MonthUnderBudget
import com.pennywiseai.tracker.ui.components.celebration.MonthUnderBudgetCard
import com.pennywiseai.tracker.ui.components.mascot.Mascot
import com.pennywiseai.tracker.ui.components.mascot.MascotShape
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.widget.WidgetPinning
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

/** Gap between the blocks of a Plan section (switch, hero, list); rows inside a block sit 2dp apart. */
private val BlockGap = Spacing.smd

/** Budget status thresholds (% used), the same Home's budget card turns at. */
private const val WARN_PERCENT = 70f
private const val DANGER_PERCENT = 90f

/** About a second of frames to follow a focused budget while its details open. */
private const val FOCUS_SETTLE_FRAMES = 60

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BudgetGroupsScreen(
    viewModel: BudgetGroupsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {},
    onNavigateToGroupEdit: (Long) -> Unit = {},
    onNavigateToHistory: (Long, Int, Int) -> Unit = { _, _, _ -> },
    onNavigateToCategory: (BudgetCategoryRows) -> Unit = {},
    onNavigateToGoal: (Long) -> Unit = {},
    onNavigateToGoalEdit: (Long) -> Unit = {},
    onNavigateToExchangeRates: () -> Unit = {},
    createGoalOnOpen: Boolean = false,
    /** Set when drawn as the Plan tab's Budgets section; Goals then has its own section. */
    planTab: PlanTabHost? = null,
    /** The budget a Home row was tapped on: scrolled to, with its details open. */
    focusBudgetId: Long? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val underBudgetState by viewModel.underBudget.collectAsStateWithLifecycle()
    val celebrate by viewModel.celebrate.collectAsStateWithLifecycle()
    // A new day (on resume, or at midnight while open) moves days left on, as Home does,
    // and ends the under-budget card's week on time.
    val day = rememberToday()
    LaunchedEffect(day) { viewModel.refreshDate() }
    val goalsSection: (@Composable () -> Unit)? = if (planTab != null) null else {
        {
            com.pennywiseai.tracker.presentation.goals.GoalsSection(
                onOpenGoal = onNavigateToGoal,
                onCreateGoal = { onNavigateToGoalEdit(-1L) },
                createOnOpen = createGoalOnOpen,
                // With no budgets either, the budget card below is the screen's one mascot.
                mascot = uiState.hasGroups
            )
        }
    }
    // With the floating nav bar, the Plan tab docks "Add budget" beside it instead of a FAB.
    // That's the section's one add action: an "+ New budget" button at the end of the
    // list as well would be a second control for the same thing.
    val dockAdd = planTab != null && LocalNavDock.current != null
    if (dockAdd && uiState.hasGroups) {
        DockNavAction(
            NavDockAction(
                icon = Icons.Default.Add,
                contentDescription = stringResource(R.string.budgets_add),
                onClick = { onNavigateToGroupEdit(-1L) },
            )
        )
    }

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    PennyWiseScaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        customTopBar = {
            PlanTopBar(planTab) {
                CustomTitleTopAppBar(
                    scrollBehaviorSmall = scrollBehaviorSmall,
                    scrollBehaviorLarge = scrollBehaviorLarge,
                    title = stringResource(if (planTab != null) R.string.nav_plan else R.string.budgets_title),
                    overline = if (planTab != null) planOverline() else null,
                    hasBackButton = planTab == null,
                    actionContent = { if (uiState.hasGroups) PinWidgetMenu(WidgetPinning::isSupported, WidgetPinning::pinBudgetWidget) },
                    navigationContent = {
                        IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.budgets_back))
                        }
                    },
                    hazeState = hazeState
                )
            }
        },
        floatingActionButton = {
            if (uiState.hasGroups && !dockAdd) {
                FloatingActionButton(
                    onClick = { onNavigateToGroupEdit(-1L) },
                    // Above the nav bar laid over the Plan tab.
                    modifier = Modifier.padding(bottom = if (planTab != null) Dimensions.Component.bottomBarHeight else Spacing.none),
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.budgets_add))
                }
            }
        }
    ) { paddingValues ->
        if (uiState.isLoading) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(paddingValues),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { LoadingIndicator() }
            }
            return@PennyWiseScaffold
        }

        val selectedMonth = YearMonth.of(uiState.selectedYear, uiState.selectedMonth)
        if (!uiState.hasGroups && uiState.summaryMonth == selectedMonth) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(paddingValues)
                    .verticalScroll(rememberScrollState())
                    // Clear of the floating nav bar laid over the Plan tab.
                    .padding(bottom = if (planTab != null) Dimensions.Component.bottomBarHeight else Spacing.none)
            ) {
                Spacer(Modifier.height(Spacing.md))
                goalsSection?.let {
                    Box(Modifier.padding(horizontal = Dimensions.Padding.content).padding(bottom = BlockGap)) { it() }
                }
                // Nothing to page through on the current month; on another it's the way back.
                if (selectedMonth != YearMonth.now()) {
                    MonthSelector(
                        year = uiState.selectedYear,
                        month = uiState.selectedMonth,
                        isCurrentMonth = false,
                        onPrevious = { viewModel.selectPreviousMonth() },
                        onNext = { viewModel.selectNextMonth() }
                    )
                }
                EmptyBudgetState(
                    modifier = Modifier.fillMaxSize(),
                    onSmartDefaults = { viewModel.runSmartDefaults() },
                    onCreateNew = { onNavigateToGroupEdit(-1L) }
                )
            }
        } else {
            BudgetGroupsContent(
                modifier = Modifier.hazeSource(hazeState).background(MaterialTheme.colorScheme.background),
                topPadding = paddingValues.calculateTopPadding(),
                bottomPadding = paddingValues.calculateBottomPadding() + Dimensions.Component.fabScrollClearance +
                    if (planTab != null) Dimensions.Component.bottomBarHeight else Spacing.none,
                uiState = uiState,
                underBudget = underBudgetState.win,
                underBudgetReady = underBudgetState.ready,
                onUnderBudgetShown = viewModel::onUnderBudgetShown,
                onDismissUnderBudget = viewModel::dismissUnderBudget,
                goalsSection = goalsSection,
                focusBudgetId = focusBudgetId,
                onPreviousMonth = { viewModel.selectPreviousMonth() },
                onNextMonth = { viewModel.selectNextMonth() },
                onGroupClick = { groupId -> onNavigateToGroupEdit(groupId) },
                onDeleteGroup = { groupId -> viewModel.deleteGroup(groupId) },
                onMoveGroupUp = { groupId -> viewModel.moveGroupUp(groupId) },
                onMoveGroupDown = { groupId -> viewModel.moveGroupDown(groupId) },
                onNavigateToHistory = { groupId ->
                    val month = uiState.summaryMonth ?: selectedMonth
                    onNavigateToHistory(groupId, month.year, month.monthValue)
                },
                onCategoryClick = { spending, category ->
                    onNavigateToCategory(
                        spending.categoryRows(category, uiState.summary?.currency ?: uiState.currency, uiState.isUnifiedMode)
                    )
                },
                onAddRate = onNavigateToExchangeRates
            )
        }
        // Scaffold content stacks like a Box: this draws over the list.
        Celebration(play = celebrate, onFinished = viewModel::onCelebrated)
    }
}

@Composable
private fun EmptyBudgetState(
    modifier: Modifier = Modifier,
    onSmartDefaults: () -> Unit,
    onCreateNew: () -> Unit
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        PennyWiseCardV2(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.content),
            shape = MaterialTheme.shapes.extraLarge,
            contentPadding = Dimensions.Padding.empty
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                // Nothing budgeted yet, so the needle rests at zero.
                Mascot(size = Dimensions.Icon.extraLarge, shape = MascotShape.Gauge, interactive = true)

                Text(
                    text = stringResource(R.string.budgets_setup_title),
                    style = MaterialTheme.typography.titleLarge
                )

                Text(
                    text = stringResource(R.string.budgets_setup_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Button(
                    onClick = onSmartDefaults,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                    Spacer(modifier = Modifier.width(Spacing.sm))
                    Text(stringResource(R.string.budgets_setup_smart_defaults))
                }

                OutlinedButton(
                    onClick = onCreateNew,
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.budgets_setup_custom))
                }
            }
        }
    }
}

@Composable
private fun BudgetGroupsContent(
    modifier: Modifier = Modifier,
    topPadding: Dp,
    bottomPadding: Dp,
    uiState: BudgetGroupsUiState,
    underBudget: MonthUnderBudget?,
    underBudgetReady: Boolean,
    onUnderBudgetShown: (MonthUnderBudget) -> Unit,
    onDismissUnderBudget: (MonthUnderBudget) -> Unit,
    goalsSection: (@Composable () -> Unit)?,
    focusBudgetId: Long? = null,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onGroupClick: (Long) -> Unit,
    onDeleteGroup: (Long) -> Unit,
    onMoveGroupUp: (Long) -> Unit,
    onMoveGroupDown: (Long) -> Unit,
    onNavigateToHistory: (Long) -> Unit,
    onCategoryClick: (BudgetGroupSpending, String) -> Unit,
    onAddRate: () -> Unit = {}
) {
    val summary = uiState.summary ?: return
    val today = rememberToday()
    val selectedMonth = YearMonth.of(uiState.selectedYear, uiState.selectedMonth)
    val isCurrentMonth = selectedMonth == YearMonth.from(today)
    val summaryReady = uiState.summaryMonth == selectedMonth
    var paceSelection by rememberSaveable { mutableStateOf<String?>(null) }
    val paceIsActive = summaryReady && summary.currency == uiState.currency && !AmountPrivacy.hidden
    val selectedPaceBudget = paceSelection?.substringBeforeLast('|')?.takeIf { paceIsActive }?.let { scope ->
        summary.groups.firstOrNull { it.paceSelectionScope(summary.currency, uiState.isUnifiedMode) == scope }
    }
    val selectedPaceIndex = paceSelection?.substringAfterLast('|')?.toIntOrNull()?.takeIf { index ->
        selectedPaceBudget?.let { index in it.dailyCumulativeSpending.indices && index in it.dailyBudgetPace.indices } == true
    }
    if (paceSelection != null && selectedPaceIndex == null) {
        LaunchedEffect(paceSelection) { paceSelection = null }
    }
    ClearSelectionOnBack(selectedPaceIndex != null) { paceSelection = null }

    val heroId = if (isCurrentMonth && summaryReady) {
        summary.heroBudget(today)?.budgetId
    } else null
    val hero = summary.groups.firstOrNull { it.group.budget.id == heroId }
    // While another month loads, the last month's cards stay under the spinner, so they
    // keep their place and their meters ease to the new month instead of filling again.
    val otherGroups = summary.groups.filterNot { it.group.budget.id == heroId }
    // Last month's win belongs to this month's page only.
    val win = underBudget?.takeIf { isCurrentMonth }
    var deleteGroupId by remember { mutableStateOf<Long?>(null) }
    var deleteGroupName by remember { mutableStateOf("") }

    val hasAnimated = rememberEntranceDone()

    val lazyListState = rememberLazyListState()
    OnTabReselect { lazyListState.animateScrollToItem(0) }

    // Opened on one budget: scroll to it and open its details, once the list is in. Saveable,
    // so a rotation or a refreshed list doesn't do it again after the user has moved on.
    var focusPending by rememberSaveable { mutableStateOf(focusBudgetId != null) }
    var expandBudgetId by remember { mutableStateOf<Long?>(null) }
    // The win card loads after the list, and a lazy list keeps its first item in place, so the
    // card would land above the top, half hidden. A list still at its top scrolls up to show it.
    LaunchedEffect(win != null) {
        val cardIndex = if (goalsSection == null) 0 else 1
        if (win != null && !focusPending && lazyListState.firstVisibleItemIndex <= cardIndex + 1) {
            lazyListState.scrollToItem(0)
        }
    }
    // The win card is an optional header. Wait until its decision is in, then find the budget
    // by the same key the list uses, so a late card can't scroll the deep link to the row above.
    val headerSettled = !isCurrentMonth || underBudgetReady
    LaunchedEffect(summaryReady, headerSettled, win != null) {
        if (!focusPending || !summaryReady || !headerSettled || focusBudgetId == null) return@LaunchedEffect
        val index = budgetFocusIndex(
            focusBudgetId = focusBudgetId,
            hasGoals = goalsSection != null,
            hasWin = win != null,
            heroId = hero?.group?.budget?.id,
            otherIds = otherGroups.map { it.group.budget.id },
        ) ?: run {
            focusPending = false
            return@LaunchedEffect
        }
        expandBudgetId = focusBudgetId
        // Wait for the loaded list's layout: the card at that index has to be this budget.
        snapshotFlow { lazyListState.layoutInfo }.first { info ->
            info.totalItemsCount > index && info.visibleItemsInfo.none { it.index == index && it.key != focusBudgetId }
        }
        // To the top, with room to open below. Near the end of the list it can't get there
        // until its details have opened, so follow it while they animate in.
        for (frame in 0 until FOCUS_SETTLE_FRAMES) {
            lazyListState.scrollToItem(index)
            if (lazyListState.firstVisibleItemIndex == index && expandBudgetId == null) break
            withFrameNanos { }
        }
        // Spent only once it's on screen, so a rotation midway still lands on it.
        focusPending = false
    }

    // Rows of one block sit a grouped-list gutter apart; blocks add [BlockGap] on top.
    LazyColumn(
        state = lazyListState,
        modifier = modifier.fillMaxSize().overScrollVertical(),
        contentPadding = PaddingValues(
            start = Dimensions.Padding.content,
            end = Dimensions.Padding.content,
            top = Spacing.md + topPadding,
            bottom = bottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap),
        flingBehavior = rememberOverscrollFlingBehavior { lazyListState }
    ) {
        // Goals (#914) sit above the spending budgets; they aren't month-based.
        goalsSection?.let { item(key = "goals") { it() } }

        win?.let { w ->
            item(key = "under-budget") {
                LaunchedEffect(w.key) { onUnderBudgetShown(w) }
                MonthUnderBudgetCard(
                    win = w,
                    onDismiss = { onDismissUnderBudget(w) },
                    modifier = Modifier
                        .animateItem()
                        .padding(top = if (goalsSection != null) BlockGap else Spacing.none),
                )
            }
        }

        item(key = "month") {
            Box(Modifier.padding(top = if (goalsSection != null || win != null) BlockGap else Spacing.none)) {
                MonthSelector(
                    year = uiState.selectedYear,
                    month = uiState.selectedMonth,
                    isCurrentMonth = isCurrentMonth,
                    onPrevious = onPreviousMonth,
                    onNext = onNextMonth
                )
            }
        }

        if (!summaryReady) {
            item(key = "loading-budgets") {
                Box(Modifier.fillMaxWidth().padding(Spacing.lg), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
            }
        }

        val renderBudget: @Composable (BudgetGroupSpending, ListItemPosition, Boolean) -> Unit = { spending, position, isHero ->
            val budget = spending.group.budget
            val index = summary.groups.indexOfFirst { it.group.budget.id == budget.id }
            BudgetCard(
                groupSpending = spending,
                currency = summary.currency,
                position = position,
                hero = isHero,
                isFirst = index == 0,
                isLast = index == summary.groups.lastIndex,
                focused = budget.id == expandBudgetId,
                onFocusShown = { expandBudgetId = null },
                onEdit = { onGroupClick(budget.id) },
                onDelete = {
                    deleteGroupId = budget.id
                    deleteGroupName = budget.name
                },
                onMoveUp = { onMoveGroupUp(budget.id) },
                onMoveDown = { onMoveGroupDown(budget.id) },
                onViewHistory = { onNavigateToHistory(budget.id) },
                onCategoryClick = { onCategoryClick(spending, it) },
                selectedPaceIndex = selectedPaceIndex.takeIf { budget.id == selectedPaceBudget?.group?.budget?.id },
                onSelectPaceIndex = if (paceIsActive) { index ->
                    if (index != null) {
                        paceSelection = "${spending.paceSelectionScope(summary.currency, uiState.isUnifiedMode)}|$index"
                    } else if (budget.id == selectedPaceBudget?.group?.budget?.id) {
                        paceSelection = null
                    }
                } else null,
                onAddRate = onAddRate
            )
        }
        // The hero is the first of the same items, so a budget that turns hero (or stops
        // being one) on a month switch keeps its card and its meter eases.
        val budgets = listOfNotNull(hero) + otherGroups
        itemsIndexed(
            items = budgets,
            key = { _, group -> group.group.budget.id }
        ) { index, groupSpending ->
            val isHero = hero != null && index == 0
            val rowIndex = if (hero != null) index - 1 else index
            StaggeredEntrance(
                delayMs = staggerDelayMs(maxOf(rowIndex, 0)),
                skip = hasAnimated || isHero,
                modifier = Modifier
                    .animateItem()
                    .padding(top = if (isHero || rowIndex == 0) BlockGap else Spacing.none)
            ) {
                renderBudget(
                    groupSpending,
                    if (isHero) ListItemPosition.Single else ListItemPosition.from(rowIndex, otherGroups.size),
                    isHero
                )
            }
        }
    }

    // Delete confirmation dialog
    if (deleteGroupId != null) {
        AlertDialog(
            onDismissRequest = { deleteGroupId = null },
            title = { Text(stringResource(R.string.budgets_delete_title)) },
            text = { Text(stringResource(R.string.budgets_delete_message, deleteGroupName)) },
            confirmButton = {
                Button(
                    onClick = {
                        deleteGroupId?.let { onDeleteGroup(it) }
                        deleteGroupId = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.budgets_action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteGroupId = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.budgets_action_cancel))
                }
            }
        )
    }
}

/** The month the budgets show: flat arrows around the month, as on the spending calendar. */
@Composable
private fun MonthSelector(
    year: Int,
    month: Int,
    isCurrentMonth: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious, shapes = IconButtonDefaults.shapes()) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.budgets_previous_month)
            )
        }
        Text(
            text = YearMonth.of(year, month).format(AppDates.pattern("MMMM yyyy")),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        IconButton(onClick = onNext, enabled = !isCurrentMonth, shapes = IconButtonDefaults.shapes()) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.budgets_next_month)
            )
        }
    }
}

@Composable
private fun BudgetCard(
    groupSpending: BudgetGroupSpending,
    currency: String,
    position: ListItemPosition,
    hero: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    focused: Boolean = false,
    onFocusShown: () -> Unit = {},
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onViewHistory: () -> Unit,
    onCategoryClick: (String) -> Unit,
    selectedPaceIndex: Int?,
    onSelectPaceIndex: ((Int?) -> Unit)?,
    onAddRate: () -> Unit
) {
    var expanded by rememberSaveable(groupSpending.group.budget.id) { mutableStateOf(false) }
    // The budget Plan was opened on: its details open as it comes into view, once.
    LaunchedEffect(focused) {
        if (focused) {
            expanded = true
            onFocusShown()
        }
    }
    val detailAction = stringResource(
        if (expanded) R.string.plan_budget_hide_details else R.string.plan_budget_show_details
    )
    val needsRate = groupSpending.needsExchangeRate(currency)
    val color = if (hero) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    GroupedList {
        GroupedRow(
            position = if (expanded || needsRate) {
                if (position == ListItemPosition.Top || position == ListItemPosition.Single) ListItemPosition.Top
                else ListItemPosition.Middle
            } else position,
            containerColor = color,
            onClick = {
                expanded = !expanded
                if (!expanded) onSelectPaceIndex?.invoke(null)
            },
            modifier = Modifier.semantics { stateDescription = detailAction }
        ) {
            BudgetStatusContent(groupSpending, currency, hero = hero, dense = !hero, containerColor = color) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = LocalContentColor.current
                )
            }
        }
        val endPosition = if (position == ListItemPosition.Single || position == ListItemPosition.Bottom) {
            ListItemPosition.Bottom
        } else ListItemPosition.Middle
        if (needsRate) {
            GroupedRow(
                position = if (expanded) ListItemPosition.Middle else endPosition,
                onClick = onAddRate
            ) {
                RowLabels(title = stringResource(R.string.budget_rollover_add_rate), titleMaxLines = Int.MAX_VALUE)
            }
        }
        AnimatedVisibility(visible = expanded, enter = pwExpand(), exit = pwCollapse()) {
            GroupedColumn(position = endPosition) {
                BudgetDetails(
                    groupSpending = groupSpending,
                    currency = currency,
                    isFirst = isFirst,
                    isLast = isLast,
                    onEdit = onEdit,
                    onDelete = onDelete,
                    onMoveUp = onMoveUp,
                    onMoveDown = onMoveDown,
                    onViewHistory = onViewHistory,
                    onCategoryClick = onCategoryClick,
                    selectedPaceIndex = selectedPaceIndex.takeIf { expanded },
                    onSelectPaceIndex = onSelectPaceIndex.takeIf { expanded }
                )
            }
        }
    }
}

/** Category drill-down, pace and calculation before the budget’s management actions. */
@Composable
private fun BudgetDetails(
    groupSpending: BudgetGroupSpending,
    currency: String,
    isFirst: Boolean,
    isLast: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onViewHistory: () -> Unit,
    onCategoryClick: (String) -> Unit,
    selectedPaceIndex: Int?,
    onSelectPaceIndex: ((Int?) -> Unit)?
) {
    val budget = groupSpending.group.budget
    val isLimit = budget.groupType == BudgetGroupType.LIMIT
    val categories = groupSpending.categorySpending
    if (categories.isNotEmpty()) {
        GroupedList {
            categories.forEachIndexed { index, category ->
                val categoryColor = CategoryMapping.colorFor(category.categoryName)
                GroupedRow(
                    position = ListItemPosition.from(index, categories.size),
                    onClick = { onCategoryClick(category.categoryName) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Box(
                        Modifier.size(Dimensions.Icon.avatar).clip(CircleShape)
                            .background(categoryColor.copy(alpha = Dimensions.Alpha.categoryTint)),
                        contentAlignment = Alignment.Center
                    ) {
                        CategoryIcon(category = category.categoryName, size = Dimensions.Icon.inline, washAlpha = Dimensions.Alpha.categoryTint)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(categoryLabel(category.categoryName), style = PennyWiseText.rowTitle)
                        val actual = CurrencyFormatter.formatCurrency(category.actualAmount, currency)
                        val hasLimit = category.budgetAmount.signum() > 0
                        Text(
                            if (hasLimit) stringResource(
                                R.string.budgets_amount_of,
                                actual,
                                CurrencyFormatter.formatCurrency(category.budgetAmount, currency)
                            ) else actual,
                            style = PennyWiseText.rowSubtitle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (hasLimit && !AmountPrivacy.hidden) {
                            WavyMeter(
                                fraction = category.percentageUsed / 100f,
                                color = when {
                                    isLimit && category.percentageUsed >= DANGER_PERCENT -> MaterialTheme.colorScheme.error
                                    isLimit && category.percentageUsed >= WARN_PERCENT -> MaterialTheme.colorScheme.warning
                                    else -> categoryColor
                                },
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                dense = true
                            )
                        }
                    }
                }
            }
        }
    }

    if (isLimit && !AmountPrivacy.hidden &&
        groupSpending.dailyCumulativeSpending.size >= 2 && groupSpending.dailyBudgetPace.isNotEmpty()
    ) {
        key(currency, groupSpending.windowStart, groupSpending.windowEnd) {
            SpendingPaceChart(groupSpending, currency, selectedPaceIndex, onSelectPaceIndex)
        }
    }

    var showCalculation by rememberSaveable { mutableStateOf(false) }
    if (isLimit && (groupSpending.hasLimit || budget.limitAmount.signum() > 0)) {
        GroupedRow(position = ListItemPosition.Single, onClick = { showCalculation = !showCalculation }) {
            RowLabels(title = stringResource(R.string.plan_budget_calculation), titleMaxLines = Int.MAX_VALUE)
            Icon(
                if (showCalculation) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = stringResource(
                    if (showCalculation) R.string.subscriptions_collapse else R.string.subscriptions_expand
                )
            )
        }
        if (showCalculation) {
            val base = CurrencyFormatter.formatCurrency(groupSpending.baseBudget, currency)
            if (groupSpending.carry.signum() == 0) {
                Text(stringResource(R.string.plan_budget_base, base), style = MaterialTheme.typography.bodyMedium)
            }
            RolloverLine(groupSpending, currency)
            if (!currency.equals(budget.currency, ignoreCase = true) && budget.limitAmount.signum() > 0 &&
                groupSpending.hasLimit
            ) {
                Text(
                    stringResource(
                        R.string.plan_budget_converted_limit,
                        CurrencyFormatter.formatCurrency(budget.limitAmount, budget.currency),
                        currency
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        TextButton(
            onClick = onViewHistory,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.weight(1f),
            contentPadding = ButtonDefaults.TextButtonContentPadding
        ) {
            Text(stringResource(R.string.budgets_view_history))
        }
        FilledTonalButton(onClick = onEdit, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.budgets_edit))
        }
        Box {
            var showMenu by remember { mutableStateOf(false) }
            IconButton(onClick = { showMenu = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.budgets_more_options))
            }
            DropdownMenu(
                shape = MaterialTheme.shapes.large,
                expanded = showMenu,
                onDismissRequest = { showMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.budgets_move_up)) },
                    onClick = { showMenu = false; onMoveUp() },
                    leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, contentDescription = null) },
                    enabled = !isFirst
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.budgets_move_down)) },
                    onClick = { showMenu = false; onMoveDown() },
                    leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, contentDescription = null) },
                    enabled = !isLast
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.budgets_delete), color = MaterialTheme.colorScheme.error) },
                    onClick = { showMenu = false; onDelete() },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
                )
            }
        }
    }
}

@Composable
private fun SpendingPaceChart(
    spending: BudgetGroupSpending,
    currency: String,
    selectedIndex: Int?,
    onSelect: ((Int?) -> Unit)?
) {
    val cumulativeSpending = spending.dailyCumulativeSpending
    val paceValues = spending.dailyBudgetPace
    val themeColors = MaterialTheme.colorScheme
    val currentPlan = paceValues[cumulativeSpending.lastIndex.coerceAtMost(paceValues.lastIndex)]
    val isOverPace = cumulativeSpending.last() > currentPlan
    val spendingColor = if (isOverPace) themeColors.error else themeColors.primary
    val today = rememberToday()
    val pace = if (today in spending.windowStart..spending.windowEnd) {
        val elapsed = java.time.temporal.ChronoUnit.DAYS.between(spending.windowStart, today).toInt() + 1
        budgetPace(spending.totalActual, spending.totalBudget, elapsed, spending.windowDays)
    } else null

    val actualPlot = remember(cumulativeSpending) { cumulativeSpending.map(BigDecimal::toDouble) }
    val planPlot = remember(paceValues) { paceValues.map(BigDecimal::toDouble) }
    val dateFormat = AppDates.dateFormatter()
    val dayMonth = AppDates.dayMonthFormatter()

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        ScrubLineChart(
            values = actualPlot,
            comparison = planPlot,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            yLabel = { CurrencyFormatter.formatAbbreviated(it, currency) },
            xLabel = { index -> spending.windowStart.plusDays(index.toLong()).format(dayMonth) },
            contentDescription = stringResource(
                R.string.line_chart_summary,
                stringResource(R.string.budgets_chart_actual),
                spending.windowStart.format(dateFormat),
                spending.windowStart.plusDays(cumulativeSpending.lastIndex.toLong()).format(dateFormat),
                CurrencyFormatter.formatCurrency(cumulativeSpending.max(), currency),
                CurrencyFormatter.formatCurrency(cumulativeSpending.min(), currency)
            ),
            lineColor = spendingColor,
            height = Dimensions.Component.budgetPaceChartHeight
        )

        val caption = if (selectedIndex != null) {
            val day = paceDay(spending.windowStart, selectedIndex, cumulativeSpending[selectedIndex], paceValues[selectedIndex], currency)
            val date = day.date.format(dayMonth)
            val spent = CurrencyFormatter.formatCurrency(day.spent, currency)
            val plan = CurrencyFormatter.formatCurrency(day.plan, currency)
            val gap = CurrencyFormatter.formatCurrency(day.gap.abs(), currency)
            when (day.gap.signum()) {
                1 -> stringResource(R.string.plan_budget_pace_day_over, date, spent, plan, gap)
                -1 -> stringResource(R.string.plan_budget_pace_day_under, date, spent, plan, gap)
                else -> stringResource(R.string.plan_budget_pace_day_on, date, spent, plan)
            }
        } else {
            stringResource(
                R.string.plan_budget_pace_summary,
                CurrencyFormatter.formatCurrency(cumulativeSpending.last(), currency),
                CurrencyFormatter.formatCurrency(currentPlan, currency)
            )
        }
        Text(
            caption,
            style = MaterialTheme.typography.bodySmall,
            color = themeColors.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        if (pace != null) {
            WavyMeter(
                fraction = spending.percentageUsed / 100f,
                color = spendingColor,
                trackColor = themeColors.surfaceContainerHighest,
                dense = true,
                modifier = Modifier.heightIn(min = Dimensions.Component.paceTickHeight).drawWithContent {
                    drawContent()
                    val fraction = if (layoutDirection == LayoutDirection.Rtl) 1f - pace.todayFraction else pace.todayFraction
                    val width = Dimensions.Component.paceTickWidth.toPx()
                    val x = (size.width * fraction).coerceIn(width / 2, size.width - width / 2)
                    drawLine(themeColors.onSurface, Offset(x, 0f), Offset(x, size.height), strokeWidth = width, cap = StrokeCap.Round)
                }
            )
            Text(
                when {
                    pace.isOverBudget -> stringResource(
                        R.string.budgets_over_budget,
                        CurrencyFormatter.formatCurrency(spending.totalActual - spending.totalBudget, currency)
                    )
                    pace.daysOver > 0 -> pluralStringResource(R.plurals.budget_card_days_over_pace, pace.daysOver, pace.daysOver)
                    pace.daysOver < 0 -> (-pace.daysOver).let {
                        pluralStringResource(R.plurals.budget_card_days_under_pace, it, it)
                    }
                    else -> stringResource(R.string.budget_card_on_pace)
                },
                style = MaterialTheme.typography.bodySmall,
                color = themeColors.onSurfaceVariant
            )
        }
        Text(
            stringResource(R.string.budget_pace_explainer),
            style = MaterialTheme.typography.bodySmall,
            color = themeColors.onSurfaceVariant
        )
    }
}

/** A day on a budget's pace chart: [spent] by then against the even-pace [plan], [gap] over it (negative: under). */
internal data class PaceDay(val date: LocalDate, val spent: BigDecimal, val plan: BigDecimal) {
    val gap: BigDecimal get() = spent - plan
}

/** Round to the same precision as the displayed amounts before measuring the gap. */
internal fun paceDay(windowStart: LocalDate, index: Int, spent: BigDecimal, plan: BigDecimal, currency: String): PaceDay {
    val digits = MinorUnits.digits(currency)
    return PaceDay(
        date = windowStart.plusDays(index.toLong()),
        spent = spent.setScale(digits, RoundingMode.HALF_EVEN),
        plan = plan.setScale(digits, RoundingMode.HALF_EVEN)
    )
}

private fun BudgetGroupSpending.paceSelectionScope(currency: String, isUnified: Boolean): String =
    "${group.budget.id}|$currency|$isUnified|$windowStart|$windowEnd"

/**
 * The rows behind a budget's category line: [category] over the days its spend was counted, in
 * every profile, or in the accounts or profile the budget is limited to ([scope]). With [currencyOnly] only rows written in
 * [currency], as a budget counts outside unified mode; without it every currency, converted.
 * [without]: the budget's other lines, left out of [category]'s sub-categories, as a
 * sub-category with its own line doesn't count toward its parent's (#1425).
 */
data class BudgetCategoryRows(
    val category: String,
    val start: LocalDate,
    val end: LocalDate,
    val currency: String,
    val currencyOnly: Boolean,
    val without: List<String> = emptyList(),
    val scope: BudgetScope? = null,
)

/**
 * [category]'s line on this card as [BudgetCategoryRows]: the budget's own window, not the list's
 * This Month, up to the day its spend runs to.
 */
internal fun BudgetGroupSpending.categoryRows(category: String, currency: String, unified: Boolean) = BudgetCategoryRows(
    category = category,
    start = windowStart,
    end = minOf(windowEnd, displayedCapDate).coerceAtLeast(windowStart),
    currency = currency,
    currencyOnly = !unified,
    without = group.categories.filter { it.matchType == null && it.categoryName != category }.map { it.categoryName },
    scope = group.budget.scope.takeIf { it.isLimited },
)
