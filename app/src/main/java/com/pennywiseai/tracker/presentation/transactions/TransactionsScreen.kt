package com.pennywiseai.tracker.presentation.transactions

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.BudgetScope
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.MissingAccounts
import com.pennywiseai.tracker.domain.model.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.ExportTransactionsDialog
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.chipLabel
import com.pennywiseai.tracker.presentation.common.filterIcon
import com.pennywiseai.tracker.presentation.common.label
import com.pennywiseai.tracker.presentation.common.leftOutAccountsLabel
import com.pennywiseai.tracker.presentation.common.shortLabel
import com.pennywiseai.tracker.ui.animations.pwCollapse
import com.pennywiseai.tracker.ui.animations.pwExpand
import com.pennywiseai.tracker.ui.components.*
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.OnTabReselect
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.text
import com.pennywiseai.tracker.ui.components.skeleton.TransactionItemSkeleton
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.DateRangeUtils
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * List bottom padding (above [bottomBarClearance]) that lets the last row scroll a
 * full gap clear of the Export + Add stack: the Scaffold's 16dp FAB margin, two
 * small FABs in their 48dp touch-target slots with the gap between, then the gap.
 */
private val TransactionsFabStackClearance =
    Spacing.md + Dimensions.Component.minTouchTarget * 2 + Spacing.sm + Spacing.md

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
    currencyOnly: Boolean = false,
    unifiedCurrencyPinned: Boolean = false,
    // Only initialProfileId's rows (null for all), leaving the selected profile as it is
    profilePinned: Boolean = false,
    initialProfileId: Long? = null,
    // Keeps initialCategory on even where it has no rows
    categoryPinned: Boolean = false,
    // The profile of the row a "More from"/"More in" link came from (see keepRowProfile)
    rowProfileId: Long? = null,
    // A budget's other lines, left out of initialCategory's list where they're its sub-categories (#1425)
    excludedCategories: List<String> = emptyList(),
    // The accounts or profile a budget is limited to: only the rows it counts
    budgetScope: BudgetScope? = null,
    // Account key / tag carried by an analytics group drill-down (#422)
    initialAccount: String? = null,
    initialLeftOutAccounts: Set<String> = emptySet(),
    initialTag: String? = null,
    initialAlsoTag: String? = null,
    focusSearch: Boolean = false,
    // New parameters for budget navigation
    initialStartDateEpochDay: Long? = null,
    initialEndDateEpochDay: Long? = null,
    initialCategories: String? = null, // Comma-separated category names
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
    onAddTransactionClick: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val splitCounts by viewModel.splitCounts.collectAsStateWithLifecycle()
    val selectedPeriod by viewModel.selectedPeriod.collectAsStateWithLifecycle()
    val categoryFilter by viewModel.categoryFilter.collectAsStateWithLifecycle()
    val categoriesFilter by viewModel.categoriesFilter.collectAsStateWithLifecycle()
    val categoriesFromBudget by viewModel.categoriesFromBudget.collectAsStateWithLifecycle()
    val transactionTypeFilter by viewModel.transactionTypeFilter.collectAsStateWithLifecycle()
    val deletedTransaction by viewModel.deletedTransaction.collectAsStateWithLifecycle()
    val categoriesMap by viewModel.categories.collectAsStateWithLifecycle()
    val mostUsedCategories by viewModel.mostUsedCategories.collectAsStateWithLifecycle()
    val filteredTotals by viewModel.filteredTotals.collectAsStateWithLifecycle()
    val availableCurrencies by viewModel.availableCurrencies.collectAsStateWithLifecycle()
    val selectedCurrency by viewModel.selectedCurrency.collectAsStateWithLifecycle()
    val sortOption by viewModel.sortOption.collectAsStateWithLifecycle()
    val availableCategories by viewModel.availableCategories.collectAsStateWithLifecycle()
    val customDateRange by viewModel.customDateRange.collectAsStateWithLifecycle()
    val budgetCycleStartDay by viewModel.budgetCycleStartDay.collectAsStateWithLifecycle()
    val isUnifiedMode by viewModel.isUnifiedMode.collectAsStateWithLifecycle()
    val convertedAmounts by viewModel.convertedAmounts.collectAsStateWithLifecycle()
    val selectedProfileId by viewModel.selectedProfileId.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val profileAccountKeys by viewModel.profileAccountKeys.collectAsStateWithLifecycle()
    val accountFilter by viewModel.accountFilter.collectAsStateWithLifecycle()
    val leftOutAccounts by viewModel.leftOutAccounts.collectAsStateWithLifecycle()
    val accountOptions by viewModel.accountOptions.collectAsStateWithLifecycle()
    val budgetScopeName by viewModel.budgetScopeName.collectAsStateWithLifecycle()
    val tagFilter by viewModel.tagFilter.collectAsStateWithLifecycle()
    val alsoTagFilter by viewModel.alsoTagFilter.collectAsStateWithLifecycle()
    val availableTags by viewModel.availableTags.collectAsStateWithLifecycle()

    // Bulk-edit selection (#369)
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val selectionTotals by viewModel.selectionTotals.collectAsStateWithLifecycle()
    val bulkSnack by viewModel.bulkSnack.collectAsStateWithLifecycle()
    // Started from the menu with nothing picked yet; picking and then clearing every row ends it too.
    var selecting by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(selectedIds.isNotEmpty()) { if (selectedIds.isNotEmpty()) selecting = false }
    val selectionMode = selecting || selectedIds.isNotEmpty()
    val exitSelection = {
        selecting = false
        viewModel.clearSelection()
    }
    var showBulkCategorySheet by remember { mutableStateOf(false) }
    var showBulkGroupSheet by remember { mutableStateOf(false) }
    val groups by viewModel.groups.collectAsStateWithLifecycle()

    // Self-transfer suggestions (#385): map of txn-id → partner-id.
    val transferPartnerOf by viewModel.suggestedTransferPartnerOf.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showExportDialog by remember { mutableStateOf(false) }
    // Holds the id of the transaction whose category is being quick-edited via
    // swipe. Stored as Long? (not TransactionEntity?) so it survives rotation
    // without making the entity Parcelable; we look up the live row from the
    // current list when rendering the sheet.
    var pendingCategoryEditId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDateRangePicker by rememberSaveable { mutableStateOf(false) }
    var showPeriodMenu by remember { mutableStateOf(false) }
    var showFiltersSheet by rememberSaveable { mutableStateOf(false) }

    // Focus management for search field
    val searchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val view = LocalView.current

    val primaryVisibleCurrency = availableCurrencies.firstOrNull() ?: selectedCurrency
    val hasCurrencyFilter = !isUnifiedMode &&
        availableCurrencies.size > 1 &&
        !selectedCurrency.equals(primaryVisibleCurrency, ignoreCase = true)

    // Check if any filter is active (for showing "Clear all" button)
    val hasAnyActiveFilter = searchQuery.isNotEmpty() ||
        selectedPeriod != TimePeriod.THIS_MONTH ||
        categoryFilter != null ||
        categoriesFilter != null ||
        transactionTypeFilter != TransactionTypeFilter.ALL ||
        selectedProfileId != null ||
        accountFilter != null ||
        leftOutAccounts.isNotEmpty() ||
        budgetScopeName != null ||
        tagFilter != null ||
        hasCurrencyFilter ||
        customDateRange != null

    // Remember scroll position across navigation
    val listState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState()
    }
    OnTabReselect { listState.animateScrollToItem(0) }
    // A new search, filter or order starts at its first row, not under the old scroll position (#1685).
    // Currency isn't here: it settles only once preferences load, which would lose a restored position.
    val listedBy = listOf(
        searchQuery, selectedPeriod, customDateRange, transactionTypeFilter, categoryFilter, categoriesFilter,
        selectedProfileId, accountFilter, leftOutAccounts, tagFilter, alsoTagFilter, budgetScopeName != null, sortOption
    ).toString()
    val resetFilters = {
        viewModel.resetFilters()
        // For a currency alone, which [listedBy] doesn't hold.
        scope.launch { listState.scrollToItem(0) }
        Unit
    }
    var scrolledFor by rememberSaveable { mutableStateOf(listedBy) }
    LaunchedEffect(listedBy) {
        if (listedBy != scrolledFor) {
            scrolledFor = listedBy
            listState.scrollToItem(0)
        }
    }
    // Cache expensive operations
    val timePeriods = remember { TimePeriod.values().toList() }
    val customRangeLabel = remember(customDateRange, AppDates.dateFormatStyle) {
        DateRangeUtils.formatDateRange(customDateRange)
    }
    // Re-read on resume so labels and query bounds agree after midnight.
    val today by viewModel.today.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshDate() }
    val periodLabel = selectedPeriod.label
    val periodChipLabel = remember(selectedPeriod, budgetCycleStartDay, customRangeLabel, periodLabel, today) {
        selectedPeriod.chipLabel(budgetCycleStartDay, customRangeLabel, periodLabel, today)
    }

    // Everything narrowing or reordering the list except the search text, which shows
    // in its own field. Each one is a removable chip under the search field, and their
    // number is the count on the tune button.
    val activeFilters = buildList {
        if (selectedPeriod != TimePeriod.THIS_MONTH || customDateRange != null) {
            add(
                ActiveFilter("period", periodChipLabel, Icons.Default.CalendarMonth) {
                    viewModel.clearCustomDateRange()
                    viewModel.selectPeriod(TimePeriod.THIS_MONTH)
                }
            )
        }
        if (transactionTypeFilter != TransactionTypeFilter.ALL) {
            add(
                ActiveFilter("type", transactionTypeFilter.shortLabel(), transactionTypeFilter.filterIcon()) {
                    viewModel.setTransactionTypeFilter(TransactionTypeFilter.ALL)
                }
            )
        }
        categoryFilterLabel(categoryFilter, categoriesFilter, availableCategories)?.let { label ->
            add(
                ActiveFilter("category", label, Icons.Default.Category, categoryFilter ?: categoriesFilter?.singleOrNull()) {
                    viewModel.clearCategoryFilter()
                    viewModel.clearCategoriesFilter()
                }
            )
        }
        if (selectedProfileId != null) {
            val name = profiles.firstOrNull { it.id == selectedProfileId }?.displayName()
                ?: stringResource(R.string.txn_list_filter_profile)
            add(ActiveFilter("profile", name, Icons.Default.Person, onRemove = viewModel::clearProfileFilter))
        }
        if (accountFilter != null) {
            val label = accountOptions.firstOrNull { it.key == accountFilter }?.label
                ?: stringResource(
                    if (accountFilter == MissingAccounts.FILTER_KEY) R.string.txn_list_filter_no_account else R.string.txn_list_filter_account
                )
            add(ActiveFilter("account", label, Icons.Default.AccountBalanceWallet, onRemove = viewModel::removePickedAccount))
        }
        leftOutAccountsLabel(leftOutAccounts, accountOptions)?.let { label ->
            // Keeps a picked account: an Insights figure can open one with others left out.
            add(ActiveFilter("leftOutAccounts", label, Icons.Default.AccountBalanceWallet) { viewModel.setAccountFilter(accountFilter) })
        }
        budgetScopeName?.let { scopeName ->
            add(ActiveFilter("budgetScope", scopeName.text(), Icons.Default.AccountBalanceWallet, onRemove = viewModel::clearBudgetScope))
        }
        tagFilter?.let { tag ->
            add(ActiveFilter("tag", tag, Icons.Default.Sell) { viewModel.removeTagFilter() })
        }
        alsoTagFilter?.let { tag ->
            add(ActiveFilter("alsoTag", tag, Icons.Default.Sell) { viewModel.removeAlsoTagFilter() })
        }
        if (hasCurrencyFilter) {
            add(
                ActiveFilter("currency", selectedCurrency, Icons.Default.CurrencyExchange) {
                    viewModel.selectCurrency(primaryVisibleCurrency)
                    scope.launch { listState.scrollToItem(0) }
                }
            )
        }
        if (sortOption != SortOption.DATE_NEWEST) {
            add(
                ActiveFilter("sort", stringResource(sortOption.labelRes), Icons.AutoMirrored.Filled.Sort) {
                    viewModel.setSortOption(SortOption.DATE_NEWEST)
                }
            )
        }
    }
    // "November" over the title while it shows this calendar month; the period otherwise.
    val isCalendarMonth = selectedPeriod == TimePeriod.THIS_MONTH && budgetCycleStartDay == 1
    val headerOverline = if (isCalendarMonth) {
        today.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, AppDates.locale())
    } else {
        periodChipLabel
    }
    val spentLabel = if (isCalendarMonth) {
        stringResource(R.string.txn_list_spent_in, today.month.getDisplayName(java.time.format.TextStyle.SHORT_STANDALONE, AppDates.locale()))
    } else {
        stringResource(R.string.txn_list_spent)
    }

    // Apply initial filters only once when screen is first created
    LaunchedEffect(Unit) {
        budgetScope?.let(viewModel::limitToBudget)
        // Before the filters: each one re-filters the list, and the pin isn't a flow that would.
        if (categoryPinned) initialCategory?.let(viewModel::pinCategory)
        viewModel.applyInitialFilters(
            initialCategory,
            initialMerchant,
            initialPeriod,
            initialCurrency,
            initialCustomStartEpochDay,
            initialCustomEndEpochDay,
            initialAccount,
            initialTag,
            initialTransactionType,
            initialAlsoTag,
            initialLeftOutAccounts
        )
        if (currencyOnly || unifiedCurrencyPinned) {
            initialCurrency?.let { viewModel.pinCurrency(it, unified = unifiedCurrencyPinned) }
        }
        if (profilePinned) viewModel.pinProfile(initialProfileId)
        rowProfileId?.let(viewModel::keepRowProfile)
        initialCategory?.let { viewModel.leaveOutOf(it, excludedCategories) }
    }

    // Track if we've already processed these specific nav params
    var processedNavParams by rememberSaveable { mutableStateOf(false) }

    // Apply navigation filters only ONCE when actually navigating (not when returning from detail)
    LaunchedEffect(initialCategory, initialMerchant, initialPeriod, initialCurrency, initialCustomStartEpochDay, initialCustomEndEpochDay, initialAccount, initialTag, initialAlsoTag, initialTransactionType) {
        if (!processedNavParams && (initialCategory != null || initialMerchant != null || initialPeriod != null || initialCurrency != null || initialAccount != null || initialTag != null)) {
            viewModel.applyNavigationFilters(
                initialCategory,
                initialMerchant,
                initialPeriod,
                initialCurrency,
                initialCustomStartEpochDay,
                initialCustomEndEpochDay,
                initialAccount,
                initialTag,
                initialTransactionType,
                initialAlsoTag,
                initialLeftOutAccounts
            )
            // Setting the category above dropped it.
            initialCategory?.let { viewModel.leaveOutOf(it, excludedCategories) }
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
    var searchFocused by remember { mutableStateOf(false) }
    // Once per visit: a rotation or theme change restarts this effect, and must not reopen the keyboard (#1685).
    var searchFocusRequested by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(focusSearch) {
        if (focusSearch && !searchFocusRequested) {
            // Opened from Home, the screen slides in: a request made before the field is
            // placed is dropped, so keep asking for a few frames until it lands.
            repeat(SEARCH_FOCUS_FRAMES) {
                withFrameNanos { }
                runCatching { searchFocusRequester.requestFocus() }
                if (searchFocused) {
                    searchFocusRequested = true
                    keyboardController?.show()
                    return@LaunchedEffect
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

    // Scroll behaviors for collapsible TopAppBar
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    // When the app bottom nav is overlaid on this screen (#635), it sits over an
    // 80.dp strip the Scaffold inset here doesn't know about, so the list + FAB
    // stack need matching bottom clearance (whether or not a back arrow shows).
    // In selection mode the bulk toolbar replaces the nav bar and the Scaffold
    // pads for it instead.
    val bottomBarClearance = if (reserveBottomBarSpace && !selectionMode) Dimensions.Component.bottomBarHeight else 0.dp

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
    if (selectionMode) HideNavBar()

    PennyWiseScaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        // With no FAB to lift it, clear the overlaid floating nav bar instead.
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = if (navDock != null) bottomBarClearance else 0.dp)
            ) { data -> Snackbar(data, shape = MaterialTheme.shapes.large) }
        },
        customTopBar = {
            if (selectionMode) {
                // Contextual top bar for bulk-edit (#369): close left, count as title,
                // Select all on the right. The bulk actions live in BulkActionsToolbar.
                CustomTitleTopAppBar(
                    scrollBehaviorSmall = scrollBehaviorSmall,
                    scrollBehaviorLarge = scrollBehaviorLarge,
                    title = if (selectedIds.isEmpty()) stringResource(R.string.txn_list_select) else stringResource(R.string.txn_list_selected_count, selectedIds.size),
                    hasBackButton = true,
                    navigationContent = {
                        IconButton(onClick = exitSelection, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.txn_list_exit_selection))
                        }
                    },
                    actionContent = {
                        if (selectedIds.size < uiState.transactions.size) {
                            IconButton(onClick = { viewModel.selectAllVisible() }, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.txn_list_select_all))
                            }
                        }
                    },
                    hazeState = hazeState
                )
            } else {
                CustomTitleTopAppBar(
                    scrollBehaviorSmall = scrollBehaviorSmall,
                    scrollBehaviorLarge = scrollBehaviorLarge,
                    title = stringResource(R.string.nav_transactions),
                    // Only while hidden: with the overflow and the avatar, a third item
                    // ellipsizes the big title on a narrow phone ("Transacciones").
                    revealAmountsAction = AmountPrivacy.hidden,
                    // The period chip scrolls away with the list; this keeps the
                    // active period readable above the title.
                    overline = headerOverline,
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
                            var showOverflow by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { showOverflow = true }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = stringResource(R.string.txn_detail_more_actions)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showOverflow,
                                    onDismissRequest = { showOverflow = false },
                                    shape = MaterialTheme.shapes.large
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.txn_list_select)) },
                                        leadingIcon = { Icon(Icons.Default.Checklist, contentDescription = null) },
                                        onClick = {
                                            showOverflow = false
                                            selecting = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.txn_list_export_csv)) },
                                        leadingIcon = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                                        onClick = {
                                            showOverflow = false
                                            showExportDialog = true
                                        }
                                    )
                                }
                            }
                        }
                    },
                    hazeState = hazeState
                )
            }
        },
        bottomBar = {
            BulkActionsToolbar(
                visible = selectedIds.isNotEmpty(),
                canMarkAsTransfer = selectedIds.size == 2,
                onChangeCategory = { showBulkCategorySheet = true },
                onAddToGroup = { showBulkGroupSheet = true },
                onDelete = { viewModel.bulkDelete() },
                onMarkAsTransfer = { viewModel.bulkMarkAsTransfer() }
            )
        },
        floatingActionButton = {
            if (navDock == null && !selectionMode) Column(
                modifier = Modifier.padding(bottom = bottomBarClearance),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                // Export FAB (only show if transactions exist)
                if (uiState.transactions.isNotEmpty()) {
                    SmallFloatingActionButton(
                        onClick = { showExportDialog = true },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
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
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.txn_list_add_transaction)
                    )
                }
            }
        }
    ) { paddingValues ->
        val sections = remember(uiState.transactions, sortOption) { daySections(uiState.transactions, sortOption) }
        val displayCurrency = if (isUnifiedMode) selectedCurrency else null
        val splitShares = uiState.splitShares
        val subtotalsByDay = remember(sections, splitShares, convertedAmounts, displayCurrency) {
            sections.mapNotNull { section ->
                // A lone row already says its amount; the subtotals only help on busier days.
                val day = section.date ?: return@mapNotNull null
                if (section.rows.size < 2) return@mapNotNull null
                day to daySubtotals(section.rows, splitShares, convertedAmounts, displayCurrency)
            }.toMap()
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .padding(top = paddingValues.calculateTopPadding())
        ) {
            ActivitySearchField(
                query = searchQuery,
                onQueryChange = viewModel::search,
                categoryFilter = categoryFilter,
                focusRequester = searchFocusRequester,
                activeFilterCount = activeFilters.size,
                onOpenFilters = {
                    keyboardController?.hide()
                    showFiltersSheet = true
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.Padding.content)
                    .padding(top = Spacing.md, bottom = Spacing.smd)
                    .onFocusChanged { searchFocused = it.hasFocus }
            )

            // What's in force, under the search field and so always in view: each removable
            // on its own, or all at once.
            AnimatedVisibility(
                visible = activeFilters.isNotEmpty() && !selectionMode,
                enter = pwExpand(),
                exit = pwCollapse()
            ) {
                ActiveFiltersRow(
                    filters = activeFilters,
                    onClearAll = resetFilters,
                    modifier = Modifier.padding(bottom = Spacing.smd)
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().overScrollVertical(),
                contentPadding = PaddingValues(
                    bottom = paddingValues.calculateBottomPadding() + bottomBarClearance + when {
                        selectionMode -> Spacing.Layout.scrollBottomPadding
                        navDock != null -> Dimensions.Component.fabScrollClearance
                        else -> TransactionsFabStackClearance
                    }
                ),
                flingBehavior = rememberOverscrollFlingBehavior { listState }
            ) {
                item(key = "quickFilters", contentType = "quickFilters") {
                    ActivityQuickFilters(
                        transactionTypeFilter = transactionTypeFilter,
                        onTransactionTypeSelected = { typeFilter ->
                            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            viewModel.setTransactionTypeFilter(typeFilter)
                        },
                        periodChipLabel = periodChipLabel,
                        selectedPeriod = selectedPeriod,
                        timePeriods = timePeriods,
                        showPeriodMenu = showPeriodMenu,
                        onPeriodClick = { showPeriodMenu = true },
                        onPeriodDismiss = { showPeriodMenu = false },
                        onPeriodSelected = { period ->
                            if (period == TimePeriod.CUSTOM) {
                                showDateRangePicker = true
                            } else {
                                viewModel.pickPeriod(period)
                            }
                            showPeriodMenu = false
                        },
                        currencyPicker = if (availableCurrencies.size > 1 && !isUnifiedMode) {
                            {
                                CurrencyPickerPill(
                                    selectedCurrency = selectedCurrency,
                                    availableCurrencies = availableCurrencies,
                                    onCurrencySelected = {
                                        viewModel.selectCurrency(it)
                                        scope.launch { listState.scrollToItem(0) }
                                    }
                                )
                            }
                        } else {
                            null
                        }
                    )
                }

                // The summary tiles. In selection mode they total just the
                // selected rows (#634) and stick, so the sum stays in view.
                val summary: @Composable () -> Unit = {
                    val picked = selectedIds.isNotEmpty()
                    val cardTotals = if (picked) selectionTotals else filteredTotals
                    ActivitySummaryTiles(
                        totals = cardTotals,
                        extra = extraTotalFor(cardTotals, transactionTypeFilter, picked),
                        // What's left of the picked rows, e.g. a salary less the rent (#634).
                        showNet = picked,
                        currency = selectedCurrency,
                        spentLabel = spentLabel,
                        isLoading = uiState.isLoading,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.background)
                            .padding(horizontal = Dimensions.Padding.content)
                            .padding(top = Spacing.smd, bottom = Spacing.xs)
                    )
                }
                if (selectionMode) {
                    stickyHeader(key = "summary", contentType = "summary") { summary() }
                } else {
                    item(key = "summary", contentType = "summary") { summary() }
                }

                // Show info banner when viewing budget transactions
                if (categoriesFromBudget) {
                    item(key = "budgetNotice", contentType = "budgetNotice") {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Dimensions.Padding.content)
                                .padding(top = Spacing.sm)
                        ) {
                            Row(
                                modifier = Modifier.padding(Spacing.smd),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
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

                when {
                    uiState.isLoading -> {
                        item(key = "skeletonGap") { Spacer(Modifier.height(Spacing.md)) }
                        items(8, contentType = { "skeleton" }) {
                            TransactionItemSkeleton(
                                modifier = Modifier
                                    .padding(horizontal = Dimensions.Padding.content)
                                    .padding(bottom = Spacing.Layout.groupedListGap)
                            )
                        }
                    }
                    uiState.transactions.isEmpty() -> item(key = "empty", contentType = "empty") {
                        EmptyTransactionsState(
                            searchQuery = searchQuery,
                            selectedPeriod = selectedPeriod,
                            // Sort orders, the period has its own message: neither hides rows by itself.
                            hasFilters = activeFilters.any { it.key != "period" && it.key != "sort" },
                            onClearFilters = resetFilters,
                            onShowAllTime = {
                                viewModel.clearCustomDateRange()
                                viewModel.selectPeriod(TimePeriod.ALL)
                            },
                            onAddClick = onAddTransactionClick
                        )
                    }
                    else -> sections.forEach { section ->
                        val day = section.date
                        if (day != null) {
                            val subtotals = subtotalsByDay[day]
                            stickyHeader(key = "day_$day", contentType = "dayHeader") {
                                ActivityDayHeader(
                                    title = dayTitle(day, today),
                                    net = subtotals?.net,
                                    modifier = Modifier.padding(horizontal = Dimensions.Padding.content)
                                )
                            }
                            // A plain item, not part of the sticky header, so a tall breakdown
                            // scrolls away instead of covering the day's rows.
                            val inOut = subtotals?.inOut.orEmpty()
                            if (inOut.isNotEmpty()) {
                                item(key = "dayInOut_$day", contentType = "dayInOut") {
                                    ActivityDayInOut(
                                        inOut = inOut,
                                        modifier = Modifier
                                            .animateItem()
                                            .padding(horizontal = Dimensions.Padding.content)
                                    )
                                }
                            }
                        } else {
                            item(key = "sortedGap") { Spacer(Modifier.height(Spacing.md)) }
                        }
                        itemsIndexed(
                            items = section.rows,
                            key = { _, transaction -> transaction.id },
                            contentType = { _, _ -> "transaction" }
                        ) { index, transaction ->
                            ActivityRow(
                                transaction = transaction,
                                position = ListItemPosition.from(index, section.rows.size),
                                showDate = day == null,
                                selectionMode = selectionMode,
                                isSelected = transaction.id in selectedIds,
                                convertedAmount = convertedAmounts[transaction.id],
                                splitShare = uiState.splitShares?.shareOf(transaction),
                                splitCount = splitCounts[transaction.id] ?: 0,
                                displayCurrency = displayCurrency,
                                profileAccountKeys = profileAccountKeys,
                                viewedAccountKey = accountFilter,
                                transferPartnerId = transferPartnerOf[transaction.id],
                                onOpen = { onTransactionClick(transaction.id) },
                                onToggleSelection = { viewModel.toggleSelection(transaction.id) },
                                onLongPress = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    viewModel.toggleSelection(transaction.id)
                                },
                                onRequestCategoryEdit = { pendingCategoryEditId = it.id },
                                onMarkAsTransfer = { partnerId -> viewModel.markPairAsTransfer(transaction.id, partnerId) },
                                modifier = Modifier
                                    .animateItem()
                                    .padding(horizontal = Dimensions.Padding.content)
                                    .padding(bottom = Spacing.Layout.groupedListGap)
                            )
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

    if (showFiltersSheet) {
        val picked: (() -> Unit) -> Unit = { change ->
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            change()
        }
        TransactionFiltersSheet(
            resultCount = uiState.transactions.size,
            hasAnyFilter = hasAnyActiveFilter || sortOption != SortOption.DATE_NEWEST,
            sortOption = sortOption,
            onSortSelected = { picked { viewModel.setSortOption(it) } },
            transactionTypeFilter = transactionTypeFilter,
            onTypeSelected = { picked { viewModel.setTransactionTypeFilter(it) } },
            accountOptions = accountOptions,
            accountFilter = accountFilter,
            onAccountSelected = { picked { viewModel.setAccountFilter(it) } },
            leftOutAccounts = leftOutAccounts,
            onLeftOutToggled = { picked { viewModel.toggleLeftOutAccount(it) } },
            profiles = profiles,
            selectedProfileId = selectedProfileId,
            onProfileSelected = { picked { viewModel.setSelectedProfile(it) } },
            availableTags = availableTags,
            tagFilter = tagFilter,
            onTagSelected = { picked { viewModel.setTagFilter(it) } },
            availableCategories = availableCategories,
            selectedCategories = categoriesFilter?.toSet() ?: setOfNotNull(categoryFilter),
            onCategoryToggled = { picked { viewModel.toggleCategory(it) } },
            onAllCategories = {
                picked {
                    viewModel.clearCategoryFilter()
                    viewModel.clearCategoriesFilter()
                }
            },
            onClearAll = resetFilters,
            onDismiss = { showFiltersSheet = false }
        )
    }

    pendingCategoryEditId?.let { id ->
        val transaction = uiState.transactions.firstOrNull { it.id == id }
        if (transaction == null) {
            // Row vanished (e.g. deleted via another path while sheet was open).
            // Drop the pending edit so we don't keep an orphan sheet alive.
            LaunchedEffect(id) { pendingCategoryEditId = null }
        } else {
            QuickCategoryPickerSheet(
                transaction = transaction,
                categories = categoriesMap.values.toList(),
                onCategorySelected = { name ->
                    viewModel.updateCategory(transaction, name)
                    pendingCategoryEditId = null
                },
                onDismiss = { pendingCategoryEditId = null },
                mostUsed = mostUsedCategories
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
            onDismiss = { showBulkCategorySheet = false },
            mostUsed = mostUsedCategories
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
                // A bulk change can touch many rows; give its Undo time to be read and tapped.
                duration = if (snack.undo != null) SnackbarDuration.Long else SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) snack.undo?.invoke()
            viewModel.consumeBulkSnack()
        }
    }

    // Hardware back exits selection mode instead of leaving the screen.
    BackHandler(enabled = selectionMode) { exitSelection() }
}

/**
 * One Activity row: swipe left to change the category, long-press to start
 * selecting; in selection mode a tap toggles it instead. A suggested self-transfer
 * pair (#385) offers "Mark as transfer" under its expense leg only, so each
 * pair surfaces once.
 */
@Composable
private fun ActivityRow(
    transaction: com.pennywiseai.tracker.data.database.entity.TransactionEntity,
    position: ListItemPosition,
    showDate: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    convertedAmount: java.math.BigDecimal?,
    splitShare: java.math.BigDecimal?,
    splitCount: Int,
    displayCurrency: String?,
    profileAccountKeys: Map<Long, Set<String>>,
    viewedAccountKey: String?,
    transferPartnerId: Long?,
    onOpen: () -> Unit,
    onToggleSelection: () -> Unit,
    onLongPress: () -> Unit,
    onRequestCategoryEdit: (com.pennywiseai.tracker.data.database.entity.TransactionEntity) -> Unit,
    onMarkAsTransfer: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val row: @Composable () -> Unit = {
        com.pennywiseai.tracker.ui.components.cards.TransactionItem(
            transaction = transaction,
            showDate = showDate,
            listItemPosition = position,
            convertedAmount = convertedAmount,
            splitShare = splitShare,
            splitCount = splitCount,
            displayCurrency = displayCurrency,
            profileAccountKeys = profileAccountKeys,
            viewedAccountKey = viewedAccountKey,
            onClick = if (selectionMode) onToggleSelection else onOpen,
            // Long-press lives on the row's own gesture surface, which cooperates
            // with the swipe box around it (bulk-edit didn't fire when nested).
            onLongClick = onLongPress,
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else null,
            // The fill alone shows selection; TalkBack needs the state too.
            modifier = if (selectionMode) Modifier.semantics { selected = isSelected } else Modifier
        )
    }
    if (selectionMode) {
        Box(modifier) { row() }
        return
    }
    Column(modifier) {
        SwipeToEditCategory(transaction = transaction, onRequestEdit = onRequestCategoryEdit) { row() }
        if (transferPartnerId != null && transaction.transactionType == TransactionType.EXPENSE) {
            AssistChip(
                onClick = { onMarkAsTransfer(transferPartnerId) },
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

/** About a second at 60 Hz: long enough for the screen's entry animation. */
private const val SEARCH_FOCUS_FRAMES = 60
