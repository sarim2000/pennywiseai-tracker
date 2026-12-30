package com.pennywiseai.tracker.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.model.ChatLink
import com.pennywiseai.tracker.data.model.PlanLink
import com.pennywiseai.tracker.data.preferences.NavBarStyle
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.accounts.AddAccountScreen
import com.pennywiseai.tracker.presentation.accounts.ManageAccountsScreen
import com.pennywiseai.tracker.presentation.accounts.ManageAccountsViewModel
import com.pennywiseai.tracker.presentation.add.QuickAddDraft
import com.pennywiseai.tracker.presentation.add.QuickAddSheet
import com.pennywiseai.tracker.presentation.add.QuickAddViewModel
import com.pennywiseai.tracker.presentation.budgetgroups.BudgetCategoryRows
import com.pennywiseai.tracker.presentation.chat.ChatTabViewModel
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.home.HomeFigureRows
import com.pennywiseai.tracker.presentation.home.HomeScreen
import com.pennywiseai.tracker.presentation.plan.PlanChallengesScreen
import com.pennywiseai.tracker.presentation.plan.PlanGoalsScreen
import com.pennywiseai.tracker.presentation.plan.PlanTabHost
import com.pennywiseai.tracker.presentation.settings.AppearanceScreen
import com.pennywiseai.tracker.presentation.settings.ConscienceScreen
import com.pennywiseai.tracker.presentation.settings.FAQScreen
import com.pennywiseai.tracker.presentation.settings.MascotPlaygroundScreen
import com.pennywiseai.tracker.presentation.settings.SettingsScreen
import com.pennywiseai.tracker.presentation.settings.SettingsSectionScreen
import com.pennywiseai.tracker.presentation.statement.ImportStatementScreen
import com.pennywiseai.tracker.presentation.statement.ImportStatementViewModel
import com.pennywiseai.tracker.presentation.subscriptions.SubscriptionsScreen
import com.pennywiseai.tracker.presentation.transactions.TransactionsScreen
import com.pennywiseai.tracker.ui.animations.pwPop
import com.pennywiseai.tracker.ui.animations.pwPredictivePop
import com.pennywiseai.tracker.ui.animations.pwPush
import com.pennywiseai.tracker.ui.components.LocalHideNavBar
import com.pennywiseai.tracker.ui.components.LocalNavDock
import com.pennywiseai.tracker.ui.components.LocalTabProfile
import com.pennywiseai.tracker.ui.components.LocalTabReselect
import com.pennywiseai.tracker.ui.components.NavDockState
import com.pennywiseai.tracker.ui.components.SpotlightTutorial
import com.pennywiseai.tracker.ui.components.TabProfile
import com.pennywiseai.tracker.ui.components.WhatsNewDialog
import com.pennywiseai.tracker.ui.components.mascot.rememberChatTabReaction
import com.pennywiseai.tracker.ui.viewmodel.MainViewModel
import com.pennywiseai.tracker.ui.viewmodel.SpotlightViewModel
import com.pennywiseai.tracker.ui.viewmodel.ThemeViewModel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.MutableSharedFlow

/** The tab a key's screen belongs to in the bar, if it's a tab's own screen. */
private fun tabOf(key: NavKey?): BottomNavItem? = when (key) {
    Home -> BottomNavItem.Home
    is Transactions -> BottomNavItem.Transactions
    is Plan -> BottomNavItem.Plan
    Analytics -> BottomNavItem.Analytics
    Chat -> BottomNavItem.Chat
    else -> null
}

/** A tab's plain first screen. */
private fun rootOf(tab: BottomNavItem): NavKey = when (tab) {
    BottomNavItem.Home -> Home
    BottomNavItem.Transactions -> Transactions()
    BottomNavItem.Plan -> Plan()
    BottomNavItem.Analytics -> Analytics
    BottomNavItem.Chat -> Chat
}

/** The list behind a chat figure: its days, its category, its profile, and only its currency. */
internal fun transactionsFor(link: ChatLink) = Transactions(
    category = link.category,
    period = TimePeriod.CUSTOM.name,
    currency = link.currency,
    startDate = link.start.toEpochDay(),
    endDate = link.end.toEpochDay(),
    currencyOnly = true,
    profilePinned = true,
    profileId = link.profileId,
)

/** The list behind a Home figure: its type, its days, its profile, and its currency. */
internal fun transactionsFor(rows: HomeFigureRows) = Transactions(
    type = rows.type.takeIf { it != TransactionTypeFilter.ALL }?.name,
    period = TimePeriod.CUSTOM.name,
    currency = rows.currency,
    startDate = rows.start.toEpochDay(),
    endDate = rows.end.toEpochDay(),
    currencyOnly = rows.currencyOnly,
    profilePinned = true,
    profileId = rows.profileId,
)

/** The list behind a budget's category line: its category, its days, its currency, every profile or the accounts it's limited to. */
internal fun transactionsFor(rows: BudgetCategoryRows) = TransactionsWithFilter(
    category = rows.category,
    period = TimePeriod.CUSTOM.name,
    currency = rows.currency,
    startDate = rows.start.toEpochDay(),
    endDate = rows.end.toEpochDay(),
    currencyOnly = rows.currencyOnly,
    allProfiles = true,
    withoutCategories = rows.without,
    budgetScope = rows.scope,
)

/** The full Add form, carrying what the quick sheet held so nothing is typed twice. */
private fun QuickAddDraft.toRoute(form: AddForm = AddForm.TRANSACTION) = AddTransaction(
    amount = amount.ifEmpty { null },
    merchant = merchant.trim().ifEmpty { null },
    category = category,
    bankName = account?.bankName,
    accountLast4 = account?.accountLast4,
    toBankName = toAccount?.bankName,
    toAccountLast4 = toAccount?.accountLast4,
    currency = currency,
    type = type.name,
    dateTime = dateTime?.toString(),
    form = form,
)

/** Pops this stack back to its first screen, which becomes [root]. */
private fun NavBackStack<NavKey>.resetTo(root: NavKey) {
    subList(1, size).clear()
    set(0, root)
}

/**
 * A tab switch crossfades; a push or pop inside one tab slides like the root host
 * ([pwPush] / [pwPop], [pwPredictivePop] under a back swipe). A scene belongs to the tab whose stack it tops: after a switch
 * both the old and new screens still top their stacks, while an in-tab push or pop
 * leaves the old screen buried or removed.
 */
private fun AnimatedContentTransitionScope<Scene<NavKey>>.tabTransition(
    tabTops: Map<BottomNavItem, Any?>,
    motion: MotionScheme,
    pop: Boolean,
    predictive: Boolean = false,
): ContentTransform {
    fun tabTopping(scene: Scene<NavKey>): BottomNavItem? {
        val key = scene.entries.lastOrNull()?.contentKey ?: return null
        return tabTops.entries.firstOrNull { it.value == key }?.key
    }
    val from = tabTopping(initialState)
    val to = tabTopping(targetState)
    return when {
        from != null && to != null && from != to ->
            fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
        predictive -> pwPredictivePop()
        pop -> pwPop(motion)
        else -> pwPush(motion)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    rootBackStack: NavBackStack<NavKey>? = null,
    themeViewModel: ThemeViewModel? = null,
    spotlightViewModel: SpotlightViewModel? = null,
    mainViewModel: MainViewModel? = null,
    widgetTab: NavKey? = null,
    onWidgetTabHandled: () -> Unit = {},
    onHomeOnTopChange: (Boolean) -> Unit = {},
) {
    val themeViewModel = themeViewModel ?: hiltViewModel()
    val spotlightViewModel = spotlightViewModel ?: hiltViewModel()
    val mainViewModel = mainViewModel ?: hiltViewModel()
    val chatTabViewModel: ChatTabViewModel = hiltViewModel()
    // Root-level screens (details, editors) open above the tabs.
    val openRoot: (NavKey) -> Unit = { rootBackStack?.navigate(it) }

    // One back stack per bottom tab, each keeping its own screens and state while
    // another tab shows. Home's stays underneath the others, so Back from another
    // tab's first screen lands on Home.
    val tabStacks = mapOf(
        BottomNavItem.Home to rememberNavBackStack(Home),
        BottomNavItem.Transactions to rememberNavBackStack(Transactions()),
        BottomNavItem.Plan to rememberNavBackStack(Plan()),
        BottomNavItem.Analytics to rememberNavBackStack(Analytics),
        BottomNavItem.Chat to rememberNavBackStack(Chat),
    )
    var currentTabRoute by rememberSaveable { mutableStateOf(BottomNavItem.Home.route) }
    // The tab a link (e.g. Ask's "see your bills") jumped to Plan from: Back from Plan's
    // first screen returns there instead of Home. Cleared by any other tab switch.
    var planReturnRoute by rememberSaveable { mutableStateOf<String?>(null) }
    fun shownTab() = BottomNavItem.all.firstOrNull { it.route == currentTabRoute } ?: BottomNavItem.Home
    val currentTab = shownTab()
    val stack = tabStacks.getValue(currentTab)
    val topKey = stack.last()
    // The bar shows on a tab-level screen and always highlights the tab on screen,
    // even when that tab drilled into another tab's screen (Analytics → Transactions).
    val baseRoute = if (tabOf(topKey) != null) currentTab.route else ""
    val spotlightState by spotlightViewModel.spotlightState.collectAsStateWithLifecycle()
    val themeState by themeViewModel.themeUiState.collectAsStateWithLifecycle()

    // Each tab's screens act on that tab's own stack (entries are built once,
    // so they mustn't capture which tab is current).
    fun back(tab: BottomNavItem) {
        val tabStack = tabStacks.getValue(tab)
        when {
            tabStack.size > 1 -> tabStack.removeAt(tabStack.lastIndex)
            // Back from a tab's first screen goes Home (or back to the tab a Plan link
            // came from); the tab starts over plain.
            tab != BottomNavItem.Home -> {
                val returnRoute = planReturnRoute.takeIf { tab == BottomNavItem.Plan && it !in themeState.hiddenNavTabs }
                planReturnRoute = null
                currentTabRoute = returnRoute ?: BottomNavItem.Home.route
                tabStack.resetTo(rootOf(tab))
            }
        }
    }

    // A screen's own back arrow: only while it's still on top (double taps).
    fun backFrom(tab: BottomNavItem, key: NavKey) {
        if (tabStacks.getValue(tab).lastOrNull() == key) back(tab)
    }

    // A tab's own screen opened from Home ("See all", a type filter) switches to
    // that tab, fresh with those filters; anything else opens in the same tab.
    fun open(tab: BottomNavItem, key: NavKey) {
        val target = tabOf(key)
        if (tab == BottomNavItem.Home && target != null && target != BottomNavItem.Home) {
            val fresh = if (key is Transactions) key.copy(openId = System.nanoTime()) else key
            tabStacks.getValue(target).resetTo(fresh)
            currentTabRoute = target.route
        } else if (target != null && target != tab && key == rootOf(target)) {
            // A plain tab root from another tab (e.g. Chat from Analytics): switch to it, don't duplicate it.
            currentTabRoute = target.route
        } else {
            tabStacks.getValue(tab).navigate(key)
        }
    }

    // What a Settings row opens lives either in this tab's graph or above the tabs.
    fun openFromSettings(tab: BottomNavItem, key: NavKey) = when (key) {
        is Rules, Loans, Reimbursements, RecurringTransactions, ExchangeRates, TransactionGroups, Webhooks, AiAccess, BackgroundAccess, SmsCheckup, LearnedCategories, Profiles,
        is BudgetGroups -> openRoot(key)
        else -> open(tab, key)
    }

    fun selectTab(tab: BottomNavItem) {
        currentTabRoute = tab.route
        planReturnRoute = null
    }

    // Budgets, bills and goals live in the Plan tab; opened from elsewhere it shows
    // fresh on that section. A hidden Plan tab falls back to the standalone screens.
    // Challenges have no standalone screen, so they open the hidden tab itself, as
    // Home's "See all" opens a hidden Transactions tab.
    // [focusId] is the one budget or bill a Home row was tapped on.
    fun openPlan(from: BottomNavItem, section: PlanSection, focusId: Long? = null) {
        if (BottomNavItem.Plan.route in themeState.hiddenNavTabs && section != PlanSection.CHALLENGES) {
            when (section) {
                PlanSection.BILLS -> open(from, Subscriptions(focusBillId = focusId))
                else -> openRoot(BudgetGroups(focusBudgetId = focusId))
            }
            return
        }
        tabStacks.getValue(BottomNavItem.Plan).resetTo(Plan(section, request = System.nanoTime(), focusId = focusId))
        selectTab(BottomNavItem.Plan)
        planReturnRoute = from.route.takeIf { from != BottomNavItem.Home && from != BottomNavItem.Plan }
    }

    LaunchedEffect(widgetTab, themeState.isLoading) {
        if (themeState.isLoading) return@LaunchedEffect
        widgetTab?.let {
            if (it is Plan) {
                openPlan(currentTab, it.section)
            } else {
                // As it was left: a form open in Home's tab (Add account) keeps its draft.
                selectTab(BottomNavItem.Home)
            }
            onWidgetTabHandled()
        }
    }

    // An explicit "ask the owl" opens Ask itself, not whatever the Chat tab was left on
    // (a tab tap still restores that). Does nothing while the Ask tab is hidden.
    fun openAsk() {
        if (BottomNavItem.Chat.route in themeState.hiddenNavTabs) return
        tabStacks.getValue(BottomNavItem.Chat).resetTo(Chat)
        selectTab(BottomNavItem.Chat)
    }

    val tabReselect = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }

    // Tab bar tap: show that tab as it was left; reselecting the tab on screen
    // pops it back to its first screen (as navigation-compose's popUpTo did), and on that
    // screen goes to the top of its list. Plan keeps the section it's on.
    // Reads the tab from state at tap time: Compose memoizes `::onTabClick`, so a
    // captured `currentTab` would be stale (reselect never popped).
    fun onTabClick(tab: BottomNavItem) {
        val tabStack = tabStacks.getValue(tab)
        val top = tabStack.singleOrNull()
        when {
            tab.route != currentTabRoute -> selectTab(tab)
            // A chat reads from its end: its top isn't somewhere to go back to.
            top == Chat -> Unit
            top == rootOf(tab) || top is Plan -> tabReselect.tryEmit(Unit)
            else -> tabStack.resetTo(rootOf(tab))
        }
    }

    // What's New dialog state
    val whatsNewVersion by mainViewModel.whatsNewVersion.collectAsStateWithLifecycle()

    // Haze state for blur effects
    val hazeState = remember { HazeState() }

    // The floating bar docks the current tab's primary action beside it. Offered
    // while prefs load too, so Home doesn't flash its own FABs before the bar
    // style is known.
    val navDock = remember { NavDockState() }
    val dockForTabs = navDock.takeIf {
        themeState.isLoading || themeState.navBarStyle == NavBarStyle.FLOATING
    }
    // Set by a tab drawing its own bottom toolbar (Transactions' bulk select).
    val hideNavBar = remember { mutableStateOf(false) }

    // Hiding the tab you're on (or the one under Settings) sends you Home, once,
    // on the next tab you land on. Other ways into a hidden tab's screen (e.g.
    // Home cards) keep working afterwards. Saveable so a rotation between
    // hiding and going back doesn't drop the redirect. (#912)
    val hiddenTabs = themeState.hiddenNavTabs
    var lastHiddenTabs by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var fallBackPending by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(themeState.isLoading, hiddenTabs) {
        if (themeState.isLoading) return@LaunchedEffect
        if (lastHiddenTabs?.containsAll(hiddenTabs) == false) fallBackPending = true
        lastHiddenTabs = ArrayList(hiddenTabs)
    }
    LaunchedEffect(fallBackPending, baseRoute) {
        if (!fallBackPending || BottomNavItem.all.none { it.route == baseRoute }) return@LaunchedEffect
        fallBackPending = false
        BottomNavItem.fallbackFor(baseRoute, hiddenTabs)?.let {
            val left = currentTab
            selectTab(BottomNavItem.Home)
            if (left != BottomNavItem.Home) tabStacks.getValue(left).resetTo(rootOf(left))
        }
    }

    // A question said to the quick add mic: once the app is unlocked and back on Home
    // (PennyWiseApp), Chat shows, once; Chat puts the question in its box when the box is there.
    val openChat by mainViewModel.openChat.collectAsStateWithLifecycle()
    LaunchedEffect(openChat, themeState.isLoading) {
        if (!openChat || themeState.isLoading) return@LaunchedEffect
        mainViewModel.chatOpened()
        openAsk()
    }

    // The "+" (Home, Transactions): a quick sheet over the tabs. Its fuller paths open the
    // Add screen above them; Bills' "+" opens that screen's Subscription form directly.
    var quickAdd by rememberSaveable { mutableStateOf(false) }
    val quickAddViewModel: QuickAddViewModel = hiltViewModel()
    val openQuickAdd = { quickAdd = true }

    // Home's own first screen with nothing over it: no other tab, editor, sheet or dialog
    // that a restart for an app update would lose.
    var homeOverlay by remember { mutableStateOf(false) }
    val homeOnTop = currentTab == BottomNavItem.Home && stack.size == 1 && !quickAdd && !homeOverlay
    DisposableEffect(homeOnTop) {
        onHomeOnTopChange(homeOnTop)
        onDispose { onHomeOnTopChange(false) }
    }

    // Set by Ask's "Can I afford it?", taken by Home once it's on screen.
    var affordRequested by remember { mutableStateOf(false) }
    // Still waiting when they leave Home: dropped, or the sheet would open unasked later.
    LaunchedEffect(currentTabRoute) { if (currentTabRoute != BottomNavItem.Home.route) affordRequested = false }
    // Home's scan, for the Spotlight tutorial drawn over the bar (set by Home's entry).
    var scanSms by remember { mutableStateOf<(() -> Unit)?>(null) }

    // A tab's own first screen ends its header in the avatar, which opens Settings in that tab.
    val profile by mainViewModel.profile.collectAsStateWithLifecycle()
    val isPro by mainViewModel.isProEntitled.collectAsStateWithLifecycle()

    @Composable
    fun TabRoot(tab: BottomNavItem, show: Boolean = true, content: @Composable () -> Unit) {
        val tabProfile = profile?.takeIf { show }?.let { look ->
            TabProfile(look.name, look.imageUri, look.backgroundColor, isPro) { open(tab, Settings) }
        }
        CompositionLocalProvider(LocalTabProfile provides tabProfile, content = content)
    }

    // Entries read state through State objects (themeState), not captured values:
    // an entry's content is built once per back stack change.
    fun tabEntries(tab: BottomNavItem): (NavKey) -> NavEntry<NavKey> = withRouteArgs(entryProvider {
        entry<Home> { key ->
            val homeViewModel: com.pennywiseai.tracker.presentation.home.HomeViewModel = hiltViewModel()
            DisposableEffect(homeViewModel) {
                scanSms = homeViewModel::scanSmsMessages
                onDispose { scanSms = null }
            }
            HomeScreen(
                viewModel = homeViewModel,
                onOverlayChange = { homeOverlay = it },
                affordRequested = affordRequested,
                onAffordHandled = { affordRequested = false },
                onAccountClick = { bankName, accountLast4 ->
                    openRoot(AccountDetail(bankName = bankName, accountLast4 = accountLast4))
                },
                blurEffects = themeState.blurEffectsEnabled,
                onNavigateToSettings = {
                    open(tab, Settings)
                },
                onNavigateToTransactions = {
                    open(tab, Transactions())
                },
                onNavigateToReview = { kind ->
                    openRoot(com.pennywiseai.tracker.navigation.Review(kind.name))
                },
                onNavigateToWeekReview = { weekStart ->
                    openRoot(com.pennywiseai.tracker.navigation.Review(com.pennywiseai.tracker.domain.review.ReviewKind.WEEK.name, weekStart.toString()))
                },
                onNavigateToInsights = {
                    openRoot(Insights)
                },
                onNavigateToNetWorth = { currency ->
                    openRoot(NetWorth(currency))
                },
                onNavigateToShareStudio = {
                    openRoot(ShareStudio())
                },
                onNavigateToAchievements = {
                    openRoot(Achievements)
                },
                onNavigateToSubscriptions = {
                    openPlan(tab, PlanSection.BILLS)
                },
                onNavigateToBudgets = {
                    openPlan(tab, PlanSection.BUDGETS)
                },
                onBudgetClick = { budgetId ->
                    openPlan(tab, PlanSection.BUDGETS, budgetId)
                },
                onBillClick = { billId ->
                    openPlan(tab, PlanSection.BILLS, billId)
                },
                onNavigateToGoals = {
                    openPlan(tab, PlanSection.GOALS)
                },
                onNavigateToLoans = {
                    openRoot(Loans)
                },
                onNavigateToReimbursements = {
                    openRoot(Reimbursements)
                },
                onLoanClick = { loanId ->
                    openRoot(LoanDetail(loanId))
                },
                onNavigateToProfiles = {
                    openRoot(Profiles)
                },
                onNavigateToManageAccounts = {
                    open(tab, ManageAccounts)
                },
                onNavigateToBackgroundAccess = {
                    openRoot(BackgroundAccess)
                },
                onNavigateToSmsCheckup = {
                    openRoot(SmsCheckup)
                },
                onNavigateToSearch = {
                    open(tab, Transactions(focusSearch = true))
                },
                onNavigateToCalendar = {
                    openRoot(SpendCalendar)
                },
                onNavigateToRecurring = {
                    openRoot(RecurringTransactions)
                },
                onNavigateToAddScreen = openQuickAdd,
                onTransactionClick = { transactionId ->
                    openRoot(TransactionDetail(transactionId))
                },
                onNavigateToTransactionGroups = {
                    openRoot(TransactionGroups)
                },
                onGroupClick = { groupId ->
                    openRoot(TransactionGroupDetail(groupId))
                },
                onGoalClick = { goalId ->
                    openRoot(GoalDetail(goalId))
                },
                onOpenFigureRows = { rows ->
                    open(tab, transactionsFor(rows))
                },
                onFabPositioned = { position ->
                    spotlightViewModel.updateFabPosition(position)
                }
            )
        }

        entry<Transactions> { key ->
            // A filtered drill-down keeps its back arrow instead.
            TabRoot(tab, show = key == Transactions()) {
                TransactionsScreen(
                    modifier = Modifier.imePadding(),
                    initialCategory = key.category,
                    initialMerchant = key.merchant,
                    initialPeriod = key.period,
                    initialCurrency = key.currency,
                    initialCustomStartEpochDay = key.startDate,
                    initialCustomEndEpochDay = key.endDate,
                    initialAccount = key.account,
                    initialLeftOutAccounts = key.leftOutAccounts,
                    initialTag = key.tag,
                    initialAlsoTag = key.alsoTag,
                    currencyOnly = key.currencyOnly,
                    unifiedCurrencyPinned = key.unifiedCurrencyPinned,
                    profilePinned = key.profilePinned,
                    initialProfileId = key.profileId,
                    categoryPinned = key.categoryPinned,
                    excludedCategories = key.excludedCategories,
                    focusSearch = key.focusSearch,
                    initialTransactionType = key.type,
                    // No back arrow for a plain tab tap; show it for a filtered
                    // drill-down (Home category/search) so the user can return. (#635)
                    showBackButton = key != Transactions(),
                    // The bottom nav is overlaid on this route — always reserve clearance.
                    reserveBottomBarSpace = true,
                    onNavigateBack = {
                        backFrom(tab, key)
                    },
                    onTransactionClick = { transactionId ->
                        openRoot(TransactionDetail(transactionId))
                    },
                    onAddTransactionClick = openQuickAdd
                )
            }
        }

        entry<Subscriptions> { key ->
            SubscriptionsScreen(
                focusBillId = key.focusBillId,
                // Pushed over a tab (the Plan tab hidden), so it needs its own way back.
                showBack = true,
                onNavigateBack = {
                    backFrom(tab, key)
                },
                onAddSubscriptionClick = {
                    openRoot(AddTransaction(form = AddForm.SUBSCRIPTION))
                },
                onOpenTransaction = { openRoot(TransactionDetail(it)) },
            )
        }

        entry<Plan> { key ->
            // The switch is screen state, not navigation: flipping sections doesn't stack up Back.
            var section by rememberSaveable(key) { mutableStateOf(key.section) }
            // The tapped Home row is for the section Plan opened on; switching sections drops it,
            // so coming back doesn't jump to it again.
            var focusId by rememberSaveable(key) { mutableStateOf(key.focusId) }
            val fade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            // The section fading out docks into a dock nobody draws, so its Add can't
            // fire once another section is picked (even one with no docked action).
            val dock = LocalNavDock.current
            val offstageDock = remember { NavDockState() }
            // Each section keeps its saveable state (scroll, filled meters) while another shows.
            val sectionState = rememberSaveableStateHolder()
            TabRoot(tab) {
                AnimatedContent(
                    targetState = section,
                    transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
                    label = "planSection",
                ) { shown ->
                    val host = PlanTabHost(shown) {
                        section = it
                        focusId = null
                    }
                    val focus = focusId.takeIf { shown == key.section }
                    val shownDock = if (dock != null && shown != section) offstageDock else dock
                    CompositionLocalProvider(LocalNavDock provides shownDock) {
                        sectionState.SaveableStateProvider(shown.name) {
                            when (shown) {
                                PlanSection.BUDGETS -> com.pennywiseai.tracker.presentation.budgetgroups.BudgetGroupsScreen(
                                    planTab = host,
                                    focusBudgetId = focus,
                                    onNavigateToGroupEdit = { openRoot(BudgetGroupEdit(it)) },
                                    onNavigateToHistory = { groupId, year, month -> openRoot(BudgetHistory(groupId, year, month)) },
                                    onNavigateToExchangeRates = { openRoot(ExchangeRates) },
                                    onNavigateToCategory = { rows -> openRoot(transactionsFor(rows)) },
                                    onNavigateToGoal = { openRoot(GoalDetail(it)) },
                                    onNavigateToGoalEdit = { openRoot(GoalEdit(it)) },
                                )
                                PlanSection.BILLS -> SubscriptionsScreen(
                                    planTab = host,
                                    focusBillId = focus,
                                    onAddSubscriptionClick = { openRoot(AddTransaction(form = AddForm.SUBSCRIPTION)) },
                                    onOpenTransaction = { openRoot(TransactionDetail(it)) },
                                )
                                PlanSection.GOALS -> PlanGoalsScreen(
                                    host = host,
                                    onOpenGoal = { openRoot(GoalDetail(it)) },
                                    onCreateGoal = { openRoot(GoalEdit(-1L)) },
                                )
                                PlanSection.CHALLENGES -> PlanChallengesScreen(
                                    host = host,
                                    onOpenTransaction = { openRoot(TransactionDetail(it)) },
                                    onOpenBackgroundAccess = { openRoot(BackgroundAccess) },
                                )
                            }
                        }
                    }
                }
            }
        }

        entry<Analytics> { key ->
            TabRoot(tab) {
                com.pennywiseai.tracker.presentation.analytics.AnalyticsScreen(
                    onNavigateToChat = { openAsk() },
                    onNavigateToTransactions = { drill ->
                        open(
                            tab,
                            Transactions(
                                category = drill.category,
                                merchant = drill.merchant,
                                period = drill.period,
                                currency = drill.currency,
                                startDate = drill.startDateEpochDay,
                                endDate = drill.endDateEpochDay,
                                account = drill.account,
                                leftOutAccounts = drill.leftOutAccounts,
                                tag = drill.tag,
                                alsoTag = drill.alsoTag,
                                type = drill.type,
                                // Exactly the figure tapped: its currency, profile and category,
                                // even on a day or in a currency with no rows in them.
                                currencyOnly = drill.currencyOnly,
                                unifiedCurrencyPinned = drill.unifiedCurrencyPinned,
                                profilePinned = true,
                                profileId = drill.profileId,
                                categoryPinned = true,
                                excludedCategories = drill.excludedCategories
                            )
                        )
                    },
                    onNavigateToHome = {
                        selectTab(BottomNavItem.Home)
                    },
                    onNavigateToCalendar = {
                        openRoot(SpendCalendar)
                    },
                    onNavigateToInsights = { openRoot(Insights) },
                    askAvailable = BottomNavItem.Chat.route !in themeState.hiddenNavTabs
                )
            }
        }

        entry<Chat> { key ->
            TabRoot(tab) {
                // Hidden AI tab: don't start the chat (and its model) for
                // the frame before the fallback to Home lands.
                if (BottomNavItem.Chat.route !in themeState.hiddenNavTabs) {
                    com.pennywiseai.tracker.presentation.chat.ChatScreen(
                        modifier = Modifier.imePadding(),
                        onNavigateToSettings = {
                            open(tab, SettingsPage(SettingsSection.AI))
                        },
                        onAfford = {
                            tabStacks.getValue(BottomNavItem.Home).resetTo(rootOf(BottomNavItem.Home))
                            selectTab(BottomNavItem.Home)
                            affordRequested = true
                        },
                        onOpenLink = { link ->
                            when (link) {
                                is ChatLink -> open(tab, transactionsFor(link))
                                is PlanLink -> when (link.plan) {
                                    PlanLink.Plan.BUDGETS -> openPlan(tab, PlanSection.BUDGETS)
                                    PlanLink.Plan.BILLS -> openPlan(tab, PlanSection.BILLS)
                                }
                            }
                        }
                    )
                }
            }
        }

        entry<Settings> { key ->
            SettingsScreen(
                onNavigateBack = { backFrom(tab, key) },
                onNavigate = { openFromSettings(tab, it) }
            )
        }

        entry<SettingsPage> { key ->
            SettingsSectionScreen(
                section = key.section,
                onNavigateBack = { backFrom(tab, key) },
                onNavigate = { openFromSettings(tab, it) }
            )
        }

        entry<Conscience> { key ->
            ConscienceScreen(onNavigateBack = { backFrom(tab, key) })
        }

        entry<MascotPlayground> { key ->
            MascotPlaygroundScreen(onNavigateBack = { backFrom(tab, key) })
        }

        entry<Appearance> { key ->
            AppearanceScreen(
                onNavigateBack = {
                    backFrom(tab, key)
                },
                themeViewModel = themeViewModel
            )
        }

        entry<Categories> { key ->
            com.pennywiseai.tracker.presentation.categories.CategoriesScreen(
                onNavigateBack = {
                    backFrom(tab, key)
                }
            )
        }

        entry<UnrecognizedSms> { key ->
            com.pennywiseai.tracker.presentation.unrecognized.UnrecognizedSmsScreen(
                onNavigateBack = {
                    backFrom(tab, key)
                },
                onAddSuggestion = { draft ->
                    openRoot(draft)
                }
            )
        }

        entry<Faq> { key ->
            FAQScreen(
                onNavigateBack = {
                    backFrom(tab, key)
                }
            )
        }

        entry<ManageAccounts> { key ->
            val viewModel: ManageAccountsViewModel = hiltViewModel()
            ManageAccountsScreen(
                viewModel = viewModel,
                onNavigateBack = {
                    backFrom(tab, key)
                },
                onNavigateToAddAccount = {
                    open(tab, AddAccount)
                },
                onNavigateToBalanceHistory = { bankName, accountLast4 ->
                    open(tab, BalanceHistory(bankName, accountLast4))
                },
                onNavigateToNetWorth = {
                    openRoot(NetWorth())
                },
                onNavigateToMissingAccounts = { openRoot(missingAccountTransactions) }
            )
        }

        entry<BalanceHistory> { key ->
            com.pennywiseai.tracker.presentation.accounts.BalanceHistoryScreen(
                onNavigateBack = {
                    backFrom(tab, key)
                }
            )
        }

        entry<ImportStatement> { key ->
            val viewModel: ImportStatementViewModel = hiltViewModel()
            ImportStatementScreen(
                viewModel = viewModel,
                onNavigateBack = {
                    backFrom(tab, key)
                }
            )
        }

        entry<AddAccount> { key ->
            val viewModel: ManageAccountsViewModel = hiltViewModel()
            AddAccountScreen(
                viewModel = viewModel,
                onNavigateBack = {
                    backFrom(tab, key)
                }
            )
        }
    }).letTouchesThroughOnceClosed { it in tabStacks.getValue(tab) && (tab == BottomNavItem.Home || tab == shownTab()) }
    val decoratedTabs = BottomNavItem.all.associateWith { tab ->
        key(tab.route) {
            rememberDecoratedNavEntries(tabStacks.getValue(tab), rememberEntryDecorators(), tabEntries(tab))
        }
    }
    val motion = MaterialTheme.motionScheme
    val tabTops = decoratedTabs.mapValues { it.value.lastOrNull()?.contentKey }
    val shownEntries = decoratedTabs.getValue(BottomNavItem.Home) +
        if (currentTab == BottomNavItem.Home) emptyList() else decoratedTabs.getValue(currentTab)

    CompositionLocalProvider(
        LocalNavDock provides dockForTabs,
        LocalHideNavBar provides hideNavBar,
        LocalTabReselect provides tabReselect,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .dropSecondTapAfterClose { tabStacks.getValue(shownTab()) }
        ) {
            // What's New Dialog
            whatsNewVersion?.let { version ->
                WhatsNewDialog(
                    version = version,
                    onDismiss = { mainViewModel.dismissWhatsNew() }
                )
            }

            // NavDisplay — NO padding, fills the full screen. Tab switches are a
            // fast fade-through; pushes and pops within a tab slide like the root
            // host's, and a back gesture previews the pop (cancelling restores it).
            // Only the top enabled back handler gets a gesture: this one while a tab
            // has somewhere to go back to, else the root's (never both at rest).
            NavDisplay(
                entries = shownEntries,
                onBack = { back(currentTab) },
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                transitionSpec = { tabTransition(tabTops, motion, pop = false) },
                popTransitionSpec = { tabTransition(tabTops, motion, pop = true) },
                predictivePopTransitionSpec = { tabTransition(tabTops, motion, pop = true, predictive = true) }
            )

            // Bottom navigation OVERLAID on content
            // Wait for prefs so a hidden tab never flashes in on launch.
            // A pushed screen hides the bar with its own exit (it never slides with
            // the screen); it keeps the last tab selected while it leaves.
            val onTabScreen = BottomNavItem.all.any { it.route == baseRoute }
            val lastTabRoute = remember { arrayOf(baseRoute) }
            if (onTabScreen) lastTabRoute[0] = baseRoute
            if (!themeState.isLoading) {
                // Step aside while typing (Transactions search, Chat) rather
                // than sit under the keyboard with the docked action.
                // The mascot playground keeps it up too: its reactions play on the real tab.
                val barVisible = (onTabScreen || topKey == MascotPlayground) && !WindowInsets.isImeVisible && !hideNavBar.value
                // The ViewModel hears saves and moments even while a pushed screen covers
                // the tabs, and holds one made there until the bar is back and past its
                // entrance. A hidden Chat tab shows nothing and doesn't follow the scan.
                var barSettled by remember { mutableStateOf(false) }
                val chatReaction = if (BottomNavItem.Chat.route !in hiddenTabs) {
                    rememberChatTabReaction(chatTabViewModel.reactions, chatTabViewModel.scan, barSettled, barVisible)
                } else null
                PennyWiseBottomNavigation(
                    selectedRoute = lastTabRoute[0],
                    onTabSelected = ::onTabClick,
                    navBarStyle = themeState.navBarStyle,
                    visible = barVisible,
                    hiddenTabs = hiddenTabs,
                    chatReaction = chatReaction,
                    onSettledChange = { barSettled = it },
                    blurEffects = themeState.blurEffectsEnabled,
                    hazeState = hazeState,
                    dock = dockForTabs,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }

            if (quickAdd) {
                QuickAddSheet(
                    listenFirst = false,
                    onDismiss = { quickAdd = false },
                    onSaved = { quickAdd = false },
                    onMoreDetails = {
                        quickAdd = false
                        openRoot(it.toRoute())
                    },
                    onSubscription = {
                        quickAdd = false
                        openRoot(it.toRoute(AddForm.SUBSCRIPTION))
                    },
                    onAsk = {
                        quickAddViewModel.askInChat(it)
                        quickAdd = false
                        openAsk()
                    },
                    viewModel = quickAddViewModel
                )
            }

            // Spotlight Tutorial overlay - outside Scaffold to overlay everything
            if (baseRoute == "home" && spotlightState.showTutorial && spotlightState.fabPosition != null) {
                SpotlightTutorial(
                    isVisible = true,
                    targetPosition = spotlightState.fabPosition,
                    message = stringResource(R.string.spotlight_scan_sms),
                    onDismiss = {
                        spotlightViewModel.dismissTutorial()
                    },
                    onTargetClick = {
                        scanSms?.invoke()
                    }
                )
            }
        }
    }
}
