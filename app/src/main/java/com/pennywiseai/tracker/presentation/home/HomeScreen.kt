package com.pennywiseai.tracker.presentation.home

import androidx.compose.material.icons.filled.Science
import com.pennywiseai.tracker.utils.findFragmentActivity

import com.pennywiseai.tracker.utils.AppDates

import com.pennywiseai.tracker.ui.components.HomeSectionListEditor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.preferences.HomeSection
import com.pennywiseai.tracker.data.preferences.HomeSectionLayout
import com.pennywiseai.tracker.domain.spending.CardTotals
import com.pennywiseai.tracker.ui.components.AmountByCurrency
import com.pennywiseai.tracker.ui.components.cards.SafeToSpendCard
import com.pennywiseai.tracker.ui.components.cards.SafeToSpendSheet
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.work.WorkInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import com.pennywiseai.tracker.ui.components.forTransactionType
import androidx.compose.material.icons.Icons
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.pennywiseai.tracker.data.share.SharePeriod
import com.pennywiseai.tracker.presentation.share.ShareCardSheet
import com.pennywiseai.tracker.ui.components.DockNavAction
import com.pennywiseai.tracker.ui.components.LocalNavDock
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.ui.components.NavDockAction
import com.pennywiseai.tracker.ui.components.ShareMonthBanner
import com.pennywiseai.tracker.ui.components.PaydaySuggestionCard
import com.pennywiseai.tracker.ui.components.RecurringSuggestionsCard
import com.pennywiseai.tracker.ui.components.ProHomeCard
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.components.cards.HomeGroupCard
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.PennyWiseEmptyState
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.SmsParsingProgressDialog
import com.pennywiseai.tracker.ui.components.rememberTripNow
import com.pennywiseai.tracker.data.trip.runningTripOf
import com.pennywiseai.tracker.ui.components.cards.AccountCarousel
import com.pennywiseai.tracker.ui.components.cards.BudgetCarousel
import com.pennywiseai.tracker.ui.components.cards.CashFlowCard
import com.pennywiseai.tracker.ui.components.cards.GroupCard
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.TransactionItem
import com.pennywiseai.tracker.ui.components.skeleton.BalanceCardSkeleton
import com.pennywiseai.tracker.ui.components.skeleton.TransactionItemSkeleton
import com.pennywiseai.tracker.ui.components.spotlightTarget
import com.pennywiseai.tracker.data.preferences.CoverStyle
import com.pennywiseai.tracker.presentation.common.buildProfileAccountKeys
import com.pennywiseai.tracker.ui.components.ProfileFilterDropdown
import com.pennywiseai.tracker.ui.components.profileFilterIcon
import com.pennywiseai.tracker.ui.components.CoverGradientBanner
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.GreetingCard
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.ui.effects.frostedBlur
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Distance each card travels on the first-composition entrance animation. */
private val ENTRANCE_SLIDE_DISTANCE = Spacing.lg

/** Diameter of one avatar in the overlapping subscription stack. */
private val STACKED_AVATAR_SIZE = Dimensions.Icon.large

/** Horizontal step between stacked avatars — less than the diameter, so they
 *  overlap and read as a group. */
private val STACKED_AVATAR_STEP = Spacing.lg - Spacing.xs

/** The surface-coloured ring that separates one stacked avatar from the next. */
private val STACKED_AVATAR_RING = Spacing.xxs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel = hiltViewModel(),
    onAccountClick: (bankName: String, accountLast4: String) -> Unit,
    coverStyle: CoverStyle = CoverStyle.FOREST,
    blurEffects: Boolean = false,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToTransactions: () -> Unit = {},
    onNavigateToTransactionsWithSearch: () -> Unit = {},
    onNavigateToSubscriptions: () -> Unit = {},
    onAddSubscriptionClick: () -> Unit = onNavigateToSubscriptions,
    onNavigateToBudgets: () -> Unit = {},
    onNavigateToFinancialBrain: () -> Unit = {},
    onNavigateToLoans: () -> Unit = {},
    onNavigateToTransactionGroups: () -> Unit = {},
    onLoanClick: (Long) -> Unit = {},
    onNavigateToAddScreen: () -> Unit = {},
    onNavigateToManageAccounts: () -> Unit = {},
    onTransactionClick: (Long) -> Unit = {},
    onGroupClick: (Long) -> Unit = {},
    onGoalClick: (Long) -> Unit = {},
    onTransactionTypeClick: (String?) -> Unit = {},
    onFabPositioned: (Rect) -> Unit = {},
    onNavigateToSecuritySettings: (() -> Unit)? = null,
    onNavigateToTrackingSettings: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val isPrivacyLocked = AmountPrivacy.shouldMaskIncome(uiState.isIncomeHiddenByDefault)
    val isProEntitled by viewModel.isProEntitled.collectAsState()
    val currentCycleWindow by viewModel.currentCycleWindow.collectAsState()
    var showUpgradeSheet by rememberSaveable { mutableStateOf(false) }
    val deletedTransaction by viewModel.deletedTransaction.collectAsState()
    val smsScanWorkInfo by viewModel.smsScanWorkInfo.collectAsState()
    val emailScanWorkInfo by viewModel.emailScanWorkInfo.collectAsState()
    val isEmailScanning by viewModel.isEmailScanning.collectAsState()
    val isSmsTrackingEnabled by viewModel.isSmsTrackingEnabled.collectAsStateWithLifecycle()
    val isEmailTrackingEnabled by viewModel.isEmailTrackingEnabled.collectAsStateWithLifecycle()
    val groupSummaries by viewModel.groupSummaries.collectAsState()
    val tripNow = rememberTripNow(groupSummaries.map { it.group })
    val runningTrip = runningTripOf(groupSummaries, tripNow)
    var stopTripId by rememberSaveable { mutableStateOf<Long?>(null) }
    val goals by viewModel.goals.collectAsStateWithLifecycle()
    val financialBrainState by viewModel.financialBrainState.collectAsStateWithLifecycle()
    val homeSectionLayout by viewModel.homeSectionLayout.collectAsStateWithLifecycle()
    val showHomeCustomizeBanner by viewModel.showHomeCustomizeBanner.collectAsStateWithLifecycle()
    val showSharePrompt by viewModel.showSharePrompt.collectAsState()
    val showProHomeCard by viewModel.showProHomeCard.collectAsStateWithLifecycle()
    val paydaySuggestion by viewModel.paydaySuggestion.collectAsStateWithLifecycle()
    val recurringSuggestions by viewModel.recurringSuggestions.collectAsStateWithLifecycle()
    val safeToSpend by viewModel.safeToSpend.collectAsStateWithLifecycle()
    val transactionTagsMap by viewModel.transactionTagsMap.collectAsStateWithLifecycle()
    val duplicateCountsMap by viewModel.duplicateCountsMap.collectAsStateWithLifecycle()
    var showSafeToSpendSheet by rememberSaveable { mutableStateOf(false) }
    val isDemoModeActive by viewModel.isDemoModeEnabled.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val context = LocalContext.current

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // State for full resync confirmation dialog
    var showFullResyncDialog by remember { mutableStateOf(false) }
    var showPermissionRationaleDialog by remember { mutableStateOf(false) }
    val runWithNotificationPermission = com.pennywiseai.tracker.ui.components.rememberNotificationPermissionThenRun()

    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val readGranted = permissions[Manifest.permission.READ_SMS] == true
        if (readGranted) {
            runWithNotificationPermission {
                val act = context.findFragmentActivity()
                if (act != null) {
                    viewModel.scanSmsMessagesWithAuth(act, rescanAll = true)
                } else {
                    viewModel.scanSmsMessages(rescanAll = true)
                }
            }
        } else {
            showPermissionRationaleDialog = true
        }
    }

    val startSmsOnly: (Boolean) -> Unit = { rescanAll ->
        val act = context.findFragmentActivity()
        if (act != null) {
            viewModel.scanSmsMessagesWithAuth(act, rescanAll = rescanAll)
        } else {
            viewModel.scanSmsMessages(rescanAll = rescanAll)
        }
    }

    val triggerSmsScan: (rescanAll: Boolean) -> Unit = { rescanAll ->
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            runWithNotificationPermission { startSmsOnly(rescanAll) }
        } else {
            smsPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_SMS,
                    Manifest.permission.RECEIVE_SMS
                )
            )
        }
    }

    val latestSmsPrefEnabled by rememberUpdatedState(isSmsTrackingEnabled)
    val isSmsEnabledNow: () -> Boolean = {
        latestSmsPrefEnabled && ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    val latestEmailEnabled by rememberUpdatedState(isEmailTrackingEnabled)
    val latestIsEmpty by rememberUpdatedState(uiState.recentItems.isEmpty())

    val triggerHomeSync: (rescanAll: Boolean) -> Unit = { rescanAll ->
        val smsOn = isSmsEnabledNow()
        val emailOn = latestEmailEnabled
        if (!smsOn && !emailOn) {
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.home_configure_tracking_toast),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            onNavigateToTrackingSettings()
        } else {
            runWithNotificationPermission {
                if (smsOn) startSmsOnly(rescanAll)
                if (emailOn) viewModel.scanEmailMessages()
            }
        }
    }

    val triggerResyncMenuOrRedirect: () -> Unit = {
        val smsOn = isSmsEnabledNow()
        val emailOn = latestEmailEnabled
        if (!smsOn && !emailOn) {
            android.widget.Toast.makeText(
                context,
                context.getString(R.string.home_configure_tracking_toast),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            onNavigateToTrackingSettings()
        } else {
            showFullResyncDialog = true
        }
    }

    // Bottom sheet menu state
    var showMenuSheet by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var showEditWidgetsSheet by remember { mutableStateOf(false) }
    // Period the sheet should open on. The monthly banner points it at the finished
    // month; opening from the overflow menu uses whatever the user saved.
    var sharePromptPeriod by remember { mutableStateOf<SharePeriod?>(null) }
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

    // Haptic on successful SMS or Email scan completion
    LaunchedEffect(smsScanWorkInfo?.state, emailScanWorkInfo?.state) {
        if (smsScanWorkInfo?.state == WorkInfo.State.SUCCEEDED ||
            emailScanWorkInfo?.state == WorkInfo.State.SUCCEEDED
        ) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
    }

    // Scroll behaviors for collapsible TopAppBar
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // Haze state for TopAppBar blur
    val hazeState = remember { HazeState() }

    // Categories for quick category editing on recent items
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var pendingCategoryTxn by remember { mutableStateOf<TransactionEntity?>(null) }
    var pendingSplitEditTx by remember { mutableStateOf<TransactionEntity?>(null) }

    // Haze state for banner blur effect
    val hazeStateBanner = remember { HazeState() }

    // LazyColumn scroll state for overscroll physics
    val lazyListState = rememberLazyListState()
    var userHasScrolled by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(lazyListState.isScrollInProgress) {
        if (lazyListState.isScrollInProgress) {
            userHasScrolled = true
        }
    }

    // Ensure async prepended top items (e.g. Customize Home banner on first launch)
    // don't anchor the list on the first data card and push the banner behind the top bar.
    LaunchedEffect(showHomeCustomizeBanner, homeSectionLayout, isDemoModeActive) {
        if (!userHasScrolled && showHomeCustomizeBanner != null) {
            lazyListState.scrollToItem(0)
            scrollBehaviorLarge.state.heightOffset = 0f
        }
    }

    // Staggered entrance animation state — only animates on first composition.
    // Each item's effect checks its own `visible`, not hasAnimated: an item composed
    // just before hasAnimated flips would otherwise skip its reveal and stay hidden.
    var hasAnimated by rememberSaveable { mutableStateOf(false) }
    val density = LocalDensity.current
    val slideOffsetPx = with(density) { ENTRANCE_SLIDE_DISTANCE.roundToPx() }
    val motion = MaterialTheme.motionScheme

    // Mark entrance animation as complete after all stagger delays have fired
    LaunchedEffect(Unit) {
        if (!hasAnimated) {
            delay(350) // slightly after the last stagger (300ms)
            hasAnimated = true
        }
    }

    // Check for app updates and reviews when the screen is first displayed
    LaunchedEffect(Unit) {
        // Refresh account balances to ensure proper currency conversion
        viewModel.refreshAccountBalances()

        activity?.let {
            val componentActivity = it as ComponentActivity
            
            // Check for app updates
            viewModel.checkForAppUpdate(
                activity = componentActivity,
                snackbarHostState = snackbarHostState,
                scope = scope
            )
            
            // Check for in-app review eligibility
            viewModel.checkForInAppReview(componentActivity)
        }
    }
    
    // A new day moves the forecast and Safe to spend on, even with no data change.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        viewModel.refreshDate()
        onPauseOrDispose { }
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
    
    // Clear snackbar when navigating away
    DisposableEffect(Unit) {
        onDispose {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }
    
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        // The bottom nav bar is overlaid on top of this Scaffold by MainScreen,
        // so pad the host clear of it — otherwise snackbars (notably the
        // "restart to apply update" prompt) render behind the nav bar.
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = Dimensions.Component.bottomBarHeight)
            )
        },
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = com.pennywiseai.tracker.core.Constants.Brand.APP_NAME,
                isHomeScreen = true,
                userName = uiState.userName,
                profileImageUri = uiState.profileImageUri,
                profileBackgroundColor = uiState.profileBackgroundColor,
                hazeState = hazeState,
                blurEffects = blurEffects,
                actionContent = {
                    val containerColor = MaterialTheme.colorScheme.surfaceContainer
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = Dimensions.Padding.content),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        // Subtle Pro discovery chip — yellow sparkle that ties
                        // back to the Settings → PennyWise Pro entry. Hidden
                        // for already-entitled users so it's never pushy.
                        // Tap → opens the same UpgradeSheet as Settings.
                        if (!isProEntitled) {
                            Box(
                                modifier = Modifier
                                    .size(Dimensions.Component.iconButton)
                                    .clip(CircleShape)
                                    .background(
                                        color = com.pennywiseai.tracker.ui.theme.yellow_light,
                                        shape = CircleShape,
                                    )
                                    .clickable(
                                        onClick = { showUpgradeSheet = true },
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = stringResource(R.string.home_upgrade_pro),
                                    tint = com.pennywiseai.tracker.ui.theme.yellow_dark,
                                    modifier = Modifier.size(Dimensions.Icon.inline),
                                )
                            }
                        }

                        // Privacy lock/unlock toggle
                        if (uiState.isIncomeHiddenByDefault) {
                            com.pennywiseai.tracker.ui.components.PrivacyLockIconButton(
                                isLocked = isPrivacyLocked,
                                onLock = { AmountPrivacy.incomeUnlocked = false },
                                onUnlock = {
                                    (context as? androidx.fragment.app.FragmentActivity)?.let { act ->
                                        viewModel.unlockIncome(act)
                                    }
                                },
                                onLongClick = onNavigateToSecuritySettings
                            )
                        }

                        // Business/Personal filter dropdown
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(Dimensions.Component.iconButton)
                                    .clip(CircleShape)
                                    .background(
                                        color = if (blurEffects) containerColor.copy(0.5f) else containerColor,
                                        shape = CircleShape
                                    )
                                    .clickable(
                                        onClick = { showProfileFilterMenu = true },
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = profileFilterIcon(uiState.profiles, uiState.selectedProfileId),
                                    contentDescription = stringResource(R.string.home_profile_filter),
                                    tint = MaterialTheme.colorScheme.inverseSurface,
                                    modifier = Modifier.size(Dimensions.Icon.inline)
                                )
                            }
                            ProfileFilterDropdown(
                                expanded = showProfileFilterMenu,
                                profiles = uiState.profiles,
                                selectedProfileId = uiState.selectedProfileId,
                                onProfileSelected = { viewModel.updateSelectedProfile(it) },
                                onDismiss = { showProfileFilterMenu = false }
                            )
                        }
                        if (navDock != null) {
                            Box(
                                modifier = Modifier
                                    .size(Dimensions.Component.iconButton)
                                    .clip(CircleShape)
                                    .background(
                                        color = if (blurEffects) containerColor.copy(0.5f) else containerColor,
                                        shape = CircleShape
                                    )
                                    .clickable(
                                        onClick = onNavigateToAddScreen,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = stringResource(R.string.home_fab_add),
                                    tint = MaterialTheme.colorScheme.inverseSurface,
                                    modifier = Modifier.size(Dimensions.Icon.medium)
                                )
                            }
                        }
                        // More options button
                        Box(
                            modifier = Modifier
                                .size(Dimensions.Component.iconButton)
                                .clip(CircleShape)
                                .background(
                                    color = if (blurEffects) containerColor.copy(0.5f) else containerColor,
                                    shape = CircleShape
                                )
                                .clickable(
                                    onClick = { showMenuSheet = true },
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreHoriz,
                                contentDescription = stringResource(R.string.home_more_options),
                                tint = MaterialTheme.colorScheme.inverseSurface,
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                        }
                    }
                },
                extraInfoCard = {
                    GreetingCard(
                        userName = uiState.userName,
                        profileImageUri = uiState.profileImageUri,
                        profileBackgroundColor = uiState.profileBackgroundColor,
                        onAvatarClick = onNavigateToSettings,
                        onMenuClick = { showMenuSheet = true },
                        onAddClick = onNavigateToAddScreen.takeIf { navDock != null },
                        profiles = uiState.profiles,
                        selectedProfileId = uiState.selectedProfileId,
                        onProfileSelected = { viewModel.updateSelectedProfile(it) },
                        isProEntitled = isProEntitled,
                        onUpgradeClick = { showUpgradeSheet = true },
                        cycleEnd = currentCycleWindow.second,
                        isPrivacyLocked = isPrivacyLocked,
                        onLock = if (uiState.isIncomeHiddenByDefault) ({ AmountPrivacy.incomeUnlocked = false }) else null,
                        onUnlock = if (uiState.isIncomeHiddenByDefault) ({
                            (context as? androidx.fragment.app.FragmentActivity)?.let { act ->
                                viewModel.unlockIncome(act)
                            }
                        }) else null,
                        onSecurityClick = onNavigateToSecuritySettings
                    )
                }
            )
        }
    ) { paddingValues ->
    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Banner gradient at y=0 — paints behind the transparent TopAppBar
        if (coverStyle != CoverStyle.NONE) {
            CoverGradientBanner(
                coverStyle = coverStyle,
                hazeStateBanner = hazeStateBanner,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
            )
        }

        // LazyColumn scrolls over the banner
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .overScrollVertical(),
            flingBehavior = rememberOverscrollFlingBehavior { lazyListState },
            contentPadding = PaddingValues(
                top = Dimensions.Padding.content + paddingValues.calculateTopPadding(),
                // Clears the nav bar plus the Add + Sync FAB stack above it.
                bottom = Dimensions.Component.bottomBarHeight +
                    Dimensions.Component.fabScrollClearance
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            if (isDemoModeActive) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimensions.Padding.content)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Science,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Column {
                                    Text(
                                        text = "Demo Mode Active",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                    Text(
                                        text = "Showing mock data & numbers",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f)
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    context.findFragmentActivity()?.let { act ->
                                        viewModel.disableDemoModeWithAuth(act)
                                    }
                                }
                            ) {
                                Text(
                                    text = "Exit Demo",
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            if (showHomeCustomizeBanner == true) {
                item(key = "home_customize_banner") {
                    val ink = MaterialTheme.colorScheme.onSecondaryContainer
                    PennyWiseCardV2(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Dimensions.Padding.content),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentPadding = Spacing.none,
                    ) {
                        Row(
                            modifier = Modifier.padding(start = Spacing.md, top = Spacing.md, end = Spacing.md),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.smd),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = ink,
                                modifier = Modifier.size(Dimensions.Icon.medium),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                                Text(
                                    text = stringResource(R.string.home_customize_banner_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ink,
                                )
                                Text(
                                    text = stringResource(R.string.home_customize_banner_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ink,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = Spacing.xs),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = { showEditWidgetsSheet = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = ink),
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(R.string.home_customize_banner_action))
                            }
                            TextButton(
                                onClick = { viewModel.dismissHomeCustomizeBanner() },
                                colors = ButtonDefaults.textButtonColors(contentColor = ink),
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(R.string.home_customize_banner_dismiss))
                            }
                        }
                    }
                }
            }

            // A running trip: one compact row near the top of Home.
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
                // Monthly share prompt. Offers the user something ("your month, summed
                // up") rather than asking a favour, and only appears when the finished month
                // actually has enough in it to be worth sending.
                if (showSharePrompt) {
                    item {
                        ShareMonthBanner(
                            onOpen = {
                                viewModel.markSharePromptHandled()
                                sharePromptPeriod = SharePeriod.LAST_MONTH
                                showShareSheet = true
                            },
                            onDismiss = { viewModel.markSharePromptHandled() },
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
                }
            }

            // 2–6. User-orderable sections (#770). Hidden ones are absent from the
            // list entirely; the entrance stagger follows the *displayed* position so
            // it survives reordering. Each branch keeps its own data guard.
            val visibleSections = homeSectionLayout.filter { it.second }.map { it.first }
            // Mirrors each branch's own data guard below, so an empty section first in
            // line doesn't drag the promo up under the balance card.
            val promoAfter = visibleSections.firstOrNull { section ->
                when (section) {
                    HomeSection.SPENT_THIS_MONTH -> false
                    HomeSection.SAFE_TO_SPEND -> safeToSpend != null
                    HomeSection.BUDGETS -> uiState.budgetSummary != null
                    HomeSection.FINANCIAL_BRAIN -> financialBrainState != null
                    HomeSection.GOALS -> goals.isNotEmpty()
                    HomeSection.LOANS -> uiState.loanSummary != null
                    HomeSection.GROUPS -> groupSummaries.isNotEmpty()
                    HomeSection.ACCOUNTS -> uiState.creditCards.isNotEmpty() || uiState.accountBalances.isNotEmpty()
                    HomeSection.SUBSCRIPTIONS -> uiState.upcomingSubscriptions.isNotEmpty()
                    HomeSection.MONEY_IN_MOTION -> false // ponytail: secondary card, never the promo's anchor
                    HomeSection.RECENT_TRANSACTIONS, HomeSection.ACTIVITY -> true
                }
            }
            for ((index, section) in visibleSections.withIndex()) {
                val delayMs = 50L * (index + 1)
                when (section) {
                    HomeSection.SPENT_THIS_MONTH -> {
                        item(key = section.name) {
                            val visible = remember { mutableStateOf(hasAnimated) }
                            LaunchedEffect(Unit) {
                                if (!visible.value) { delay(delayMs); visible.value = true }
                            }
                            AnimatedVisibility(
                                visible = visible.value,
                                enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                    initialOffsetY = { slideOffsetPx },
                                    animationSpec = motion.defaultSpatialSpec()
                                )
                            ) {
                                if (!uiState.isBalanceReady) {
                                    BalanceCardSkeleton(
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                    )
                                } else {
                                    com.pennywiseai.tracker.ui.components.cards.BalanceCard(
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                        blurEffects = blurEffects,
                                        hazeState = hazeStateBanner,
                                        userName = uiState.userName,
                                        totalBalance = uiState.totalBalance,
                                        monthlyChange = uiState.monthlyChange,
                                        monthlyChangePercent = uiState.monthlyChangePercent,
                                        currency = uiState.selectedCurrency,
                                        currentMonthIncome = uiState.currentMonthIncome,
                                        currentMonthExpenses = uiState.currentMonthExpenses,
                                        currentMonthLent = uiState.currentMonthLent,
                                        currentMonthTotal = uiState.currentMonthTotal,
                                        balanceHistory = uiState.balanceHistory,
                                        spendingHistory = uiState.spendingHistory,
                                        lastMonthSpendingHistory = uiState.lastMonthSpendingHistory,
                                        lastMonthSpending = uiState.lastMonthExpenses,
                                        availableCurrencies = uiState.availableCurrencies,
                                        isUnifiedMode = uiState.isUnifiedMode,
                                        isApproximate = uiState.isApproximateBalance,
                                        isBalanceHidden = false,
                                        isIncomeHiddenByDefault = uiState.isIncomeHiddenByDefault,
                                        onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                                        onToggleBalanceVisibility = { viewModel.toggleBalanceVisibility() },
                                        onCurrencySelected = { viewModel.selectCurrency(it) },
                                        onShowBreakdown = { viewModel.showBreakdownDialog() },
                                        accountBalances = uiState.accountBalances,
                                        creditCards = uiState.creditCards,
                                        totalAvailableCredit = uiState.totalAvailableCredit,
                                        forecast = uiState.spendForecast,
                                        onAccountClick = onAccountClick
                                    )
                                }
                            }
                        }
                    }
                    HomeSection.SAFE_TO_SPEND -> {
                        // Only once there's a spendable account with a balance.
                        safeToSpend?.let { state ->
                            item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    val isSafeToSpendMasked = AmountPrivacy.shouldMaskIncome(uiState.isIncomeHiddenByDefault)
                                    SafeToSpendCard(
                                        state = state,
                                        isBalanceHidden = isSafeToSpendMasked,
                                        onReveal = {
                                            if (uiState.isIncomeHiddenByDefault && !AmountPrivacy.incomeUnlocked) {
                                                (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) }
                                            }
                                        },
                                        onOpenBreakdown = { showSafeToSpendSheet = true },
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                    )
                                }
                            }
                        }
                    }
                    HomeSection.BUDGETS -> {
                        // 2. Budget Carousel
                        uiState.budgetSummary?.let { summary ->
                            item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        SectionHeaderV2(
                                            title = stringResource(R.string.home_section_budgets),
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            action = {
                                                TextButton(onClick = onNavigateToBudgets, shapes = ButtonDefaults.shapes()) {
                                                    Text(stringResource(R.string.home_view_all))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                }
                                            }
                                        )
                                        BudgetCarousel(
                                            summary = summary,
                                            onClick = onNavigateToBudgets,
                                            onCreateBudget = onNavigateToBudgets,
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HomeSection.FINANCIAL_BRAIN -> {
                        financialBrainState?.let { brainState ->
                            item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    com.pennywiseai.tracker.presentation.finbrain.FinancialBrainHomeCard(
                                        snapshot = brainState.snapshot,
                                        isDemoMode = brainState.isDemoMode,
                                        onOpenEligibility = onNavigateToFinancialBrain,
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                    )
                                }
                            }
                        }
                    }
                    HomeSection.GOALS -> {
                        // 2.25. Goals (#914) — only when there's a non-archived goal.
                        if (goals.isNotEmpty()) {
                            item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        SectionHeaderV2(
                                            title = stringResource(R.string.home_section_goals),
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            action = {
                                                TextButton(onClick = onNavigateToBudgets, shapes = ButtonDefaults.shapes()) {
                                                    Text(stringResource(R.string.home_view_all))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                }
                                            }
                                        )
                                        com.pennywiseai.tracker.presentation.goals.GoalsHomeCard(
                                            goals = goals,
                                            onOpenGoal = onGoalClick,
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HomeSection.LOANS -> {
                        // 2.5. Loans Summary — only when active loans exist
                        uiState.loanSummary?.let { summary ->
                            item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        SectionHeaderV2(
                                            title = stringResource(R.string.home_section_loans),
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            action = {
                                                TextButton(onClick = onNavigateToLoans, shapes = ButtonDefaults.shapes()) {
                                                    Text(stringResource(R.string.home_view_all))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                }
                                            }
                                        )
                                        Box(modifier = Modifier.padding(horizontal = Dimensions.Padding.content)) {
                                            ActiveLoansSummaryCard(
                                                loans = summary.activeLoans,
                                                totalLentRemaining = summary.totalLentRemaining,
                                                totalBorrowedRemaining = summary.totalBorrowedRemaining,
                                                currency = uiState.selectedCurrency,
                                                onClick = onNavigateToLoans
                                            )
                                        }
                                    }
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
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        SectionHeaderV2(
                                            title = stringResource(R.string.home_section_groups),
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            action = {
                                                TextButton(onClick = onNavigateToTransactionGroups, shapes = ButtonDefaults.shapes()) {
                                                    Text(stringResource(R.string.home_view_all))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                }
                                            }
                                        )
                                        LazyRow(
                                            contentPadding = PaddingValues(horizontal = Dimensions.Padding.content),
                                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                                        ) {
                                            items(groupSummaries, key = { it.group.id }) { summary ->
                                                HomeGroupCard(
                                                    summary = summary,
                                                    onClick = { onGroupClick(summary.group.id) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HomeSection.RECENT_TRANSACTIONS -> {
                        // 3. Recent Transactions Section
                        item(key = section.name) {
                            val visible = remember { mutableStateOf(hasAnimated) }
                            LaunchedEffect(Unit) {
                                if (!visible.value) { delay(delayMs); visible.value = true }
                            }
                            AnimatedVisibility(
                                visible = visible.value,
                                enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                    initialOffsetY = { slideOffsetPx },
                                    animationSpec = motion.defaultSpatialSpec()
                                )
                            ) {
                                Column(modifier = Modifier.padding(horizontal = Dimensions.Padding.content)) {
                                    SectionHeaderV2(
                                        title = stringResource(R.string.home_section_recent_transactions),
                                        action = {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                // Search button
                                                IconButton(
                                                    onClick = onNavigateToTransactionsWithSearch,
                                                    modifier = Modifier.size(Dimensions.Component.iconButton),
                                                    shapes = IconButtonDefaults.shapes()
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Search,
                                                        contentDescription = stringResource(R.string.home_search_transactions),
                                                        tint = MaterialTheme.colorScheme.primary
                                                    )
                                                }

                                                // View All button
                                                TextButton(onClick = onNavigateToTransactions, shapes = ButtonDefaults.shapes()) {
                                                    Text(stringResource(R.string.home_view_all))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        if (uiState.isLoading) {
                            item(key = "${section.name}_body") {
                                Column(
                                    modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.Layout.listGap)
                                ) {
                                    repeat(5) {
                                        TransactionItemSkeleton()
                                    }
                                }
                            }
                        } else if (uiState.recentItems.isEmpty()) {
                            item(key = "${section.name}_body") {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    PennyWiseEmptyState(
                                        icon = Icons.Default.Sync,
                                        headline = stringResource(R.string.home_empty_headline),
                                        description = stringResource(R.string.home_empty_description),
                                        actionLabel = stringResource(R.string.home_empty_action),
                                        onAction = { triggerSmsScan(true) },
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                        ghostContent = {
                                            Column(
                                                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.listGap)
                                            ) {
                                                repeat(3) {
                                                    TransactionItemSkeleton()
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        } else {
                            item(key = "${section.name}_body") {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.listGap)
                                    ) {
                                        val profileAccountKeys = remember(uiState.accountBalances) {
                                            buildProfileAccountKeys(uiState.accountBalances)
                                        }
                                        uiState.recentItems.forEach { item ->
                                            when (item) {
                                                is HomeRecentItem.SingleTransaction -> {
                                                    val isSplit = uiState.splitTransactionIds.contains(item.transaction.id)
                                                    TransactionItem(
                                                        transaction = item.transaction,
                                                        tags = transactionTagsMap[item.transaction.id].orEmpty(),
                                                        convertedAmount = item.convertedAmount,
                                                        displayCurrency = if (uiState.isUnifiedMode) uiState.selectedCurrency else null,
                                                        showTypeLabel = false,
                                                        profileAccountKeys = profileAccountKeys,
                                                        linkedSummary = uiState.linkedSummaryMap[item.transaction.id],
                                                        isIncomeHiddenByDefault = uiState.isIncomeHiddenByDefault,
                                                        onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                                                        isSplit = isSplit,
                                                        duplicateCount = duplicateCountsMap[item.transaction.id] ?: 0,
                                                        onSplitClick = { pendingSplitEditTx = it },
                                                        onCategoryClick = { txn ->
                                                            if (txn.transactionType != com.pennywiseai.tracker.data.database.entity.TransactionType.TRANSFER) {
                                                                pendingCategoryTxn = txn
                                                            }
                                                        },
                                                        onClick = { onTransactionClick(item.transaction.id) }
                                                    )
                                                }
                                                is HomeRecentItem.GroupItem -> GroupCard(
                                                    group = item.group,
                                                    transactions = item.transactions,
                                                    convertedAmounts = item.convertedAmounts,
                                                    displayCurrency = if (uiState.isUnifiedMode) uiState.selectedCurrency else null,
                                                    onClick = { onGroupClick(item.group.id) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HomeSection.ACCOUNTS -> {
                        // 4. Account Carousel
                        if (uiState.creditCards.isNotEmpty() || uiState.accountBalances.isNotEmpty()) {
                            item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        SectionHeaderV2(
                                            title = stringResource(R.string.home_section_accounts),
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            action = {
                                                TextButton(onClick = onNavigateToManageAccounts, shapes = ButtonDefaults.shapes()) {
                                                    Text(stringResource(R.string.home_manage))
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                }
                                            }
                                        )
                                        AccountCarousel(
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            bankAccounts = uiState.accountBalances,
                                            creditCards = uiState.creditCards,
                                            onAccountClick = onAccountClick,
                                            isUnifiedMode = uiState.isUnifiedMode,
                                            selectedCurrency = uiState.selectedCurrency,
                                            blurEffects = blurEffects,
                                            hazeState = hazeStateBanner,
                                            isAmountHidden = AmountPrivacy.shouldMaskIncome(uiState.isIncomeHiddenByDefault),
                                            onToggleAmountsHidden = {
                                                if (uiState.isIncomeHiddenByDefault && !AmountPrivacy.incomeUnlocked) {
                                                    (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) }
                                                }
                                            }
                                        )
                                        val cardsWithLimit = uiState.creditCards.count(CardTotals::hasLimit)
                                        if (cardsWithLimit > 0 && !AmountPrivacy.shouldMaskIncome(uiState.isIncomeHiddenByDefault)) {
                                            PennyWiseCardV2(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = Dimensions.Padding.content),
                                                onClick = onNavigateToManageAccounts
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = stringResource(R.string.home_accounts_unused_limit),
                                                            style = MaterialTheme.typography.titleSmall,
                                                            color = MaterialTheme.colorScheme.onSurface
                                                        )
                                                        Text(
                                                            text = pluralStringResource(R.plurals.home_accounts_unused_limit_cards, cardsWithLimit, cardsWithLimit),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                    AmountByCurrency(
                                                        totals = CardTotals.unusedLimit(uiState.creditCards),
                                                        style = PennyWiseText.amountRow,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        horizontalAlignment = Alignment.End
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HomeSection.SUBSCRIPTIONS -> {
                        // 5. Upcoming Subscriptions Alert (shown even if empty when enabled in Home settings)
                        item(key = section.name) {
                                val visible = remember { mutableStateOf(hasAnimated) }
                                LaunchedEffect(Unit) {
                                    if (!visible.value) { delay(delayMs); visible.value = true }
                                }
                                AnimatedVisibility(
                                    visible = visible.value,
                                    enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                        initialOffsetY = { slideOffsetPx },
                                        animationSpec = motion.defaultSpatialSpec()
                                    )
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                    ) {
                                        SectionHeaderV2(
                                            title = stringResource(R.string.home_section_subscriptions),
                                            modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                            action = if (uiState.upcomingSubscriptions.isNotEmpty()) {
                                                {
                                                    TextButton(onClick = onNavigateToSubscriptions, shapes = ButtonDefaults.shapes()) {
                                                        Text(stringResource(R.string.home_view_all))
                                                        Icon(
                                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(Dimensions.Icon.small)
                                                        )
                                                    }
                                                }
                                            } else null
                                        )
                                        Box(modifier = Modifier.padding(horizontal = Dimensions.Padding.content)) {
                                            UpcomingSubscriptionsCard(
                                                subscriptions = uiState.upcomingSubscriptions,
                                                totalAmount = uiState.upcomingSubscriptionsTotal,
                                                totalByCurrency = uiState.upcomingSubscriptionsByCurrency,
                                                nextDue = uiState.nextDueSubscription,
                                                isUnified = uiState.isUnifiedMode,
                                                currency = uiState.selectedCurrency,
                                                onClick = if (uiState.upcomingSubscriptions.isNotEmpty()) onNavigateToSubscriptions else onAddSubscriptionClick,
                                                blurEffects = blurEffects,
                                                hazeState = hazeStateBanner
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    HomeSection.MONEY_IN_MOTION -> {
                        // Credit / invested / transferred: money outside net cash flow.
                        // Reference detail, so a late, hideable section rather than a fixed
                        // card above the decision cards. Hides itself on dormant months.
                    item(key = section.name) {
                        val visible = remember { mutableStateOf(hasAnimated) }
                        LaunchedEffect(Unit) {
                            if (!visible.value) { delay(delayMs); visible.value = true }
                        }
                        AnimatedVisibility(
                            visible = visible.value,
                            enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                initialOffsetY = { slideOffsetPx },
                                animationSpec = motion.defaultSpatialSpec()
                            )
                        ) {
                            CashFlowCard(
                                currency = uiState.selectedCurrency,
                                // When card spend counts as expense (#705) it's already in
                                // "Spent this month", so drop it from this "outside cash flow"
                                // card (a zero channel is filtered out) to avoid double-showing.
                                creditCardSpend = if (uiState.countCreditCardAsExpense) BigDecimal.ZERO else uiState.currentMonthCreditCard,
                                investments = uiState.currentMonthInvestment,
                                transfers = uiState.currentMonthTransfer,
                                isBalanceHidden = AmountPrivacy.shouldMaskIncome(uiState.isIncomeHiddenByDefault),
                                onToggleBalanceVisibility = {
                                    if (uiState.isIncomeHiddenByDefault && !AmountPrivacy.incomeUnlocked) {
                                        (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) }
                                    }
                                },
                                modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                            )
                        }
                    }
                    }
                    HomeSection.ACTIVITY -> {
                        // 6. Heatmap Widget
                        item(key = section.name) {
                            val visible = remember { mutableStateOf(hasAnimated) }
                            LaunchedEffect(Unit) {
                                if (!visible.value) { delay(delayMs); visible.value = true }
                            }
                            AnimatedVisibility(
                                visible = visible.value,
                                enter = fadeIn(motion.defaultEffectsSpec()) + slideInVertically(
                                    initialOffsetY = { slideOffsetPx },
                                    animationSpec = motion.defaultSpatialSpec()
                                )
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(Spacing.Layout.headerToContent)
                                ) {
                                    SectionHeaderV2(
                                        title = stringResource(R.string.home_section_activity),
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                    )
                                    com.pennywiseai.tracker.ui.components.cards.HeatmapWidget(
                                        transactionHeatmap = uiState.transactionHeatmap,
                                        modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
                                        blurEffects = blurEffects,
                                        hazeState = hazeStateBanner
                                    )
                                }
                            }
                        }
                    }
                }
                if (section == promoAfter) promoSlot()
            }
            // Nothing shown to anchor on: the promo still gets a slot.
            if (promoAfter == null) promoSlot()
        }
        

        if (navDock != null) {
            // Sync docks beside the floating nav bar; Add lives in the header.
            val syncLabel = stringResource(R.string.home_fab_sync)
            val fullResyncLabel = stringResource(R.string.home_resync_title)
            DockNavAction(
                NavDockAction(
                    icon = Icons.Default.Sync,
                    contentDescription = syncLabel,
                    onClick = { triggerHomeSync(latestIsEmpty) },
                    onLongClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        triggerResyncMenuOrRedirect()
                    },
                    onLongClickLabel = fullResyncLabel,
                    loading = uiState.isScanning || isEmailScanning,
                    onPositioned = onFabPositioned
                )
            )
        } else {
            // FABs - Direct access (no speed dial)
            val toggleNavBarStyle = com.pennywiseai.tracker.ui.components.LocalToggleNavBarStyle.current
            val fabSwipeThresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 36.dp.toPx() }
            val fabSwipeDownModifier = if (toggleNavBarStyle != null) {
                Modifier.pointerInput(toggleNavBarStyle) {
                    var dragY = 0f
                    var triggered = false
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragY = 0f
                            triggered = false
                        },
                        onVerticalDrag = { _, dragAmount ->
                            dragY += dragAmount
                            if (!triggered && dragY > fabSwipeThresholdPx) {
                                triggered = true
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                toggleNavBarStyle()
                            }
                        }
                    )
                }
            } else Modifier

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = Dimensions.Padding.content,
                        bottom = Dimensions.Component.fabBottomInset
                    ),
                verticalArrangement = Arrangement.spacedBy(Spacing.smd),
                horizontalAlignment = Alignment.End
            ) {
                // Add FAB (top, small)
                SmallFloatingActionButton(
                    onClick = onNavigateToAddScreen,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = fabSwipeDownModifier
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.home_fab_add)
                    )
                }
            
                // Sync FAB (bottom, primary)
                // Single tap: incremental scan, Long press: full resync, Swipe down: toggle nav style
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Surface(
                        modifier = Modifier
                            .spotlightTarget(onFabPositioned)
                            .size(Dimensions.Component.fab)
                            .then(fabSwipeDownModifier)
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = { triggerHomeSync(latestIsEmpty) },
                                    onLongPress = {
                                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                        triggerResyncMenuOrRedirect()
                                    }
                                )
                            },
                        shape = FloatingActionButtonDefaults.shape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shadowElevation = Dimensions.Elevation.fab,
                        tonalElevation = Dimensions.Elevation.fab,
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            // M3 Expressive: the shape-morphing loading indicator
                            // takes the icon's place while a scan runs.
                            if (uiState.isScanning || isEmailScanning) {
                                LoadingIndicator(
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.semantics {
                                        contentDescription = context.getString(R.string.home_fab_sync)
                                    }
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = stringResource(R.string.home_fab_sync),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                    // Hint for long-press functionality - only show for new users (no transactions yet)
                    if (uiState.recentItems.isEmpty() && !uiState.isLoading) {
                        Text(
                            text = stringResource(R.string.home_fab_sync_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Full Resync Confirmation Dialog
        if (showFullResyncDialog) {
            AlertDialog(
                onDismissRequest = { showFullResyncDialog = false },
                icon = {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                title = {
                    Text(stringResource(R.string.home_resync_title))
                },
                text = {
                    // Two ways to re-read: the gentle one first, since a full rebuild
                    // resets edits to SMS transactions.
                    val smsOn = isSmsEnabledNow()
                    val emailOn = latestEmailEnabled
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        if (smsOn) {
                            ResyncOption(
                                title = stringResource(R.string.home_resync_scan_again),
                                description = stringResource(R.string.home_resync_scan_again_desc),
                                onClick = {
                                    showFullResyncDialog = false
                                    runWithNotificationPermission {
                                        startSmsOnly(true)
                                        if (emailOn) viewModel.scanEmailMessages()
                                    }
                                }
                            )
                            ResyncOption(
                                title = stringResource(R.string.home_resync_rebuild),
                                description = stringResource(R.string.home_resync_rebuild_desc),
                                onClick = {
                                    showFullResyncDialog = false
                                    runWithNotificationPermission {
                                        val act = context.findFragmentActivity()
                                        if (act != null) {
                                            viewModel.scanSmsMessagesWithAuth(act, forceResync = true)
                                        } else {
                                            viewModel.scanSmsMessages(forceResync = true)
                                        }
                                        if (emailOn) viewModel.scanEmailMessages()
                                    }
                                }
                            )
                        } else if (emailOn) {
                            ResyncOption(
                                title = stringResource(R.string.email_scan_title),
                                description = stringResource(R.string.home_resync_email_desc),
                                onClick = {
                                    showFullResyncDialog = false
                                    runWithNotificationPermission {
                                        viewModel.scanEmailMessages()
                                    }
                                }
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { showFullResyncDialog = false },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.home_cancel))
                    }
                }
            )
        }

        // SMS Permission Rationale / Settings Dialog
        if (showPermissionRationaleDialog) {
            AlertDialog(
                onDismissRequest = { showPermissionRationaleDialog = false },
                icon = {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                title = {
                    Text(stringResource(R.string.permission_title))
                },
                text = {
                    Text(stringResource(R.string.permission_rationale))
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showPermissionRationaleDialog = false
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                            }
                            context.startActivity(intent)
                        },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.settings_title))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showPermissionRationaleDialog = false },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.home_cancel))
                    }
                }
            )
        }

        // SMS / Email Parsing Progress Dialog
        val activeScanWorkInfo = when {
            uiState.isScanning -> smsScanWorkInfo
            isEmailScanning -> emailScanWorkInfo
            else -> null
        }
        val activeScanTitle = when {
            uiState.isScanning && isEmailScanning -> stringResource(R.string.sms_and_email_scan_title)
            uiState.isScanning -> stringResource(R.string.sms_scan_title)
            else -> stringResource(R.string.email_scan_title)
        }
        var hiddenScanWorkId by remember { mutableStateOf<java.util.UUID?>(null) }
        val isScanDialogVisible = (uiState.isScanning || isEmailScanning) &&
            (activeScanWorkInfo == null || activeScanWorkInfo.id != hiddenScanWorkId)
        SmsParsingProgressDialog(
            isVisible = isScanDialogVisible,
            workInfo = activeScanWorkInfo,
            title = activeScanTitle,
            onDismiss = {
                hiddenScanWorkId = activeScanWorkInfo?.id
            },
            onCancel = {
                if (uiState.isScanning) viewModel.cancelSmsScan()
                if (isEmailScanning) viewModel.cancelEmailScan()
            }
        )
        
        // Breakdown Dialog
        if (uiState.showBreakdownDialog) {
            BreakdownDialog(
                currentMonthIncome = uiState.currentMonthIncome,
                currentMonthExpenses = uiState.currentMonthExpenses,
                currentMonthTotal = uiState.currentMonthTotal,
                lastMonthIncome = uiState.lastMonthIncome,
                lastMonthExpenses = uiState.lastMonthExpenses,
                lastMonthTotal = uiState.lastMonthTotal,
                currency = uiState.selectedCurrency,
                onDismiss = { viewModel.hideBreakdownDialog() }
            )
        }
    }

    // Share-card sheet, rendered at screen scope so dismissing the menu can't tear it down.
    if (showShareSheet) {
        ShareCardSheet(
            initialPeriod = sharePromptPeriod,
            onDismiss = { showShareSheet = false; sharePromptPeriod = null },
        )
    }

    // Avatar menu bottom sheet
    if (showMenuSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMenuSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            com.pennywiseai.tracker.ui.effects.KeepStatusBarHiddenEffect()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
            ) {
                // Title
                Text(
                    text = stringResource(R.string.home_menu_title),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(bottom = Spacing.sm)
                        .fillMaxWidth()
                )

                val isDemoModeActive by viewModel.isDemoModeEnabled.collectAsStateWithLifecycle()
                val context = LocalContext.current

                // Demo Mode (Top) — placed as the first option above Monthly recap
                MenuListItem(
                    headline = stringResource(R.string.settings_demo_mode_title),
                    icon = { Icon(Icons.Default.Science, contentDescription = null) },
                    position = ListItemPosition.Top,
                    trailing = {
                        Switch(
                            checked = isDemoModeActive,
                            onCheckedChange = { enable ->
                                if (enable) {
                                    showMenuSheet = false
                                    viewModel.enableDemoMode()
                                } else {
                                    context.findFragmentActivity()?.let { activity ->
                                        showMenuSheet = false
                                        viewModel.disableDemoModeWithAuth(activity)
                                    }
                                }
                            }
                        )
                    },
                    onClick = {
                        if (isDemoModeActive) {
                            context.findFragmentActivity()?.let { activity ->
                                showMenuSheet = false
                                viewModel.disableDemoModeWithAuth(activity)
                            }
                        } else {
                            showMenuSheet = false
                            viewModel.enableDemoMode()
                        }
                    }
                )

                // Monthly recap (Middle) — the growth loop lives here rather than buried
                // in the Subscriptions screen, where nobody would find it. Named for what
                // it is rather than "Share ...": the menu sits beside Settings and Rate,
                // and leading with the ask makes it read as a favour being requested.
                MenuListItem(
                    headline = stringResource(R.string.home_menu_monthly_recap),
                    icon = { Icon(Icons.Default.Share, contentDescription = null) },
                    position = ListItemPosition.Middle,
                    onClick = {
                        showMenuSheet = false
                        showShareSheet = true
                    }
                )

                // Settings (Middle)
                MenuListItem(
                    headline = stringResource(R.string.home_menu_settings),
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    position = ListItemPosition.Middle,
                    onClick = {
                        showMenuSheet = false
                        onNavigateToSettings()
                    }
                )

                // Edit home screen (Middle) — reorder / hide Home sections (#770)
                MenuListItem(
                    headline = stringResource(R.string.home_menu_edit_home),
                    icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                    position = ListItemPosition.Middle,
                    onClick = {
                        showMenuSheet = false
                        showEditWidgetsSheet = true
                    }
                )

                // Read messages again (Bottom) — the full resync otherwise
                // hides behind a long-press on Sync.
                MenuListItem(
                    headline = stringResource(R.string.home_resync_title),
                    icon = { Icon(Icons.Default.Sync, contentDescription = null) },
                    position = ListItemPosition.Bottom,
                    onClick = {
                        showMenuSheet = false
                        triggerResyncMenuOrRedirect()
                    }
                )

                Spacer(modifier = Modifier.height(Spacing.sm))

                // Version footer
                val versionName = remember {
                    try {
                        context.packageManager.getPackageInfo(context.packageName, 0).versionName
                    } catch (_: Exception) {
                        null
                    }
                }
                versionName?.let {
                    Text(
                        text = stringResource(R.string.home_version, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
    }

    safeToSpend?.takeIf { showSafeToSpendSheet }?.let { state ->
        SafeToSpendSheet(
            state = state,
            onSetIncluded = viewModel::setSafeToSpendAccountIncluded,
            onDismiss = { showSafeToSpendSheet = false },
            onOpenCard = { card ->
                showSafeToSpendSheet = false
                onAccountClick(card.bankName, card.accountLast4)
            }
        )
    }

    // Edit home screen sheet (#770). Every change persists immediately — no Save.
    if (showEditWidgetsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showEditWidgetsSheet = false },
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
            ) {
                Text(
                    text = stringResource(R.string.home_edit_title),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.home_edit_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(bottom = Spacing.sm)
                        .fillMaxWidth()
                )
                HomeSectionListEditor(
                    layout = homeSectionLayout,
                    onMoveSection = viewModel::moveHomeSection,
                    onSetSectionVisible = viewModel::setHomeSectionVisible,
                    rowModifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                )
            }
        }
    }

    // Pro upgrade sheet — triggered from the subtle ✨ chip in the top bar
    // for free users; reuses the same composable Settings uses.
    if (showUpgradeSheet) {
        com.pennywiseai.tracker.presentation.paywall.UpgradeSheet(
            onDismiss = { showUpgradeSheet = false },
        )
    }

    pendingCategoryTxn?.let { txn ->
        val isSplit = uiState.splitTransactionIds.contains(txn.id)
        com.pennywiseai.tracker.ui.components.QuickCategoryPickerSheet(
            transaction = txn,
            categories = categories.forTransactionType(txn.transactionType),
            onCategorySelected = { name, autoApply ->
                viewModel.updateCategory(txn, name, autoApply)
                pendingCategoryTxn = null
            },
            onSplitSelected = {
                val txnToSplit = txn
                pendingCategoryTxn = null
                pendingSplitEditTx = txnToSplit
            },
            isSplit = isSplit,
            onDismiss = { pendingCategoryTxn = null }
        )
    }

    pendingSplitEditTx?.let { txn ->
        val splitsFlow = remember(txn.id) { viewModel.observeSplitsForTransaction(txn.id) }
        val rawSplits by splitsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val splitItems = remember(rawSplits) {
            rawSplits.map { com.pennywiseai.tracker.ui.components.SplitItem(id = it.id, category = it.category, amount = it.amount) }
        }
        com.pennywiseai.tracker.ui.components.SplitEditorModalSheet(
            transaction = txn,
            initialSplits = splitItems,
            availableCategories = categories.forTransactionType(txn.transactionType).map { it.name },
            onSave = { updatedSplits ->
                viewModel.saveSplits(txn.id, updatedSplits)
                pendingSplitEditTx = null
            },
            onDismiss = { pendingSplitEditTx = null }
        )
    }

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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BreakdownDialog(
    currentMonthIncome: BigDecimal,
    currentMonthExpenses: BigDecimal,
    currentMonthTotal: BigDecimal,
    lastMonthIncome: BigDecimal,
    lastMonthExpenses: BigDecimal,
    lastMonthTotal: BigDecimal,
    currency: String,
    onDismiss: () -> Unit
) {
    val now = LocalDate.now()
    val monthName = { m: java.time.Month -> m.getDisplayName(java.time.format.TextStyle.FULL, AppDates.locale()) }
    val currentPeriod = stringResource(R.string.home_breakdown_period, monthName(now.month), now.dayOfMonth)
    val lastMonth = now.minusMonths(1)
    val lastPeriod = stringResource(R.string.home_breakdown_period, monthName(lastMonth.month), now.dayOfMonth)
    
    Dialog(onDismissRequest = onDismiss) {
        PennyWiseCardV2(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            contentPadding = Dimensions.Padding.dialog
        ) {
            // Period blocks are the unit of meaning here, so the gap *between*
            // blocks (lg) is larger than the gap between a block's own rows
            // (sm). The previous uniform 16dp made the period label float
            // equidistant from both periods' figures.
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                Text(
                    text = stringResource(R.string.home_breakdown_title),
                    style = MaterialTheme.typography.headlineSmall
                )

                BreakdownPeriod(
                    period = currentPeriod,
                    income = currentMonthIncome,
                    expenses = currentMonthExpenses,
                    net = currentMonthTotal,
                    currency = currency
                )

                BreakdownPeriod(
                    period = lastPeriod,
                    income = lastMonthIncome,
                    expenses = lastMonthExpenses,
                    net = lastMonthTotal,
                    currency = currency
                )

                PennyWiseCardV2(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = Spacing.smd
                ) {
                    Text(
                        text = stringResource(R.string.home_breakdown_formula),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        textAlign = TextAlign.Center
                    )
                }

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.home_close))
                }
            }
        }
    }
}

/** One period's income / expenses / net block inside [BreakdownDialog]. */
@Composable
private fun BreakdownPeriod(
    period: String,
    income: BigDecimal,
    expenses: BigDecimal,
    net: BigDecimal,
    currency: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            text = period,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        BreakdownRow(label = stringResource(R.string.home_breakdown_income), amount = income, isIncome = true, currency = currency)
        BreakdownRow(label = stringResource(R.string.home_breakdown_expenses), amount = expenses, isIncome = false, currency = currency)
        HorizontalDivider()
        BreakdownRow(
            label = stringResource(R.string.home_breakdown_net_worth),
            amount = net,
            isIncome = net >= BigDecimal.ZERO,
            isBold = true,
            currency = currency
        )
    }
}

@Composable
private fun BreakdownRow(
    label: String,
    amount: BigDecimal,
    isIncome: Boolean,
    isBold: Boolean = false,
    currency: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal
        )
        Text(
            text = CurrencyFormatter.signed(if (isIncome) "+" else "-", CurrencyFormatter.formatCurrency(amount.abs(), currency)),
            style = if (isBold) PennyWiseText.amountRow else PennyWiseText.amountRow.copy(
                fontWeight = FontWeight.Normal
            ),
            color = if (isIncome) {
                if (!isDarkTheme()) income_light else income_dark
            } else {
                if (!isDarkTheme()) expense_light else expense_dark
            }
        )
    }
}

@Composable
private fun UpcomingSubscriptionsCard(
    subscriptions: List<SubscriptionEntity>,
    totalAmount: BigDecimal,
    totalByCurrency: Map<String, com.pennywiseai.tracker.utils.Money> = emptyMap(),
    nextDue: SubscriptionEntity? = null,
    isUnified: Boolean = false,
    currency: String,
    onClick: () -> Unit = {},
    blurEffects: Boolean = false,
    hazeState: HazeState? = null
) {
    val containerColor = if (blurEffects)
        MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
    else MaterialTheme.colorScheme.surfaceContainerLow

    PennyWiseCardV2(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (blurEffects && hazeState != null) Modifier
                    .clip(RoundedCornerShape(Dimensions.CornerRadius.large))
                    .frostedBlur(hazeState, tint = containerColor)
                else Modifier
            ),
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = containerColor
        ),
        contentPadding = Dimensions.Padding.content
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                if (subscriptions.isNotEmpty()) {
                    val maxIcons = 4
                    val visibleSubs = subscriptions.take(maxIcons)
                    val extraCount = subscriptions.size - maxIcons
                    // Overlapping avatar stack. The trailing Spacer reserves the
                    // stack's true width, since the offset children don't
                    // contribute to the Box's measured size — derive it from the
                    // same constants rather than restating the numbers.
                    val stackedCount = visibleSubs.size + if (extraCount > 0) 1 else 0
                    Box {
                        visibleSubs.forEachIndexed { index, sub ->
                            BrandIcon(
                                merchantName = sub.merchantName,
                                size = STACKED_AVATAR_SIZE,
                                modifier = Modifier
                                    .offset(x = STACKED_AVATAR_STEP * index)
                                    .zIndex((maxIcons - index).toFloat())
                                    .border(
                                        width = STACKED_AVATAR_RING,
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = CircleShape
                                    )
                                    .clip(CircleShape)
                            )
                        }
                        if (extraCount > 0) {
                            Box(
                                modifier = Modifier
                                    .offset(x = STACKED_AVATAR_STEP * visibleSubs.size)
                                    .zIndex(0f)
                                    .size(STACKED_AVATAR_SIZE)
                                    .border(
                                        width = STACKED_AVATAR_RING,
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = CircleShape
                                    )
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "+$extraCount",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(
                            modifier = Modifier
                                .width(
                                    STACKED_AVATAR_SIZE +
                                        STACKED_AVATAR_STEP * (stackedCount - 1).coerceAtLeast(0)
                                )
                                .height(STACKED_AVATAR_SIZE)
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Default.CalendarToday,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                }
                Column {
                    if (subscriptions.isEmpty()) {
                        Text(
                            text = stringResource(R.string.home_subscriptions_empty_tap_to_add),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = pluralStringResource(R.plurals.home_active_subscriptions, subscriptions.size, subscriptions.size),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            // Unified mode: one converted figure. Native mode: per-currency
                            // ("₹499 · $10") so a mixed set isn't summed into a mislabel.
                            text = stringResource(
                                R.string.home_subscriptions_monthly_total,
                                if (isUnified) {
                                    CurrencyFormatter.formatCurrency(totalAmount, currency)
                                } else {
                                    CurrencyFormatter.formatByCurrency(
                                        totalByCurrency,
                                        fallbackCurrency = currency
                                    )
                                }
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val nextDate = nextDue?.nextPaymentDate
                        if (nextDue != null && nextDate != null) {
                            val days = ChronoUnit.DAYS.between(LocalDate.now(), nextDate).toInt()
                            val due = when {
                                days < 0 -> stringResource(R.string.home_subscriptions_due_overdue)
                                days == 0 -> stringResource(R.string.home_subscriptions_due_today)
                                days == 1 -> stringResource(R.string.home_subscriptions_due_tomorrow)
                                else -> pluralStringResource(R.plurals.home_subscriptions_due_in_days, days, days)
                            }
                            Text(
                                text = stringResource(R.string.home_subscriptions_next_due, nextDue.merchantName, due),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (days < 0) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            Text(
                text = if (subscriptions.isNotEmpty()) stringResource(R.string.home_view) else stringResource(R.string.add_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun ActiveLoansSummaryCard(
    loans: List<com.pennywiseai.tracker.data.database.entity.LoanEntity>,
    totalLentRemaining: java.math.BigDecimal,
    totalBorrowedRemaining: java.math.BigDecimal,
    currency: String,
    onClick: () -> Unit = {}
) {
    val isDark = isDarkTheme()
    val loanColor = if (isDark) loan_dark else loan_light

    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Loan icon
            Icon(
                imageVector = Icons.Default.SwapHoriz,
                contentDescription = null,
                tint = loanColor,
                modifier = Modifier.size(Dimensions.Icon.medium)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = pluralStringResource(R.plurals.home_active_loans, loans.size, loans.size),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                // Both directions, what you owe first — a lender who also borrows
                // used to see only "owed to you". Nothing in this currency → no line.
                val subtitle = listOfNotNull(
                    totalBorrowedRemaining.takeIf { it > java.math.BigDecimal.ZERO }?.let {
                        stringResource(R.string.home_loans_you_owe, CurrencyFormatter.formatCurrency(it, currency))
                    },
                    totalLentRemaining.takeIf { it > java.math.BigDecimal.ZERO }?.let {
                        stringResource(R.string.home_loans_owed_to_you, CurrencyFormatter.formatCurrency(it, currency))
                    },
                ).joinToString(" · ")
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = stringResource(R.string.home_view),
                style = MaterialTheme.typography.labelLarge,
                color = loanColor,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/**
 * A row in the "More options" bottom sheet. Uses the shared grouped-list
 * primitives so it matches the rows in Settings exactly — this sheet is the
 * shortcut *into* Settings, so the two looking different was jarring.
 */
@Composable
private fun MenuListItem(
    headline: String,
    icon: @Composable () -> Unit,
    position: ListItemPosition,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    GroupedRow(
        position = position,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = Dimensions.Padding.content),
        horizontalArrangement = Arrangement.spacedBy(Spacing.smd)
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.secondary
        ) { icon() }
        Text(
            text = headline,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            trailing()
        }
    }
}

/** One choice in the "Read messages again" dialog: a tappable title + what it does. */
@Composable
private fun ResyncOption(title: String, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        // The dialog itself is surfaceContainerHigh, so a step up keeps each
        // option reading as a tappable card.
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}