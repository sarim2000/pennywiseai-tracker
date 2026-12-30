package com.pennywiseai.tracker.presentation.home

import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.work.WorkInfo
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.data.preferences.HomeSectionLayout
import com.pennywiseai.tracker.data.preferences.HomeShortcut
import com.pennywiseai.tracker.data.trip.runningTripOf
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.domain.review.ReviewKind
import com.pennywiseai.tracker.domain.spending.defaultTypeFilter
import com.pennywiseai.tracker.presentation.review.ReviewPromptBanner
import com.pennywiseai.tracker.presentation.settings.BackgroundAccessViewModel
import com.pennywiseai.tracker.receiver.QuickCategoryPickerActivity
import com.pennywiseai.tracker.ui.animations.StaggeredEntrance
import com.pennywiseai.tracker.ui.animations.rememberEntranceDone
import com.pennywiseai.tracker.ui.animations.staggerDelayMs
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.DockNavAction
import com.pennywiseai.tracker.ui.components.GreetingCard
import com.pennywiseai.tracker.ui.components.LocalNavDock
import com.pennywiseai.tracker.ui.components.NavDockAction
import com.pennywiseai.tracker.ui.components.OnTabReselect
import com.pennywiseai.tracker.ui.components.PaydaySuggestionCard
import com.pennywiseai.tracker.ui.components.PennyWiseEmptyState
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.ProHomeCard
import com.pennywiseai.tracker.ui.components.RecurringSuggestionsCard
import com.pennywiseai.tracker.ui.components.SmsAccessCard
import com.pennywiseai.tracker.ui.components.TrackingProblemCard
import com.pennywiseai.tracker.ui.components.cards.CashFlowCard
import com.pennywiseai.tracker.ui.components.celebration.MonthUnderBudgetCard
import com.pennywiseai.tracker.ui.components.rememberSmsAccess
import com.pennywiseai.tracker.ui.components.rememberTripNow
import com.pennywiseai.tracker.ui.components.skeleton.BalanceCardSkeleton
import com.pennywiseai.tracker.ui.components.skeleton.TransactionItemSkeleton
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.TrackingProblem
import com.pennywiseai.tracker.utils.canReceiveSms
import com.pennywiseai.tracker.utils.trackingProblem
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel = hiltViewModel(),
    onAccountClick: (bankName: String, accountLast4: String) -> Unit,
    blurEffects: Boolean = false,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToTransactions: () -> Unit = {},
    onNavigateToSubscriptions: () -> Unit = {},
    onBillClick: (Long) -> Unit = {},
    onNavigateToReview: (ReviewKind) -> Unit = {},
    /** Opens the Week review on the week starting that day. */
    onNavigateToWeekReview: (java.time.LocalDate) -> Unit = {},
    onNavigateToInsights: () -> Unit = {},
    onNavigateToNetWorth: (currency: String) -> Unit = {},
    onNavigateToShareStudio: () -> Unit = {},
    onNavigateToAchievements: () -> Unit = {},
    onNavigateToBudgets: () -> Unit = {},
    onBudgetClick: (Long) -> Unit = {},
    onNavigateToGoals: () -> Unit = {},
    onNavigateToLoans: () -> Unit = {},
    onNavigateToReimbursements: () -> Unit = {},
    onNavigateToTransactionGroups: () -> Unit = {},
    onLoanClick: (Long) -> Unit = {},
    onNavigateToAddScreen: () -> Unit = {},
    onNavigateToManageAccounts: () -> Unit = {},
    onNavigateToProfiles: () -> Unit = {},
    onNavigateToBackgroundAccess: () -> Unit = {},
    onNavigateToSmsCheckup: () -> Unit = {},
    onNavigateToSearch: () -> Unit = {},
    onNavigateToCalendar: () -> Unit = {},
    onNavigateToRecurring: () -> Unit = {},
    onTransactionClick: (Long) -> Unit = {},
    onGroupClick: (Long) -> Unit = {},
    onGoalClick: (Long) -> Unit = {},
    /** Opens the rows behind one of Home's figures, in the window, profile and currency it counts. */
    onOpenFigureRows: (HomeFigureRows) -> Unit = {},
    /** Opens the Ask tab; null while that tab is hidden. Home has no Ask entry of its own (the tab is it). */
    onFabPositioned: (Rect) -> Unit = {},
    /** Whether a sheet or dialog is open over Home: an app update's sheet and restart wait for it. */
    onOverlayChange: (Boolean) -> Unit = {},
    /** "Can I afford it?" was tapped in Ask: opens Safe to spend ready for a price. */
    affordRequested: Boolean = false,
    onAffordHandled: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val safeToSpend by viewModel.safeToSpend.collectAsStateWithLifecycle()
    val profileAccountKeys by viewModel.profileAccountKeys.collectAsStateWithLifecycle()
    val splitCounts by viewModel.splitCounts.collectAsStateWithLifecycle()
    // Time to full display: the hero and recent list show data, not skeletons.
    ReportDrawnWhen { !uiState.isLoading && uiState.isHeroReady(safeToSpend) }
    val isProEntitled by viewModel.isProEntitled.collectAsStateWithLifecycle()
    val currentCycleWindow by viewModel.currentCycleWindow.collectAsStateWithLifecycle()
    var showUpgradeSheet by rememberSaveable { mutableStateOf(false) }
    val deletedTransaction by viewModel.deletedTransaction.collectAsStateWithLifecycle()
    val smsScanWorkInfo by viewModel.smsScanWorkInfo.collectAsStateWithLifecycle()
    val lastScanAt by viewModel.lastScanAt.collectAsStateWithLifecycle()
    val groupSummaries by viewModel.groupSummaries.collectAsStateWithLifecycle()
    // Moves on its own when a trip starts or ends by time, not only when the data changes.
    val tripNow = rememberTripNow(groupSummaries.map { it.group })
    val runningTrip = runningTripOf(groupSummaries, tripNow)
    var stopTripId by rememberSaveable { mutableStateOf<Long?>(null) }
    val goals by viewModel.goals.collectAsStateWithLifecycle()
    val pendingReimbursements by viewModel.pendingReimbursements.collectAsStateWithLifecycle()
    val homeSectionLayout by viewModel.homeSectionLayout.collectAsStateWithLifecycle()
    val homeShortcuts by viewModel.homeShortcuts.collectAsStateWithLifecycle()
    val showSafeToSpend = homeSectionLayout.any { it.first == HomeSection.SAFE_TO_SPEND && it.second }
    val reviewPrompt by viewModel.reviewPrompt.collectAsStateWithLifecycle()
    val underBudgetWin by viewModel.underBudgetWin.collectAsStateWithLifecycle()
    val weeklyGuess by viewModel.weeklyGuess.collectAsStateWithLifecycle()
    val guessSheet by viewModel.guessSheet.collectAsStateWithLifecycle()
    val showProHomeCard by viewModel.showProHomeCard.collectAsStateWithLifecycle()
    val paydaySuggestion by viewModel.paydaySuggestion.collectAsStateWithLifecycle()
    val recurringSuggestions by viewModel.recurringSuggestions.collectAsStateWithLifecycle()
    val unsorted by viewModel.unsorted.collectAsStateWithLifecycle()
    val hasAnyTransactions by viewModel.hasAnyTransactions.collectAsStateWithLifecycle()
    var showSafeToSpendSheet by rememberSaveable { mutableStateOf(false) }
    var askPrice by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current
    // A grant from the card, the sync button or app settings starts the first scan.
    val smsAccess = rememberSmsAccess(onGranted = viewModel::onSmsAccessGranted)
    // Recreated while App info was open: access starts granted, so onGranted never fires.
    LaunchedEffect(smsAccess.granted) {
        if (smsAccess.granted) viewModel.runPendingScan()
    }
    // The "tap here to scan" hint needs access Home opened with: without it the SMS access
    // card asks instead, and a grant made here already starts the scan the hint would teach.
    val hadSmsAccessOnOpen = remember { smsAccess.granted }
    val scanHintTarget: ((Rect) -> Unit)? = onFabPositioned.takeIf { hadSmsAccessOnOpen }
    LaunchedEffect(uiState.smsAccessNeeded) {
        if (uiState.smsAccessNeeded) {
            viewModel.onSmsAccessPrompted()
            smsAccess.request()
        }
    }

    // Fixes happen in system Settings, so every check reruns on return.
    val context = LocalContext.current
    // Walks the oldest unsorted spends through the quick category picker.
    val sortUnsorted = {
        // The pile can empty between the shortcut showing and the tap; walk() needs one id.
        val ids = unsorted.take(UNSORTED_WALK_SIZE)
        if (ids.isNotEmpty()) context.startActivity(QuickCategoryPickerActivity.walk(context, ids, fromHome = true, wholePile = ids.size == unsorted.size))
    }
    // Unsorted is a queue: with nothing to sort it steps out of the row until there is.
    val shownShortcuts = homeShortcuts.filter { it != HomeShortcut.UNSORTED || unsorted.isNotEmpty() }
    // The Unsorted shortcut carries the same count and walk as the "need a category" row: one is enough.
    val unsortedInShortcuts = HomeShortcut.UNSORTED in homeShortcuts &&
        homeSectionLayout.any { it.first == HomeSection.SHORTCUTS && it.second }
    val showUnsortedRow = unsorted.isNotEmpty() && !unsortedInShortcuts
    val openShortcut: (HomeShortcut) -> Unit = { shortcut ->
        when (shortcut) {
            HomeShortcut.UNSORTED -> sortUnsorted()
            HomeShortcut.SEARCH -> onNavigateToSearch()
            HomeShortcut.BILLS -> onNavigateToSubscriptions()
            HomeShortcut.CALENDAR -> onNavigateToCalendar()
            HomeShortcut.ACCOUNTS -> onNavigateToManageAccounts()
            HomeShortcut.BUDGETS -> onNavigateToBudgets()
            HomeShortcut.GOALS -> onNavigateToGoals()
            HomeShortcut.REVIEW -> onNavigateToReview(ReviewKind.MONTH)
            HomeShortcut.RECURRING -> onNavigateToRecurring()
            HomeShortcut.CHECKUP -> onNavigateToSmsCheckup()
        }
    }
    val backgroundAccess: BackgroundAccessViewModel = hiltViewModel()
    val insightsViewModel: com.pennywiseai.tracker.presentation.insights.InsightsViewModel = hiltViewModel()
    // Only loaded while the section is shown: hidden, it costs nothing.
    val topInsights = if (homeSectionLayout.contains(HomeSection.INSIGHTS to true)) {
        com.pennywiseai.tracker.presentation.insights.homeInsights(
            active = insightsViewModel.active.collectAsStateWithLifecycle().value,
            budgetsOnHome = homeSectionLayout.contains(HomeSection.BUDGETS to true) && uiState.budgetSummary != null,
        )
    } else {
        emptyList()
    }
    val backgroundState by backgroundAccess.state.collectAsStateWithLifecycle()
    var canReceiveSms by remember { mutableStateOf(context.canReceiveSms()) }
    // Read on resume too, so a snooze that ran out while Home sat in the background ends.
    var resumedAtMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        backgroundAccess.refresh()
        canReceiveSms = context.canReceiveSms()
        resumedAtMillis = System.currentTimeMillis()
        onPauseOrDispose { }
    }
    val trackingCardSnoozedUntil by viewModel.trackingCardSnoozedUntil.collectAsStateWithLifecycle()
    val trackingIssue = trackingProblem(smsAccess.granted && canReceiveSms, backgroundState)
        .takeIf { resumedAtMillis >= trackingCardSnoozedUntil }

    // The hero leads with the overall budget when there is one (in its one currency).
    val today = rememberToday()
    val heroBudget = remember(uiState.budgetSummary, today, uiState.selectedProfileId) {
        uiState.budgetSummary?.heroBudget(today, uiState.selectedProfileId)
    }
    // This cycle's rows of a type (null for all) up to [end], as Home counted them: its
    // profile, and its one currency unless unified mode converts every currency into it.
    val openFigureRows: (TransactionTypeFilter, LocalDate) -> Unit = { type, end ->
        onOpenFigureRows(
            HomeFigureRows(
                type = type,
                start = currentCycleWindow.first,
                end = end,
                currency = uiState.selectedCurrency,
                currencyOnly = !uiState.isUnifiedMode,
                profileId = uiState.selectedProfileId,
            )
        )
    }
    // The hero's figures stop at today: a future-dated row counts on its day.
    val heroRowsEnd = maxOf(currentCycleWindow.first, today)
    // The carousel leaves out the budget the hero already shows; with nothing else, no section.
    val carouselBudgets = uiState.budgetSummary?.takeIf { summary ->
        summary.groups.isEmpty() || summary.groups.any { it.group.budget.id != heroBudget?.budgetId }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // State for full resync confirmation dialog
    var showFullResyncDialog by remember { mutableStateOf(false) }

    // Bottom sheet menu state
    var showMenuSheet by remember { mutableStateOf(false) }
    var showEditWidgetsSheet by remember { mutableStateOf(false) }
    val sheetState = rememberBottomSheetState(SheetValue.Hidden)

    // Profile filter dropdown state
    var showProfileFilterMenu by remember { mutableStateOf(false) }
    val deletedMessage = stringResource(R.string.home_transaction_deleted)
    val undoLabel = stringResource(R.string.home_undo)

    // Haptic feedback
    val view = LocalView.current

    // Set while the floating nav bar is up: Sync docks beside it, and Add
    // moves to the header so no FAB stack floats over the content.
    val navDock = LocalNavDock.current

    // Haptic when a scan seen running here succeeds, not again each time Home comes back.
    var scanRan by remember { mutableStateOf(false) }
    LaunchedEffect(smsScanWorkInfo?.state) {
        val state = smsScanWorkInfo?.state ?: return@LaunchedEffect
        val finishedHere = state.isFinished && scanRan
        scanRan = !state.isFinished
        if (finishedHere && state == WorkInfo.State.SUCCEEDED) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
    }

    // Scroll behaviors for collapsible TopAppBar
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // Haze state for TopAppBar blur
    val hazeState = remember { HazeState() }

    // LazyColumn scroll state for overscroll physics
    val lazyListState = rememberLazyListState()
    OnTabReselect { lazyListState.animateScrollToItem(0) }

    // Staggered entrance — only animates on first composition.
    val hasAnimated = rememberEntranceDone()

    // Check for in-app reviews when the screen is first displayed (updates: MainActivity)
    LaunchedEffect(Unit) {
        // Refresh account balances to ensure proper currency conversion
        viewModel.refreshAccountBalances()

        (activity as? ComponentActivity)?.let { viewModel.checkForInAppReview(it) }
    }

    // A new day moves the forecast, Safe to spend and the under-budget card on, even with no data
    // change: on resume, and at midnight while Home stays open.
    LaunchedEffect(today) {
        viewModel.refreshDate()
        insightsViewModel.refreshDate()
    }

    // Refresh hidden accounts whenever this screen becomes visible
    // This ensures changes from ManageAccountsScreen are reflected immediately
    DisposableEffect(Unit) {
        viewModel.refreshHiddenAccounts()
        onDispose { }
    }

    // Handle delete undo snackbar
    LaunchedEffect(deletedTransaction) {
        deletedTransaction?.let { transaction ->
            // Clear the state immediately to prevent re-triggering
            viewModel.clearDeletedTransaction()

            scope.launch {
                val result = snackbarHostState.showSnackbar(
                    message = deletedMessage,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short
                )
                if (result == SnackbarResult.ActionPerformed) {
                    // Pass the transaction directly since state is already cleared
                    viewModel.undoDeleteTransaction(transaction)
                }
            }
        }
    }

    // From Ask: once Home knows its accounts, open the sheet, or say what's missing.
    val noAccountsMessage = stringResource(R.string.afford_no_accounts)
    LaunchedEffect(affordRequested, safeToSpend != null, uiState.isBalanceReady, uiState.accountBalances.isEmpty()) {
        if (!affordRequested) return@LaunchedEffect
        if (safeToSpend != null) {
            askPrice = true
            showSafeToSpendSheet = true
        } else if (uiState.isBalanceReady && uiState.accountBalances.isEmpty()) {
            scope.launch { snackbarHostState.showSnackbar(noAccountsMessage) }
        } else {
            return@LaunchedEffect
        }
        onAffordHandled()
    }

    // Before any saved choice only Home hides amounts (#1077): all of Home, not just the hero.
    // Off as soon as Home starts to leave, so the next screen shows its numbers from its first frame.
    val leaving = LocalNavAnimatedContentScope.current.transition.targetState == EnterExitState.PostExit
    DisposableEffect(uiState.isBalanceHidden, leaving) {
        AmountPrivacy.homeHidden = uiState.isBalanceHidden && !leaving
        onDispose { AmountPrivacy.homeHidden = false }
    }

    // Clear snackbar when navigating away
    DisposableEffect(Unit) {
        onDispose {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    PennyWiseScaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        // The bottom nav bar is overlaid on top of this Scaffold by MainScreen,
        // so pad the host clear of it — otherwise snackbars (notably the
        // "restart to apply update" prompt) render behind the nav bar.
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = Dimensions.Component.bottomBarHeight)
            ) { data -> Snackbar(data, shape = MaterialTheme.shapes.large) }
        },
        customTopBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = "PennyWise",
                isHomeScreen = true,
                userName = uiState.userName,
                profileImageUri = uiState.profileImageUri,
                profileBackgroundColor = uiState.profileBackgroundColor,
                isPro = isProEntitled,
                onProfileClick = onNavigateToSettings,
                hazeState = hazeState,
                blurEffects = blurEffects,
                actionContent = {
                    HomeTopBarActions(
                        blurEffects = blurEffects,
                        profiles = uiState.profiles,
                        selectedProfileId = uiState.selectedProfileId,
                        showProfileFilterMenu = showProfileFilterMenu,
                        onOpenProfileFilter = { showProfileFilterMenu = true },
                        onProfileSelected = { viewModel.updateSelectedProfile(it) },
                        onManageProfiles = onNavigateToProfiles,
                        onDismissProfileFilter = { showProfileFilterMenu = false },
                        onMoreClick = { showMenuSheet = true }
                    )
                },
                extraInfoCard = {
                    GreetingCard(
                        userName = uiState.userName,
                        profileImageUri = uiState.profileImageUri,
                        profileBackgroundColor = uiState.profileBackgroundColor,
                        onAvatarClick = onNavigateToSettings,
                        onMenuClick = { showMenuSheet = true },
                        profiles = uiState.profiles,
                        selectedProfileId = uiState.selectedProfileId,
                        onProfileSelected = { viewModel.updateSelectedProfile(it) },
                        onManageProfiles = onNavigateToProfiles,
                        isProEntitled = isProEntitled,
                        status = {
                            HomeSyncStatus(
                                isScanning = uiState.isScanning,
                                newCount = uiState.scanNewCount,
                                lastScanAt = lastScanAt,
                                onSync = { viewModel.scanSmsMessages() },
                                onFullResync = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    showFullResyncDialog = true
                                },
                                // The FAB stack has its own Sync for the tutorial in the Normal nav style.
                                onPositioned = scanHintTarget.takeIf { navDock != null }
                            )
                        }
                    )
                }
            )
        }
    ) { paddingValues ->
        // Only for new users (no transactions yet): the long-press hint under Sync.
        val showSyncHint = uiState.recentItems.isEmpty() && !uiState.isLoading
        val syncHintHeight = if (showSyncHint) homeSyncHintHeight() else 0.dp
        Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            // Home sits on the plain background, like every other tab.
            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .overScrollVertical(),
                flingBehavior = rememberOverscrollFlingBehavior { lazyListState },
                contentPadding = PaddingValues(
                    top = Spacing.md + paddingValues.calculateTopPadding(),
                    // Clears the nav bar plus the actions floating above it.
                    bottom = homeListBottomPadding(
                        systemBarBottom = paddingValues.calculateBottomPadding(),
                        floatingNav = navDock != null,
                        syncHintHeight = syncHintHeight
                    )
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                // 1. The hero: what's left in the overall budget, or this month's spending.
                item(key = "hero") {
                    StaggeredEntrance(delayMs = 0L, skip = hasAnimated) {
                        if (!uiState.isHeroReady(safeToSpend)) {
                            BalanceCardSkeleton(
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                            )
                        } else {
                            com.pennywiseai.tracker.ui.components.cards.BalanceCard(
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                totalBalance = uiState.totalBalance,
                                monthlyChange = uiState.monthlyChange,
                                monthlyChangePercent = uiState.monthlyChangePercent,
                                currency = uiState.selectedCurrency,
                                currentMonthIncome = uiState.currentMonthIncome,
                                currentMonthExpenses = uiState.currentMonthExpenses,
                                currentMonthLent = uiState.currentMonthLent,
                                // Already in Expenses when card purchases count there (#705).
                                currentMonthOnCards = if (uiState.countCreditCardAsExpense) BigDecimal.ZERO else uiState.currentMonthCreditCard,
                                currentMonthTotal = uiState.currentMonthTotal,
                                spendingHistory = uiState.spendingHistory,
                                lastMonthSpendingHistory = uiState.lastMonthSpendingHistory,
                                lastMonthSpending = uiState.lastMonthExpenses,
                                availableCurrencies = uiState.availableCurrencies,
                                isUnifiedMode = uiState.isUnifiedMode,
                                isApproximate = uiState.isApproximateBalance,
                                isBalanceHidden = uiState.isBalanceHidden,
                                onToggleBalanceVisibility = { viewModel.toggleBalanceVisibility() },
                                onCurrencySelected = { viewModel.selectCurrency(it) },
                                hasAccounts = uiState.accountBalances.isNotEmpty(),
                                budget = heroBudget,
                                cycleEnd = currentCycleWindow.second,
                                onOpen = heroBudget?.let { hero -> { onBudgetClick(hero.budgetId) } }
                                    ?: { openFigureRows(TransactionTypeFilter.ALL, heroRowsEnd) },
                                onOpenIncome = { openFigureRows(TransactionTypeFilter.INCOME, heroRowsEnd) },
                                // Spending (card spend too) when that's how Home counts this figure.
                                onOpenExpenses = { openFigureRows(defaultTypeFilter(uiState.countCreditCardAsExpense), heroRowsEnd) },
                                onOpenOnCards = { openFigureRows(TransactionTypeFilter.CREDIT, heroRowsEnd) },
                                onOpenNetWorth = { onNavigateToNetWorth(uiState.selectedCurrency) },
                                // Safe to spend is the hero's foot, not a second money card under it.
                                footer = safeToSpend?.takeIf { showSafeToSpend }?.let { state ->
                                    {
                                        SafeToSpendLine(
                                            state = state,
                                            isBalanceHidden = uiState.isBalanceHidden,
                                            onReveal = { viewModel.toggleBalanceVisibility() },
                                            onOpenBreakdown = { askPrice = false; showSafeToSpendSheet = true },
                                            onAfford = { askPrice = true; showSafeToSpendSheet = true },
                                            // The budget caps it at the hero's "left": show per day, not that figure twice.
                                            // A tighter budget than the hero's can set it too; then it's news.
                                            repeatsHero = heroBudget != null && state.primary.isCapped &&
                                                state.primary.currency == heroBudget.currency &&
                                                state.primary.amount.compareTo(
                                                    heroBudget.remaining.max(java.math.BigDecimal.ZERO)
                                                ) == 0,
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                // Without SMS access nothing gets tracked: ask right under the balance card,
                // above the fold, not at the bottom of the list behind the nav bar.
                if (!smsAccess.granted && !uiState.isLoading && uiState.recentItems.isEmpty()) {
                    item(key = "sms_access") {
                        SmsAccessCard(
                            access = smsAccess,
                            onRequest = { viewModel.scanSmsMessages() },
                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                        )
                    }
                } else if (trackingIssue != null && !uiState.isLoading) {
                    // Tracking was set up but something now blocks it (#1052).
                    item(key = "tracking_problem") {
                        TrackingProblemCard(
                            problem = trackingIssue,
                            onFix = {
                                if (trackingIssue == TrackingProblem.SMS_ACCESS) {
                                    smsAccess.request()
                                } else {
                                    onNavigateToBackgroundAccess()
                                }
                            },
                            onCheckup = onNavigateToSmsCheckup,
                            onDismiss = { viewModel.snoozeTrackingCard() },
                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                        )
                    }
                }

                // A running trip: one compact row under the balance card. Not a hideable section:
                // it only exists while a trip runs and ends with it, so there's nothing to tidy.
                runningTrip?.let { trip ->
                    item(key = "running_trip") {
                        HomeTripChip(
                            summary = trip,
                            onOpen = { onGroupClick(trip.group.id) },
                            onStop = { stopTripId = trip.group.id },
                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                        )
                    }
                }

                // Share / one-time Pro card: below the first section that actually shows
                // (Safe to spend by default), so the decision card stays first and the
                // prompt still sits high enough to be seen and dismissed.
                val promoSlot: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                    val payday = paydaySuggestion
                    val recurring = recurringSuggestions
                    // Review prompt. Offers the user something ("your month, summed up")
                    // rather than asking a favour, and only appears when the finished period
                    // actually has enough in it to be worth reading.
                    val prompt = reviewPrompt
                    val guess = weeklyGuess
                    val win = underBudgetWin
                    if (win != null) {
                        // Ahead of the review: this lasts a week at most, and one tap clears it.
                        item(key = "under_budget") {
                            MonthUnderBudgetCard(
                                win = win,
                                onDismiss = { viewModel.dismissUnderBudgetWin(win) },
                                onClick = onNavigateToBudgets,
                                modifier = Modifier.animateItem().padding(horizontal = Dimensions.Padding.content),
                            )
                        }
                    } else if (prompt != null) {
                        item {
                            ReviewPromptBanner(
                                prompt = prompt,
                                onOpen = {
                                    viewModel.markReviewPromptHandled()
                                    onNavigateToReview(prompt.kind)
                                },
                                onDismiss = { viewModel.markReviewPromptHandled() },
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                            )
                        }
                    } else if (payday != null) {
                        // One-time "start budgets on payday?" suggestion. Ahead of the Pro card:
                        // it's about the user's own money, not an upsell.
                        item {
                            PaydaySuggestionCard(
                                day = payday,
                                onAccept = { viewModel.acceptPaydaySuggestion(payday) },
                                onDismiss = { viewModel.dismissPaydaySuggestion() },
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                            )
                        }
                    } else if (recurring != null) {
                        // Untracked repeating payments: a compact entry to Subscriptions →
                        // Suggested, where each one is reviewed.
                        item {
                            RecurringSuggestionsCard(
                                merchantNames = recurring.map { it.merchantName },
                                onReview = onNavigateToSubscriptions,
                                onDismiss = { viewModel.dismissRecurringSuggestions(recurring) },
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                            )
                        }
                    } else if (showProHomeCard) {
                        // One-time Pro card (#945). Shares the share banner's slot and
                        // never stacks with it (the eligibility check also excludes it).
                        item {
                            ProHomeCard(
                                onSeePro = {
                                    viewModel.markProHomeCardHandled()
                                    showUpgradeSheet = true
                                },
                                onDismiss = { viewModel.markProHomeCardHandled() },
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                            )
                        }
                    } else if (guess != null && !uiState.isScanning && !AmountPrivacy.hidden) {
                        // Last week's guess comes back every week, so it waits behind the
                        // one-time cards above, and for a running import (the figure would
                        // move under it). Hidden amounts hide it.
                        item {
                            WeeklyGuessCard(
                                question = guess,
                                onOpen = viewModel::openWeeklyGuess,
                                onDismiss = viewModel::dismissWeeklyGuess,
                                onStop = viewModel::stopWeeklyGuess,
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                            )
                        }
                    }
                }

                // 2–6. User-orderable sections (#770). Hidden ones are absent from the
                // list entirely; the entrance stagger follows the *displayed* position so
                // it survives reordering. Each branch keeps its own data guard.
                val visibleSections = homeSectionLayout.filter { it.second }.map { it.first }
                // Mirrors each branch's own data guard below, so an empty section first in
                // line doesn't drag the promo up under the balance card.
                // A month that held and the year's review are news about the figure above, and rare:
                // straight under the balance card.
                val promoFirst = underBudgetWin != null || reviewPrompt?.kind == ReviewKind.YEAR
                if (promoFirst) promoSlot()
                val promoAfter = visibleSections.firstOrNull { section ->
                    when (section) {
                        HomeSection.SAFE_TO_SPEND -> false // ponytail: a line in the hero, not a row of its own
                        HomeSection.SHORTCUTS -> false // navigation, not content: the promo goes under real content
                        HomeSection.BUDGETS -> carouselBudgets != null
                        HomeSection.UNSORTED -> showUnsortedRow
                        HomeSection.INSIGHTS -> topInsights.isNotEmpty()
                        HomeSection.GOALS -> goals.isNotEmpty()
                        HomeSection.LOANS -> uiState.loanSummary != null
                        HomeSection.REIMBURSEMENTS -> pendingReimbursements.isNotEmpty()
                        HomeSection.GROUPS -> groupSummaries.isNotEmpty()
                        HomeSection.ACCOUNTS -> uiState.creditCards.isNotEmpty() || uiState.accountBalances.isNotEmpty()
                        HomeSection.SUBSCRIPTIONS -> uiState.upcomingSubscriptions.isNotEmpty()
                        HomeSection.MONEY_IN_MOTION -> false // ponytail: secondary card, never the promo's anchor
                        HomeSection.RECENT_TRANSACTIONS, HomeSection.ACTIVITY -> true
                    }
                }
                for ((index, section) in visibleSections.withIndex()) {
                    val delayMs = staggerDelayMs(index)
                    when (section) {
                        // Drawn as the hero's footer; its entry only shows or hides it.
                        HomeSection.SAFE_TO_SPEND -> Unit
                        HomeSection.SHORTCUTS -> {
                            if (shownShortcuts.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeShortcuts(
                                            shortcuts = shownShortcuts,
                                            unsortedCount = unsorted.size,
                                            onOpen = openShortcut,
                                            onEdit = {
                                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                                showEditWidgetsSheet = true
                                            },
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.BUDGETS -> {
                            // 2. Budget Carousel
                            carouselBudgets?.let { summary ->
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeBudgetsSection(
                                            summary = summary,
                                            excludeBudgetId = heroBudget?.budgetId,
                                            onNavigateToBudgets = onNavigateToBudgets,
                                            onBudgetClick = onBudgetClick
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.UNSORTED -> {
                            // This cycle's rows still in Others (#1049), walked in the recap's picker.
                            if (showUnsortedRow) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeUnsortedRow(
                                            count = unsorted.size,
                                            onSort = sortUnsorted,
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.INSIGHTS -> {
                            // What needs attention this cycle; absent until there's something to say.
                            if (topInsights.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeInsightsSection(
                                            insights = topInsights,
                                            homeCurrency = uiState.selectedCurrency,
                                            onNavigateToInsights = onNavigateToInsights
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.GOALS -> {
                            // 2.25. Goals (#914) — only when there's a non-archived goal.
                            if (goals.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeGoalsSection(
                                            goals = goals,
                                            onViewAll = onNavigateToGoals,
                                            onGoalClick = onGoalClick
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.LOANS -> {
                            // 2.5. Loans Summary — only when active loans exist
                            uiState.loanSummary?.let { summary ->
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeLoansSection(
                                            summary = summary,
                                            selectedCurrency = uiState.selectedCurrency,
                                            onNavigateToLoans = onNavigateToLoans,
                                            onLoanClick = onLoanClick
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.REIMBURSEMENTS -> {
                            // Money still to be paid back (#1725); absent when nothing is waiting.
                            if (pendingReimbursements.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeReimbursementsSection(
                                            pending = pendingReimbursements,
                                            onNavigateToReimbursements = onNavigateToReimbursements
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.GROUPS -> {
                            // 2.5. Groups section (#664) — a horizontal rail of the user's
                            // transaction groups, absent entirely when none exist so Home
                            // stays uncluttered for everyone else. Discovery was the ask:
                            // groups only surfaced via Settings or a group card that happened
                            // to have recent activity.
                            if (groupSummaries.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeGroupsSection(
                                            groupSummaries = groupSummaries,
                                            onNavigateToTransactionGroups = onNavigateToTransactionGroups,
                                            onGroupClick = onGroupClick
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.RECENT_TRANSACTIONS -> {
                            // 3. Recent: heading and rows in one item, so the heading sits
                            // close to what it labels.
                            item(key = section.name) {
                                StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)) {
                                        HomeSectionHeader(
                                            title = stringResource(R.string.home_section_recent),
                                            onSeeAll = onNavigateToTransactions,
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                        )
                                        when {
                                            uiState.isLoading -> Column(
                                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
                                            ) {
                                                repeat(5) {
                                                    TransactionItemSkeleton()
                                                }
                                            }
                                            // Other profiles have transactions: scanning won't fill this one.
                                            uiState.recentItems.isEmpty() && uiState.selectedProfileId != null && hasAnyTransactions -> PennyWiseEmptyState(
                                                icon = Icons.Default.Person,
                                                headline = stringResource(R.string.home_empty_profile_headline),
                                                description = stringResource(R.string.home_empty_profile_description),
                                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                            )
                                            // No button: the SMS access card at the top is the one place that asks.
                                            uiState.recentItems.isEmpty() && !smsAccess.granted -> PennyWiseEmptyState(
                                                icon = Icons.Default.Sync,
                                                headline = stringResource(R.string.home_empty_headline),
                                                description = stringResource(R.string.sms_access_empty_body),
                                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                            )
                                            uiState.recentItems.isEmpty() -> HomeRecentTransactionsEmptyState(
                                                onScanSms = { viewModel.scanSmsMessages() }
                                            )
                                            else -> HomeRecentTransactionsList(
                                                recentItems = uiState.recentItems,
                                                profileAccountKeys = profileAccountKeys,
                                                isUnifiedMode = uiState.isUnifiedMode,
                                                selectedCurrency = uiState.selectedCurrency,
                                                splitCounts = splitCounts,
                                                onTransactionClick = onTransactionClick,
                                                onGroupClick = onGroupClick
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HomeSection.ACCOUNTS -> {
                            // 4. Account Carousel
                            if (uiState.creditCards.isNotEmpty() || uiState.accountBalances.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeAccountsSection(
                                            accountBalances = uiState.accountBalances,
                                            creditCards = uiState.creditCards,
                                            onNavigateToManageAccounts = onNavigateToManageAccounts,
                                            onAccountClick = onAccountClick,
                                            showUnusedLimit = uiState.showUnusedCardLimit
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.SUBSCRIPTIONS -> {
                            // 5. Upcoming Subscriptions Alert
                            if (uiState.upcomingSubscriptions.isNotEmpty()) {
                                item(key = section.name) {
                                    StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                        HomeComingUpSection(
                                            upcomingSubscriptions = uiState.upcomingSubscriptions,
                                            onNavigateToSubscriptions = onNavigateToSubscriptions,
                                            onBillClick = onBillClick
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.MONEY_IN_MOTION -> {
                            // Credit / invested / transferred: money outside net cash flow.
                            // Reference detail, so a late, hideable section rather than a fixed
                            // card above the decision cards. Hides itself on dormant months.
                            val credit = if (uiState.countCreditCardAsExpense) BigDecimal.ZERO else uiState.currentMonthCreditCard
                            if (credit.signum() == 0 && uiState.currentMonthInvestment.signum() == 0 &&
                                uiState.currentMonthTransfer.signum() == 0
                            ) continue
                            item(key = section.name) {
                                StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                    Column(
                                        Modifier.padding(horizontal = Dimensions.Padding.content),
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        HomeSectionHeader(
                                            title = stringResource(R.string.cash_flow_title),
                                            onSeeAll = null,
                                        )
                                        CashFlowCard(
                                            currency = uiState.selectedCurrency,
                                            // When card spend counts as expense (#705) it's already in
                                            // "Spent this month", so drop it from this "outside cash flow"
                                            // card (a zero channel is filtered out) to avoid double-showing.
                                            creditCardSpend = credit,
                                            investments = uiState.currentMonthInvestment,
                                            transfers = uiState.currentMonthTransfer,
                                            isBalanceHidden = uiState.isBalanceHidden,
                                            // Its figures cover the whole cycle, future-dated rows too.
                                            onOpenRows = { type -> openFigureRows(TransactionTypeFilter.valueOf(type.name), currentCycleWindow.second) },
                                        )
                                    }
                                }
                            }
                        }
                        HomeSection.ACTIVITY -> {
                            // 6. Heatmap Widget
                            item(key = section.name) {
                                StaggeredEntrance(delayMs = delayMs, skip = hasAnimated) {
                                    HomeActivitySection(
                                        transactionHeatmap = uiState.transactionHeatmap,
                                        onOpenCalendar = onNavigateToCalendar
                                    )
                                }
                            }
                        }
                    }
                    if (section == promoAfter && !promoFirst) promoSlot()
                }
                // Nothing shown to anchor on: the promo still gets a slot.
                if (promoAfter == null && !promoFirst) promoSlot()
            }

            if (navDock != null) {
                // Add is Home's one main action, docked beside the floating nav bar.
                // SMS are read on their own; the status under the greeting reads them now.
                DockNavAction(
                    NavDockAction(
                        icon = Icons.Default.Add,
                        contentDescription = stringResource(R.string.home_fab_add),
                        onClick = onNavigateToAddScreen,
                    )
                )
            } else {
                // FABs - Direct access (no speed dial)
                HomeFabStack(
                    systemBarBottom = paddingValues.calculateBottomPadding(),
                    isScanning = uiState.isScanning,
                    showSyncHint = showSyncHint,
                    onNavigateToAddScreen = onNavigateToAddScreen,
                    onSync = { viewModel.scanSmsMessages() },
                    onRequestFullResync = { showFullResyncDialog = true },
                    onFabPositioned = scanHintTarget
                )
            }

            // Full Resync Confirmation Dialog
            if (showFullResyncDialog) {
                FullResyncDialog(
                    onDismiss = { showFullResyncDialog = false },
                    onScanAgain = { viewModel.scanSmsMessages(rescanAll = true) },
                    onRebuild = { viewModel.scanSmsMessages(forceResync = true) }
                )
            }

            // SMS Parsing Progress Dialog
            SmsParsingProgressDialog(
                isVisible = uiState.isScanning,
                workInfo = smsScanWorkInfo,
                onDismiss = { viewModel.cancelSmsScan() },
                onCancel = { viewModel.cancelSmsScan() }
            )
        }

        // Avatar menu bottom sheet
        if (showMenuSheet) {
            HomeMenuSheet(
                sheetState = sheetState,
                onDismiss = { showMenuSheet = false },
                onOpenInsights = onNavigateToInsights,
                onOpenReview = { onNavigateToReview(ReviewKind.MONTH) },
                onOpenShareCard = onNavigateToShareStudio,
                onOpenAchievements = onNavigateToAchievements,
                onEditHome = { showEditWidgetsSheet = true },
                onReadAgain = { showFullResyncDialog = true }
            )
        }
    }

    safeToSpend?.takeIf { showSafeToSpendSheet }?.let { state ->
        val goalNeeds by viewModel.goalNeeds.collectAsStateWithLifecycle()
        SafeToSpendSheet(
            state = state,
            goalNeeds = goalNeeds,
            askPrice = askPrice,
            isBalanceHidden = uiState.isBalanceHidden,
            onReveal = viewModel::toggleBalanceVisibility,
            onSetIncluded = viewModel::setSafeToSpendAccountIncluded,
            onOpenCard = { card ->
                showSafeToSpendSheet = false
                onAccountClick(card.bankName, card.accountLast4)
            },
            onDismiss = { showSafeToSpendSheet = false }
        )
    }

    // Hiding amounts closes the guess: its gap and grading would still give the figure away.
    LaunchedEffect(AmountPrivacy.hidden) { if (AmountPrivacy.hidden) viewModel.closeWeeklyGuess() }
    guessSheet?.takeUnless { AmountPrivacy.hidden }?.let { sheet ->
        WeeklyGuessSheet(
            sheet = sheet,
            onLockIn = viewModel::lockInWeeklyGuess,
            onSeeWeek = {
                viewModel.closeWeeklyGuess()
                onNavigateToWeekReview(sheet.question.weekStart)
            },
            onCelebrated = viewModel::onWeeklyGuessCelebrated,
            onDismiss = viewModel::closeWeeklyGuess,
        )
    }

    // Stopping ends the trip now and can't be undone, so it asks first. A trip that ended by time
    // behind the dialog has no chip any more and the dialog goes with it.
    groupSummaries.firstOrNull { it.group.id == stopTripId && it.group.id == runningTrip?.group?.id }?.let { trip ->
        AlertDialog(
            onDismissRequest = { stopTripId = null },
            title = { Text(stringResource(R.string.trip_stop_confirm_title, trip.group.name)) },
            text = { Text(stringResource(R.string.trip_stop_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.stopTrip(trip.group.id); stopTripId = null },
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.trip_stop)) }
            },
            dismissButton = {
                TextButton(onClick = { stopTripId = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_cancel))
                }
            }
        )
    }

    // Restart would drop what's in these (a licence key being typed, a guess, a scan).
    val overlayOpen = showUpgradeSheet || showMenuSheet || showEditWidgetsSheet || showFullResyncDialog ||
        showSafeToSpendSheet || guessSheet != null || stopTripId != null || uiState.isScanning
    DisposableEffect(overlayOpen) {
        onOverlayChange(overlayOpen)
        onDispose { onOverlayChange(false) }
    }

    // Edit home screen sheet (#770). Every change persists immediately — no Save.
    if (showEditWidgetsSheet) {
        EditHomeSectionsSheet(
            homeSectionLayout = homeSectionLayout,
            onDismiss = { showEditWidgetsSheet = false },
            onMoveSection = viewModel::moveHomeSection,
            onReorderSections = viewModel::reorderHomeSections,
            onSetSectionVisible = viewModel::setHomeSectionVisible,
            shortcuts = homeShortcuts,
            onToggleShortcut = viewModel::toggleHomeShortcut
        )
    }

    // Pro upgrade sheet, from the one-time Pro card; the same composable Settings uses.
    if (showUpgradeSheet) {
        com.pennywiseai.tracker.presentation.paywall.UpgradeSheet(
            onDismiss = { showUpgradeSheet = false },
        )
    }
}
