package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.components.forTransactionType
import androidx.compose.material.icons.Icons
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.launch
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.chipLabel
import com.pennywiseai.tracker.presentation.common.label
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.ui.components.profileIcon
import com.pennywiseai.tracker.ui.components.*
import com.pennywiseai.tracker.ui.components.skeleton.TransactionItemSkeleton
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import androidx.compose.foundation.shape.CircleShape
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.DateRangeUtils
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.pennywiseai.tracker.ui.icons.categoryLabel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TransactionsScreen(
    modifier: Modifier = Modifier,
    initialCategory: String? = null,
    initialMerchant: String? = null,
    initialPeriod: String? = null,
    initialCurrency: String? = null,
    // Custom date range carried by an analytics drill-down (period == CUSTOM)
    initialCustomStartEpochDay: Long? = null,
    initialCustomEndEpochDay: Long? = null,
    // Account key / tag carried by an analytics group drill-down (#422)
    initialAccount: String? = null,
    initialTag: String? = null,
    focusSearch: Boolean = false,
    // New parameters for budget navigation
    initialStartDateEpochDay: Long? = null,
    initialEndDateEpochDay: Long? = null,
    initialCategories: String? = null,  // Comma-separated category names
    initialTransactionType: String? = null,
    viewModel: TransactionsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit = {},
    // False for a plain bottom-nav tab tap (no back arrow, like the other tab
    // roots); true when reached as a filtered drill-down so the user can return. (#635)
    showBackButton: Boolean = true,
    // True when the app's bottom nav is overlaid on this screen (tab context), so
    // the list + FAB reserve matching clearance regardless of the back arrow. (#635)
    reserveBottomBarSpace: Boolean = false,
    onTransactionClick: (Long) -> Unit = {},
    onAddTransactionClick: () -> Unit = {},
    onNavigateToSecuritySettings: (() -> Unit)? = null,
    onNavigateToAppearanceSetting: ((String) -> Unit)? = null,
    onNavigateToSettings: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val selectedPeriod by viewModel.selectedPeriod.collectAsState()
    val categoryFilter by viewModel.categoryFilter.collectAsState()
    val categoriesFilter by viewModel.categoriesFilter.collectAsState()
    val categoriesFromBudget by viewModel.categoriesFromBudget.collectAsStateWithLifecycle()
    val typesFilter by viewModel.typesFilter.collectAsState()
    val accountsFilter by viewModel.accountsFilter.collectAsState()
    val tagsFilter by viewModel.tagsFilter.collectAsState()
    val transactionTypeFilter by viewModel.transactionTypeFilter.collectAsState()
    val deletedTransaction by viewModel.deletedTransaction.collectAsState()
    val categoriesMap by viewModel.categories.collectAsState()
    val filteredTotals by viewModel.filteredTotals.collectAsState()
    val availableCurrencies by viewModel.availableCurrencies.collectAsState()
    val selectedCurrency by viewModel.selectedCurrency.collectAsState()
    val sortOption by viewModel.sortOption.collectAsState()
    val availableCategories by viewModel.availableCategories.collectAsState()
    val customDateRange by viewModel.customDateRange.collectAsState()
    val budgetCycleStartDay by viewModel.budgetCycleStartDay.collectAsStateWithLifecycle()
    val isUnifiedMode by viewModel.isUnifiedMode.collectAsState()
    val convertedAmounts by viewModel.convertedAmounts.collectAsState()
    val selectedProfileId by viewModel.selectedProfileId.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val profileAccountKeys by viewModel.profileAccountKeys.collectAsState()
    val accountFilter by viewModel.accountFilter.collectAsState()
    val accountOptions by viewModel.accountOptions.collectAsState()
    val tagFilter by viewModel.tagFilter.collectAsState()
    val availableTags by viewModel.availableTags.collectAsState()
    val linkedSummaryMap by viewModel.linkedSummaryMap.collectAsState()
    val duplicateCountsMap by viewModel.duplicateCountsMap.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsState()
    val context = LocalContext.current

    // Bulk-edit selection (#369)
    val selectedIds by viewModel.selectedIds.collectAsState()
    val selectionTotals by viewModel.selectionTotals.collectAsState()
    val bulkSnack by viewModel.bulkSnack.collectAsState()
    val selectionMode = selectedIds.isNotEmpty()
    var showBulkCategorySheet by remember { mutableStateOf(false) }
    var showBulkGroupSheet by remember { mutableStateOf(false) }
    val groups by viewModel.groups.collectAsState()

    // Self-transfer suggestions (#385): map of txn-id → partner-id.
    val transferPartnerOf by viewModel.suggestedTransferPartnerOf.collectAsState()

    val splitTransactionIds by viewModel.splitTransactionIds.collectAsStateWithLifecycle()
    var pendingSplitEditTx by remember { mutableStateOf<TransactionEntity?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showExportDialog by remember { mutableStateOf(false) }
    // Holds the id of the transaction whose category is being quick-edited via
    // swipe. Stored as Long? (not TransactionEntity?) so it survives rotation
    // without making the entity Parcelable; we look up the live row from the
    // current list when rendering the sheet.
    var pendingCategoryEditId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingTypeEditId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingTypeChangeTxId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingTypeChangeTargetName by rememberSaveable { mutableStateOf<String?>(null) }
    var showPendingTypeSplitSheet by rememberSaveable { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) } // Menu doesn't need saving
    var showDateRangePicker by rememberSaveable { mutableStateOf(false) }

    // Focus management for search field
    val searchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val view = LocalView.current

    val primaryVisibleCurrency = availableCurrencies.firstOrNull() ?: selectedCurrency
    val hasCurrencyFilter = !isUnifiedMode &&
            availableCurrencies.size > 1 &&
            !selectedCurrency.equals(primaryVisibleCurrency, ignoreCase = true)
    
    val defaultPeriod by viewModel.defaultPeriod.collectAsStateWithLifecycle()
    val defaultTypes by viewModel.defaultTypes.collectAsStateWithLifecycle()
    val defaultCategories by viewModel.defaultCategories.collectAsStateWithLifecycle()
    val defaultAccounts by viewModel.defaultAccounts.collectAsStateWithLifecycle()
    val defaultTags by viewModel.defaultTags.collectAsStateWithLifecycle()
    val transactionTagsMap by viewModel.transactionTagsMap.collectAsStateWithLifecycle()

    val isAllTypesSelected = typesFilter.isEmpty() || TransactionTypeFilter.ALL in typesFilter
    val isAllTypesDefault = defaultTypes.isEmpty() || TransactionTypeFilter.ALL in defaultTypes
    val isTypesDefault = if (isAllTypesSelected) isAllTypesDefault else (!isAllTypesDefault && typesFilter == defaultTypes)

    // Check if any filter is active (for showing "Clear" and "Set as Default" buttons)
    val hasAnyActiveFilter = searchQuery.isNotEmpty() ||
        selectedPeriod != defaultPeriod ||
        categoryFilter != null ||
        (categoriesFilter?.toSet() ?: emptySet()) != defaultCategories ||
        !isTypesDefault ||
        selectedProfileId != null ||
        (accountsFilter ?: emptySet()) != defaultAccounts ||
        (tagsFilter ?: emptySet()) != defaultTags ||
        hasCurrencyFilter ||
        customDateRange != null

    // Remember scroll position across navigation
    val listState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState()
    }
    val collapseThresholdPx = with(density) { 16.dp.roundToPx() }
    var collapseTransactionHeader by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.transactions.size) {
        if (uiState.transactions.isEmpty()) {
            collapseTransactionHeader = false
        }
    }
    // Drive header collapse/expand strictly from actual user scroll deltas rather than
    // reactive `firstVisibleItemScrollOffset > threshold`, so expanding LazyColumn viewport
    // when the filter bar collapses cannot clamp offset back and bounce the 6th row
    // behind the opaque bottom bar.
    val headerNestedScrollConnection = remember(listState, collapseThresholdPx) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (consumed.y < 0f &&
                    (listState.firstVisibleItemIndex > 0 ||
                        listState.firstVisibleItemScrollOffset > collapseThresholdPx)
                ) {
                    collapseTransactionHeader = true
                } else if ((consumed.y > 0f || available.y > 8f) &&
                    listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset <= collapseThresholdPx / 2
                ) {
                    collapseTransactionHeader = false
                }
                return Offset.Zero
            }
        }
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
    
    // Apply initial filters only once when screen is first created
    LaunchedEffect(Unit) {
        viewModel.applyInitialFilters(
            initialCategory,
            initialMerchant,
            initialPeriod,
            initialCurrency,
            initialCustomStartEpochDay,
            initialCustomEndEpochDay,
            initialAccount,
            initialTag,
            initialTransactionType
        )
    }

    // Track if we've already processed these specific nav params
    var processedNavParams by rememberSaveable { mutableStateOf(false) }

    // Apply navigation filters only ONCE when actually navigating (not when returning from detail)
    LaunchedEffect(initialCategory, initialMerchant, initialPeriod, initialCurrency, initialCustomStartEpochDay, initialCustomEndEpochDay, initialAccount, initialTag, initialTransactionType) {
        if (!processedNavParams && (initialCategory != null || initialMerchant != null || initialPeriod != null || initialCurrency != null || initialAccount != null || initialTag != null || initialTransactionType != null)) {
            viewModel.applyNavigationFilters(
                initialCategory,
                initialMerchant,
                initialPeriod,
                initialCurrency,
                initialCustomStartEpochDay,
                initialCustomEndEpochDay,
                initialAccount,
                initialTag,
                initialTransactionType
            )
            processedNavParams = true
        }
    }

    // Apply budget filters when navigating from budget screen
    LaunchedEffect(initialStartDateEpochDay, initialEndDateEpochDay, initialCategories, initialTransactionType) {
        if (initialStartDateEpochDay != null && initialEndDateEpochDay != null) {
            viewModel.applyBudgetFilters(
                startDateEpochDay = initialStartDateEpochDay,
                endDateEpochDay = initialEndDateEpochDay,
                currency = initialCurrency,
                categories = initialCategories,
                transactionType = initialTransactionType
            )
        }
    }
    
    // Handle delete undo snackbar
    val deletedMessage = stringResource(R.string.txn_list_deleted)
    val undoLabel = stringResource(R.string.txn_list_undo)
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
    
    // Focus search field if requested
    // Once per visit: a rotation or theme change restarts this effect, and must not reopen the keyboard (#1685).
    var searchFocusRequested by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(focusSearch) {
        if (focusSearch && !searchFocusRequested) {
            searchFocusRequested = true
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }
    
    // Clear snackbar when navigating away
    DisposableEffect(Unit) {
        onDispose {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    // Scroll behaviors for collapsible TopAppBar
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    // When the app bottom nav is overlaid on this screen (#635), it sits over an
    // 80.dp strip the Scaffold inset here doesn't know about, so the list + FAB
    // stack need matching bottom clearance (whether or not a back arrow shows).
    val bottomBarClearance = if (reserveBottomBarSpace) Dimensions.Component.bottomBarHeight else 0.dp

    // As a tab under the floating nav bar, Add docks beside the bar and Export
    // moves to the top bar instead of a FAB stack.
    val navDock = if (reserveBottomBarSpace) LocalNavDock.current else null
    if (navDock != null) {
        DockNavAction(
            NavDockAction(
                icon = Icons.Default.Add,
                contentDescription = stringResource(R.string.txn_list_add_transaction),
                onClick = onAddTransactionClick
            )
        )
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        // With no FAB to lift it, clear the overlaid floating nav bar instead.
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = if (navDock != null) bottomBarClearance else 0.dp)
            )
        },
        topBar = {
            if (selectionMode) {
                // Contextual top bar for bulk-edit (#369): close left, count as title,
                // Change Category + Delete on the right.
                CustomTitleTopAppBar(
                    scrollBehaviorSmall = scrollBehaviorSmall,
                    scrollBehaviorLarge = scrollBehaviorLarge,
                    title = stringResource(R.string.txn_list_selected_count, selectedIds.size),
                    hasBackButton = true,
                    navigationContent = {
                        IconButton(onClick = { viewModel.clearSelection() }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.txn_list_exit_selection))
                        }
                    },
                    actionContent = {
                        // Wrap explicitly in a Row so both action IconButtons render
                        // even when the top-bar's actions slot is constrained.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Link exactly two selected rows as a transfer — the
                            // manual counterpart to the auto-detected chip (#614),
                            // covering pairs the detector misses (fees, wide gaps).
                            if (selectedIds.size == 2) {
                                IconButton(onClick = { viewModel.bulkMarkAsTransfer() }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(
                                        Icons.Default.SwapHoriz,
                                        contentDescription = stringResource(R.string.txn_list_mark_as_transfer)
                                    )
                                }
                            }
                            IconButton(onClick = { showBulkCategorySheet = true }, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.Category, contentDescription = stringResource(R.string.txn_list_change_category))
                            }
                            IconButton(onClick = { showBulkGroupSheet = true }, shapes = IconButtonDefaults.shapes()) {
                                Icon(
                                    Icons.AutoMirrored.Filled.PlaylistAdd,
                                    contentDescription = stringResource(R.string.txn_list_add_to_group)
                                )
                            }
                            IconButton(onClick = { viewModel.bulkDelete() }, shapes = IconButtonDefaults.shapes()) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.txn_list_delete_selected),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    },
                    hazeState = hazeState
                )
            } else {
                CustomTitleTopAppBar(
                    scrollBehaviorSmall = scrollBehaviorSmall,
                    scrollBehaviorLarge = scrollBehaviorLarge,
                    title = stringResource(R.string.txn_list_title),
                    titleTrailingContent = {
                        val isPrivacyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
                        if (isIncomeHiddenByDefault) {
                            com.pennywiseai.tracker.ui.components.PrivacyLockIconButton(
                                isLocked = isPrivacyLocked,
                                onLock = { com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked = false },
                                onUnlock = {
                                    (context as? androidx.fragment.app.FragmentActivity)?.let { act ->
                                        viewModel.unlockIncome(act)
                                    }
                                },
                                onLongClick = onNavigateToSecuritySettings
                            )
                        }
                    },
                    hasBackButton = showBackButton,
                    navigationContent = {
                        IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.txn_list_back)
                            )
                        }
                    },
                    actionContent = {
                        if (navDock != null && uiState.transactions.isNotEmpty()) {
                            IconButton(onClick = { showExportDialog = true }, shapes = IconButtonDefaults.shapes()) {
                                Icon(
                                    imageVector = Icons.Default.FileDownload,
                                    contentDescription = stringResource(R.string.txn_list_export_csv)
                                )
                            }
                        }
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
        },
        floatingActionButton = {
            if (navDock == null) {
                val toggleNavBarStyle = com.pennywiseai.tracker.ui.components.LocalToggleNavBarStyle.current
                val fabSwipeThresholdPx = with(LocalDensity.current) { 36.dp.toPx() }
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
                    modifier = Modifier.padding(bottom = bottomBarClearance),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    // Export FAB (only show if transactions exist)
                    if (uiState.transactions.isNotEmpty()) {
                        SmallFloatingActionButton(
                            onClick = { showExportDialog = true },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = fabSwipeDownModifier
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileDownload,
                                contentDescription = stringResource(R.string.txn_list_export_csv),
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                        }
                    }

                    // Add Transaction FAB (consistent with Home screen)
                    SmallFloatingActionButton(
                        onClick = onAddTransactionClick,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = fabSwipeDownModifier
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.txn_list_add_transaction)
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .padding(top = paddingValues.calculateTopPadding())
                .nestedScroll(headerNestedScrollConnection)
        ) {
        TransactionFilterHeader(
            searchQuery = searchQuery,
            selectedPeriod = selectedPeriod,
            customRangeLabel = customRangeLabel,
            periodChipLabel = periodChipLabel,
            timePeriods = timePeriods,
            onPeriodSelected = { period ->
                if (period == TimePeriod.CUSTOM) {
                    showDateRangePicker = true
                } else {
                    viewModel.selectPeriod(period)
                }
            },
            typesFilter = typesFilter,
            onToggleType = { typeFilter ->
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.toggleType(typeFilter)
            },
            onClearTypes = {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.clearTypeFilter()
            },
            availableCategories = availableCategories,
            selectedCategories = categoriesFilter?.toSet() ?: categoryFilter?.let { setOf(it) },
            onToggleCategory = { category ->
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.toggleCategory(category)
            },
            onClearCategories = {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.clearCategoriesFilter()
                viewModel.clearCategoryFilter()
            },
            availableTags = availableTags,
            selectedTags = tagsFilter,
            onToggleTag = { tag ->
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.toggleTag(tag)
            },
            onClearTags = {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.clearTagFilter()
            },
            accountOptions = accountOptions,
            selectedAccounts = accountsFilter,
            onToggleAccount = { accountKey ->
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.toggleAccount(accountKey)
            },
            onClearAccounts = {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.clearAccountFilter()
            },
            profiles = profiles,
            selectedProfileId = selectedProfileId,
            onProfileSelected = { profileId ->
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                viewModel.setSelectedProfile(profileId)
            },
            hasAnyActiveFilter = hasAnyActiveFilter,
            showSortMenu = showSortMenu,
            collapsed = collapseTransactionHeader,
            sortOption = sortOption,
            onSearchQueryChange = viewModel::updateSearchQuery,
            onSortClick = { showSortMenu = true },
            onSortDismiss = { showSortMenu = false },
            onSortSelected = { option ->
                viewModel.setSortOption(option)
                showSortMenu = false
            },
            onResetFilters = viewModel::resetFilters,
            onSaveFiltersAsDefault = viewModel::saveFiltersAsDefault,
            onNavigateToAppearanceSetting = onNavigateToAppearanceSetting,
            focusRequester = searchFocusRequester,
            defaultPeriod = defaultPeriod,
            defaultTypes = defaultTypes,
            defaultCategories = defaultCategories,
            defaultTags = defaultTags,
            defaultAccounts = defaultAccounts,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.sm)
        )
        
        // Transaction List
        when {
            uiState.isLoading -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = Dimensions.Padding.content,
                        end = Dimensions.Padding.content,
                        top = Spacing.md,
                        bottom = paddingValues.calculateBottomPadding() + bottomBarClearance + Spacing.md
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    item {
                        TransactionTotalsCard(
                            income = filteredTotals.income,
                            expenses = filteredTotals.expenses,
                            netBalance = filteredTotals.netBalance,
                            currency = selectedCurrency,
                            availableCurrencies = availableCurrencies,
                            onCurrencySelected = { viewModel.selectCurrency(it) },
                            isUnifiedMode = isUnifiedMode,
                            isLoading = true,
                            isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                            onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                            modifier = Modifier.padding(bottom = Spacing.sm)
                        )
                    }
                    items(8) {
                        TransactionItemSkeleton()
                    }
                }
            }
            uiState.transactions.isEmpty() -> {
                EmptyTransactionsState(
                    searchQuery = searchQuery,
                    selectedPeriod = selectedPeriod,
                    onAddClick = onAddTransactionClick
                )
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().overScrollVertical(),
                    contentPadding = PaddingValues(
                        start = Dimensions.Padding.content,
                        end = Dimensions.Padding.content,
                        top = Spacing.md,
                        bottom = paddingValues.calculateBottomPadding() + bottomBarClearance + Spacing.md
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap),
                    flingBehavior = rememberOverscrollFlingBehavior { listState }
                ) {
                    stickyHeader(contentType = "totals") {
                        Surface(
                            // Match the Scaffold's `background` so AMOLED-style
                            // themes (true-black bg + tinted surface) don't paint
                            // a visible slab behind the sticky totals card.
                            color = MaterialTheme.colorScheme.background,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // In selection mode the sticky card shows the totals of
                            // just the selected rows (#634); otherwise the filtered-list
                            // totals. The fourth tile is picked by [extraTotalFor].
                            val cardTotals = if (selectionMode) selectionTotals else filteredTotals
                            TransactionTotalsCard(
                                income = cardTotals.income,
                                expenses = cardTotals.expenses,
                                netBalance = cardTotals.netBalance,
                                extra = extraTotalFor(cardTotals, transactionTypeFilter, selectionMode),
                                title = if (selectionMode) {
                                    stringResource(R.string.txn_list_selected_count, selectedIds.size)
                                } else {
                                    null
                                },
                                currency = selectedCurrency,
                                availableCurrencies = availableCurrencies,
                                onCurrencySelected = { viewModel.selectCurrency(it) },
                                isUnifiedMode = isUnifiedMode,
                                isLoading = uiState.isLoading,
                                isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                                onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                                modifier = Modifier.padding(bottom = Spacing.sm)
                            )
                        }
                    }

                    // Show info banner when viewing budget transactions
                    if (categoriesFromBudget) {
                        item(contentType = "budgetNotice") {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = Spacing.sm)
                            ) {
                                Row(
                                    modifier = Modifier.padding(Spacing.sm),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = null,
                                        modifier = Modifier.size(Dimensions.Icon.small),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    Text(
                                        text = stringResource(R.string.txn_list_budget_split_notice),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }
                    }

                    // Iterate through date groups in order
                    listOf(
                        DateGroup.TODAY,
                        DateGroup.YESTERDAY,
                        DateGroup.THIS_WEEK,
                        DateGroup.EARLIER
                    ).forEach { dateGroup ->
                        uiState.groupedTransactions[dateGroup]?.let { transactions ->
                            // Date group header
                            val headerContent: @Composable LazyItemScope.(Int) -> Unit = { _ ->
                                TransactionDateHeader(title = stringResource(dateGroup.labelRes))
                            }
                            stickyHeader(contentType = "dateHeader", content = headerContent)
                            
                            // Transactions in this group
                            itemsIndexed(
                                items = transactions,
                                key = { _, transaction -> transaction.id },
                                contentType = { _, _ -> "transaction" }
                            ) { index, transaction ->
                                val isSelected = transaction.id in selectedIds
                                // Selected highlight via the Card's container colour — the prior
                                // Modifier.background on a wrapping Box was painted *under* the
                                // Card and was completely covered by the Card's own surface, so
                                // selection had no visible effect.
                                val rowContainerColor = if (isSelected)
                                    MaterialTheme.colorScheme.primaryContainer
                                else null

                                // Long-press now lives on TransactionItem's own
                                // gesture surface (Material combinedClickable),
                                // which cooperates with the parent SwipeToDismissBox
                                // — fixes bulk-edit not firing in nested gesture
                                // contexts.
                                val longPressToggle = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    viewModel.toggleSelection(transaction.id)
                                }
                                val isSplit = splitTransactionIds.contains(transaction.id)
                                if (selectionMode) {
                                    com.pennywiseai.tracker.ui.components.cards.TransactionItem(
                                        transaction = transaction,
                                        tags = transactionTagsMap[transaction.id].orEmpty(),
                                        showDate = dateGroup == DateGroup.THIS_WEEK || dateGroup == DateGroup.EARLIER,
                                        listItemPosition = ListItemPosition.from(index, transactions.size),
                                        convertedAmount = convertedAmounts[transaction.id],
                                        displayCurrency = if (isUnifiedMode) selectedCurrency else null,
                                        profileAccountKeys = profileAccountKeys,
                                        linkedSummary = linkedSummaryMap[transaction.id],
                                        isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                                        onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                                        isSplit = isSplit,
                                        duplicateCount = duplicateCountsMap[transaction.id] ?: 0,
                                        onSplitClick = { pendingSplitEditTx = it },
                                        onClick = { viewModel.toggleSelection(transaction.id) },
                                        onLongClick = longPressToggle,
                                        containerColor = rowContainerColor
                                    )
                                } else {
                                    Column {
                                        SwipeToEditCategory(
                                            transaction = transaction,
                                            enabled = true,
                                            onRequestEdit = { pendingTypeEditId = it.id }
                                        ) {
                                            com.pennywiseai.tracker.ui.components.cards.TransactionItem(
                                                transaction = transaction,
                                                tags = transactionTagsMap[transaction.id].orEmpty(),
                                                showDate = dateGroup == DateGroup.THIS_WEEK || dateGroup == DateGroup.EARLIER,
                                                listItemPosition = ListItemPosition.from(index, transactions.size),
                                                convertedAmount = convertedAmounts[transaction.id],
                                                displayCurrency = if (isUnifiedMode) selectedCurrency else null,
                                                profileAccountKeys = profileAccountKeys,
                                                linkedSummary = linkedSummaryMap[transaction.id],
                                                isIncomeHiddenByDefault = isIncomeHiddenByDefault,
                                                onUnlockIncome = { (context as? androidx.fragment.app.FragmentActivity)?.let { act -> viewModel.unlockIncome(act) } },
                                                isSplit = isSplit,
                                                duplicateCount = duplicateCountsMap[transaction.id] ?: 0,
                                                onSplitClick = { pendingSplitEditTx = it },
                                                onClick = { onTransactionClick(transaction.id) },
                                                onCategoryClick = {
                                                    if (it.transactionType != TransactionType.TRANSFER) {
                                                        pendingCategoryEditId = it.id
                                                    }
                                                },
                                                onLongClick = longPressToggle
                                            )
                                        }
                                        // Self-transfer suggestion (#385): show the affordance on
                                        // the EXPENSE row only so each pair surfaces once.
                                        val partnerId = transferPartnerOf[transaction.id]
                                        if (partnerId != null &&
                                            transaction.transactionType == TransactionType.EXPENSE
                                        ) {
                                            AssistChip(
                                                onClick = { viewModel.markPairAsTransfer(transaction.id, partnerId) },
                                                label = { Text(stringResource(R.string.txn_list_mark_as_transfer)) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Default.SwapHoriz,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(Dimensions.Icon.small)
                                                    )
                                                },
                                                modifier = Modifier.padding(start = Spacing.sm, top = Spacing.xs)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
    
    // Export Dialog
    if (showExportDialog) {
        ExportTransactionsDialog(
            transactions = uiState.transactions,
            onDismiss = { showExportDialog = false }
        )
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

    // Quick Split Editor Sheet
    pendingSplitEditTx?.let { txn ->
        val splitsFlow = remember(txn.id) { viewModel.observeSplitsForTransaction(txn.id) }
        val rawSplits by splitsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val splitItems = remember(rawSplits) {
            rawSplits.map { com.pennywiseai.tracker.ui.components.SplitItem(id = it.id, category = it.category, amount = it.amount) }
        }
        val availableCats by viewModel.categories.collectAsStateWithLifecycle()
        com.pennywiseai.tracker.ui.components.SplitEditorModalSheet(
            transaction = txn,
            initialSplits = splitItems,
            availableCategories = availableCats.values.toList().forTransactionType(txn.transactionType).map { it.name },
            onSave = { updatedSplits ->
                viewModel.saveSplits(txn.id, updatedSplits)
            },
            onDismiss = { pendingSplitEditTx = null }
        )
    }

    pendingTypeEditId?.let { id ->
        val transaction = uiState.transactions.firstOrNull { it.id == id }
        if (transaction == null) {
            LaunchedEffect(id) { pendingTypeEditId = null }
        } else {
            val isSplit = splitTransactionIds.contains(transaction.id)
            val rawSplits by remember(transaction.id, isSplit) {
                if (isSplit) viewModel.observeSplitsForTransaction(transaction.id)
                else kotlinx.coroutines.flow.flowOf(emptyList())
            }.collectAsStateWithLifecycle(initialValue = null)
            com.pennywiseai.tracker.presentation.transactions.components.TransactionTypePickerSheet(
                currentType = transaction.transactionType,
                onTypeSelected = { newType ->
                    pendingTypeEditId = null
                    if (newType == transaction.transactionType) return@TransactionTypePickerSheet
                    if (newType == TransactionType.TRANSFER) {
                        // Transfer requires no category.
                        viewModel.updateTransactionTypeToTransfer(transaction)
                    } else {
                        val targetCats = categoriesMap.values.toList().forTransactionType(newType).map { it.name }
                        val currentSplits = rawSplits.orEmpty()
                        val isSupported = if (isSplit) {
                            rawSplits != null && currentSplits.isNotEmpty() && currentSplits.all { it.category in targetCats }
                        } else {
                            transaction.category in targetCats
                        }
                        if (isSupported) {
                            viewModel.updateTransactionTypePreservingCategoryOrSplits(transaction, newType)
                        } else {
                            // Hold type change until user selects a valid category/split; dismissing aborts it.
                            pendingTypeChangeTxId = transaction.id
                            pendingTypeChangeTargetName = newType.name
                        }
                    }
                },
                onDismiss = { pendingTypeEditId = null }
            )
        }
    }

    val pendingTypeTarget = pendingTypeChangeTargetName?.let { runCatching { TransactionType.valueOf(it) }.getOrNull() }
    val pendingTypeChangeTxn = pendingTypeChangeTxId?.let { id -> uiState.transactions.firstOrNull { it.id == id } }
    if (pendingTypeChangeTxId != null && (pendingTypeChangeTxn == null || pendingTypeTarget == null)) {
        LaunchedEffect(pendingTypeChangeTxId, pendingTypeChangeTargetName) {
            pendingTypeChangeTxId = null
            pendingTypeChangeTargetName = null
            showPendingTypeSplitSheet = false
        }
    } else if (pendingTypeChangeTxn != null && pendingTypeTarget != null && !showPendingTypeSplitSheet) {
        val candidateCategories = categoriesMap.values.toList().forTransactionType(pendingTypeTarget)
        QuickCategoryPickerSheet(
            currentCategory = "",
            categories = candidateCategories,
            onCategorySelected = { },
            autoApplyMerchant = pendingTypeChangeTxn.merchantName,
            onCategorySelectedWithAutoApply = { newCat, autoApply ->
                viewModel.updateTransactionTypeWithCategory(pendingTypeChangeTxn, pendingTypeTarget, newCat, autoApply)
                pendingTypeChangeTxId = null
                pendingTypeChangeTargetName = null
            },
            onSplitSelected = {
                showPendingTypeSplitSheet = true
            },
            isSplit = false,
            onDismiss = {
                pendingTypeChangeTxId = null
                pendingTypeChangeTargetName = null
            }
        )
    } else if (pendingTypeChangeTxn != null && pendingTypeTarget != null && showPendingTypeSplitSheet) {
        val candidateCategoryNames = categoriesMap.values.toList().forTransactionType(pendingTypeTarget).map { it.name }
        val firstCat = candidateCategoryNames.firstOrNull() ?: ""
        val secondCat = candidateCategoryNames.firstOrNull { it != firstCat } ?: firstCat
        val half = (pendingTypeChangeTxn.amount / java.math.BigDecimal(2)).setScale(2, java.math.RoundingMode.HALF_UP)
        val remaining = pendingTypeChangeTxn.amount - half
        val initialProposedSplits = listOf(
            com.pennywiseai.tracker.ui.components.SplitItem(id = 0, category = firstCat, amount = half),
            com.pennywiseai.tracker.ui.components.SplitItem(id = 0, category = secondCat, amount = remaining)
        )
        com.pennywiseai.tracker.ui.components.SplitEditorModalSheet(
            transaction = pendingTypeChangeTxn,
            initialSplits = initialProposedSplits,
            availableCategories = candidateCategoryNames,
            onSave = { updatedSplits ->
                viewModel.updateTransactionTypeWithSplits(pendingTypeChangeTxn, pendingTypeTarget, updatedSplits, firstCat)
                showPendingTypeSplitSheet = false
                pendingTypeChangeTxId = null
                pendingTypeChangeTargetName = null
            },
            onDismiss = {
                showPendingTypeSplitSheet = false
                pendingTypeChangeTxId = null
                pendingTypeChangeTargetName = null
            }
        )
    }

    pendingCategoryEditId?.let { id ->
        val transaction = uiState.transactions.firstOrNull { it.id == id }
        if (transaction == null) {
            // Row vanished (e.g. deleted via another path while sheet was open).
            // Drop the pending edit so we don't keep an orphan sheet alive.
            LaunchedEffect(id) { pendingCategoryEditId = null }
        } else {
            val isSplit = splitTransactionIds.contains(transaction.id)
            QuickCategoryPickerSheet(
                transaction = transaction,
                categories = categoriesMap.values.toList().forTransactionType(transaction.transactionType),
                onCategorySelected = { name, autoApply ->
                    viewModel.updateCategory(transaction, name, autoApply)
                    pendingCategoryEditId = null
                },
                onSplitSelected = {
                    val txnToSplit = transaction
                    pendingCategoryEditId = null
                    pendingSplitEditTx = txnToSplit
                },
                isSplit = isSplit,
                onDismiss = { pendingCategoryEditId = null }
            )
        }
    }

    // Bulk category picker (#369). If every selected row already shares a
    // category, mark it; otherwise pass a "(multiple)" sentinel so nothing is
    // pre-checked.
    if (showBulkCategorySheet && selectedIds.isNotEmpty()) {
        val selectedTxns = uiState.transactions.filter { it.id in selectedIds }
        val commonCategory = selectedTxns.map { it.category }.distinct().singleOrNull()
        QuickCategoryPickerSheet(
            currentCategory = commonCategory ?: "(multiple)",
            categories = categoriesMap.values.toList(),
            onCategorySelected = { name ->
                viewModel.bulkUpdateCategory(name)
                showBulkCategorySheet = false
            },
            onDismiss = { showBulkCategorySheet = false }
        )
    }

    // Bulk add-to-group picker (#506): add every selected row to an existing
    // group or a brand-new one in a single action.
    if (showBulkGroupSheet && selectedIds.isNotEmpty()) {
        BulkGroupPickerSheet(
            selectedCount = selectedIds.size,
            groups = groups,
            onGroupSelected = { group ->
                viewModel.bulkAddToGroup(group.id, group.name)
                showBulkGroupSheet = false
            },
            onCreateGroup = { name ->
                viewModel.bulkCreateGroupAndAdd(name)
                showBulkGroupSheet = false
            },
            onDismiss = { showBulkGroupSheet = false }
        )
    }

    // Bulk action snackbar with Undo (#369).
    val bulkSnackText = bulkSnack?.message?.asString()
    LaunchedEffect(bulkSnack) {
        bulkSnack?.let { snack ->
            val result = snackbarHostState.showSnackbar(
                message = bulkSnackText.orEmpty(),
                actionLabel = snack.undo?.let { undoLabel },
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) snack.undo?.invoke()
            viewModel.consumeBulkSnack()
        }
    }

    // Hardware back exits selection mode instead of leaving the screen.
    BackHandler(enabled = selectionMode) {
        viewModel.clearSelection()
    }
}

/**
 * Bulk "Add to group" picker (#506). Lists existing groups (tap to add all
 * selected transactions) and a "Create new group" affordance. Unlike the
 * single-transaction [GroupBottomSheet], there is no "current group" — the
 * selection can span rows in different groups, so adding simply moves them all
 * to the chosen group.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BulkGroupPickerSheet(
    selectedCount: Int,
    groups: List<TransactionGroupEntity>,
    onGroupSelected: (TransactionGroupEntity) -> Unit,
    onCreateGroup: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var showCreateField by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.Padding.content)
                .padding(bottom = Dimensions.Padding.content)
        ) {
            Text(
                text = stringResource(R.string.txn_list_bulk_group_title, selectedCount),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            if (groups.isNotEmpty()) {
                // Cap the list height and let it scroll so a long group list
                // doesn't push "Create new group" off the bottom of the sheet.
                Column(
                    modifier = Modifier
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    groups.forEach { group ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onGroupSelected(group) }
                                .padding(vertical = Spacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(Spacing.sm))
            }

            if (showCreateField) {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    label = { Text(stringResource(R.string.txn_list_group_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (newGroupName.isNotBlank()) {
                                onCreateGroup(newGroupName.trim())
                            }
                        }
                    ),
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (newGroupName.isNotBlank()) {
                                    onCreateGroup(newGroupName.trim())
                                }
                            },
                            enabled = newGroupName.isNotBlank(),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Check, contentDescription = stringResource(R.string.txn_list_group_create))
                        }
                    }
                )
            } else {
                TextButton(
                    onClick = { showCreateField = true },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.txn_list_group_create_new))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToEditCategory(
    transaction: TransactionEntity,
    enabled: Boolean = true,
    onRequestEdit: (TransactionEntity) -> Unit,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // Not rememberSaveable: a restored row must start at rest, or onDismiss re-fires.
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val dismissState = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    // M3 re-runs onDismiss whenever the lambda changes while dismissed, so keep it stable.
    val currentTransaction by rememberUpdatedState(transaction)
    val currentOnRequestEdit by rememberUpdatedState(onRequestEdit)
    val onDismiss = remember {
        { _: SwipeToDismissBoxValue ->
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            currentOnRequestEdit(currentTransaction)
            scope.launch { dismissState.reset() }
            Unit
        }
    }
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = enabled,
        // The swipe is purely a gesture trigger: fire the edit, then animate back to rest.
        onDismiss = onDismiss,
        backgroundContent = {
            val color by animateColorAsState(
                when (dismissState.targetValue) {
                    SwipeToDismissBoxValue.EndToStart ->
                        MaterialTheme.colorScheme.secondaryContainer
                    else -> Color.Transparent
                },
                label = "swipe_edit_background"
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(color)
                    .padding(horizontal = Dimensions.Padding.content),
                contentAlignment = Alignment.CenterEnd
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(Spacing.sm))
                    Text(
                        text = stringResource(R.string.txn_list_change_type),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        },
        content = { content() }
    )
}

@Composable
private fun TransactionDateHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    // Fade the sticky date header into a transparent base so scrolling content
    // looks like it's passing under the label. Use `background` (the Scaffold
    // surface) instead of `surface`, otherwise an AMOLED-style theme — where
    // `background` is true-black but `surface` is tinted — paints a visible
    // dark slab behind every date header.
    val pageBg = MaterialTheme.colorScheme.background
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(
                        pageBg,
                        pageBg,
                        pageBg.copy(alpha = 0.92f),
                        pageBg.copy(alpha = 0f)
                    )
                )
            )
            .padding(top = Spacing.md, bottom = Spacing.sm)
    ) {
        Spacer(
            modifier = Modifier
                .width(DATE_MARKER_WIDTH)
                .height(DATE_MARKER_HEIGHT)
                .background(
                    color = MaterialTheme.colorScheme.tertiary,
                    shape = CircleShape
                )
        )
        SectionHeaderV2(
            title = title,
            modifier = Modifier.weight(1f),
            // The Row already supplies the gap above; a second inset here
            // would push the marker out of line with the title.
            topSpacing = Spacing.none
        )
    }
}

@Composable
private fun TransactionFilterHeader(
    searchQuery: String,
    selectedPeriod: TimePeriod,
    customRangeLabel: String?,
    periodChipLabel: String,
    timePeriods: List<TimePeriod>,
    onPeriodSelected: (TimePeriod) -> Unit,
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
    hasAnyActiveFilter: Boolean,
    showSortMenu: Boolean,
    collapsed: Boolean,
    sortOption: SortOption,
    onSearchQueryChange: (String) -> Unit,
    onSortClick: () -> Unit,
    onSortDismiss: () -> Unit,
    onSortSelected: (SortOption) -> Unit,
    onResetFilters: () -> Unit,
    onSaveFiltersAsDefault: () -> Unit = {},
    onNavigateToAppearanceSetting: ((String) -> Unit)? = null,
    focusRequester: FocusRequester,
    defaultPeriod: TimePeriod = TimePeriod.THIS_MONTH,
    defaultTypes: Set<TransactionTypeFilter> = emptySet(),
    defaultCategories: Set<String> = emptySet(),
    defaultTags: Set<String> = emptySet(),
    defaultAccounts: Set<String> = emptySet(),
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.Padding.content),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TransactionSearchBar(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                categoryFilter = null,
                focusRequester = focusRequester,
                trailingContent = {
                    Box {
                        IconButton(onClick = onSortClick, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = stringResource(R.string.txn_list_more_options),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = onSortDismiss,
                            shape = MaterialTheme.shapes.large
                        ) {
                            SortOption.entries.forEachIndexed { index, option ->
                                SelectableDropdownMenuItem(
                                    selected = sortOption == option,
                                    text = { Text(stringResource(option.labelRes)) },
                                    shapes = MenuDefaults.itemShape(index, SortOption.entries.size),
                                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Sort,
                                            contentDescription = null
                                        )
                                    },
                                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                                    onClick = { onSortSelected(option) }
                                )
                            }
                            if (hasAnyActiveFilter) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.txn_list_clear_filters)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        onResetFilters()
                                        onSortDismiss()
                                    }
                                )
                            }
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        AnimatedVisibility(
            visible = !collapsed,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
        ) {
            val filterListState = rememberLazyListState()
            var openMenuKey by remember { mutableStateOf<String?>(null) }
            val isAnyMenuOpen = openMenuKey != null
            var showActionChips by remember { mutableStateOf(false) }
            var wasShowingActionChips by remember { mutableStateOf(false) }

            LaunchedEffect(isAnyMenuOpen, hasAnyActiveFilter) {
                if (!isAnyMenuOpen) {
                    showActionChips = hasAnyActiveFilter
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

            FilterRowWithScrollIndicators(
                state = filterListState,
                hasActionChips = showActionChips,
                modifier = Modifier.fillMaxWidth(),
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

                item {
                    PeriodFilterChip(
                        selectedPeriod = selectedPeriod,
                        periodChipLabel = periodChipLabel,
                        timePeriods = timePeriods,
                        onPeriodSelected = onPeriodSelected,
                        defaultPeriod = defaultPeriod,
                        hasCustomRange = customRangeLabel != null,
                        onMenuToggle = { open -> openMenuKey = if (open) "period" else null }
                    )
                }

                item {
                    TransactionTypeFilterChip(
                        selectedTypes = typesFilter,
                        onToggleType = onToggleType,
                        onClearTypes = onClearTypes,
                        defaultTypes = defaultTypes,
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
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransactionSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    categoryFilter: String? = null,
    focusRequester: FocusRequester? = null,
    trailingContent: @Composable (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val textColor = MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = modifier.height(Dimensions.Component.minTouchTarget),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = Spacing.md, end = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = stringResource(R.string.txn_list_search),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Dimensions.Icon.medium)
            )
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .weight(1f)
                    .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = if (categoryFilter != null) stringResource(R.string.txn_list_search_in_category, categoryLabel(categoryFilter))
                                else stringResource(R.string.txn_list_search_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                }
            )
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = stringResource(R.string.txn_list_clear_search),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            trailingContent?.invoke()
        }
    }
}


@Composable
private fun EmptyTransactionsState(
    searchQuery: String,
    selectedPeriod: TimePeriod,
    onAddClick: () -> Unit = {}
) {
    val headline = when {
        searchQuery.isNotEmpty() -> stringResource(R.string.txn_list_empty_no_results, searchQuery)
        selectedPeriod != TimePeriod.ALL -> stringResource(R.string.txn_list_empty_period, selectedPeriod.label.lowercase())
        else -> stringResource(R.string.txn_list_empty_title)
    }
    val description = when {
        searchQuery.isNotEmpty() -> stringResource(R.string.txn_list_empty_search_hint)
        selectedPeriod != TimePeriod.ALL -> stringResource(R.string.txn_list_empty_period_hint)
        else -> stringResource(R.string.txn_list_empty_hint)
    }
    val actionLabel = if (searchQuery.isEmpty() && selectedPeriod == TimePeriod.ALL) stringResource(R.string.txn_list_add_transaction) else null
    val onAction = if (actionLabel != null) onAddClick else null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(Dimensions.Padding.content),
        contentAlignment = Alignment.Center
    ) {
        PennyWiseEmptyState(
            icon = Icons.AutoMirrored.Filled.ReceiptLong,
            headline = headline,
            description = description,
            actionLabel = actionLabel,
            onAction = onAction
        )
    }
}

/** Width of the tertiary-coloured marker beside a sticky date header. */
private val DATE_MARKER_WIDTH = Spacing.xs

/** Height of that marker — set to the cap height of the header text so the two
 *  read as one unit rather than a bar next to a label. */
private val DATE_MARKER_HEIGHT = Spacing.md + Spacing.xxs

/** "All categories", one name, "All except X, Y", or "N categories" (#786). */
@Composable
private fun categoryFilterLabel(
    single: String?,
    selected: List<String>?,
    available: List<String>
): String? {
    if (single != null) return categoryLabel(single)
    if (selected == null) return null
    val excluded = available - selected.toSet()
    return when {
        selected.size == 1 -> categoryLabel(selected.first())
        excluded.size in 1..2 && selected.size >= 2 -> stringResource(R.string.txn_list_categories_all_except, excluded.map { categoryLabel(it) }.joinToString(", "))
        else -> pluralStringResource(R.plurals.txn_list_categories_count, selected.size, selected.size)
    }
}
