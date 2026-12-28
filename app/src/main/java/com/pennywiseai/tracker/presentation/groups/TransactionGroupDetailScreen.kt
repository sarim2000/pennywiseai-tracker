package com.pennywiseai.tracker.presentation.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.TripStatus
import com.pennywiseai.tracker.data.database.rules.isTrip
import com.pennywiseai.tracker.data.database.rules.tripStatus
import com.pennywiseai.tracker.data.repository.GroupTotals
import com.pennywiseai.tracker.data.trip.tripSummaryOf
import com.pennywiseai.tracker.presentation.common.ExportTransactionsDialog
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.rememberTripNow
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.investment
import com.pennywiseai.tracker.ui.theme.spending
import com.pennywiseai.tracker.ui.theme.transfer
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.Money
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TransactionGroupDetailScreen(
    onNavigateBack: () -> Unit = {},
    onNavigateToTransactionDetail: (Long) -> Unit = {},
    viewModel: TransactionGroupDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }
    var showExportDialog by remember { mutableStateOf(false) }
    var confirmStopTrip by remember { mutableStateOf(false) }
    var removeTxn by remember { mutableStateOf<TransactionEntity?>(null) }

    LaunchedEffect(uiState.isDeleted) {
        if (uiState.isDeleted) onNavigateBack()
    }

    val group = uiState.group
    val tripNow = rememberTripNow(listOfNotNull(group))
    val snackbarHostState = remember { SnackbarHostState() }

    // "Marked N as reimbursable" with Undo. Leaving the screen drops the Undo, not the marks.
    uiState.marked?.let { batch ->
        val message = pluralStringResource(R.plurals.group_mark_reimbursable_done, batch.ids.size, batch.ids.size)
        val undoLabel = stringResource(R.string.home_undo)
        LaunchedEffect(batch) {
            val result = snackbarHostState.showSnackbar(message = message, actionLabel = undoLabel, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) viewModel.undoMarkAll(batch) else viewModel.clearMarked(batch)
        }
    }

    uiState.markError?.let { error ->
        val message = stringResource(
            if (error == MarkError.UNDO) R.string.group_mark_reimbursable_undo_failed else R.string.group_mark_reimbursable_failed
        )
        LaunchedEffect(error) {
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Long)
            viewModel.clearMarkError()
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) { data -> Snackbar(data, shape = MaterialTheme.shapes.large) } },
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = group?.name ?: stringResource(R.string.group_detail_title_fallback),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.group_back))
                    }
                },
                actionContent = {
                    if (group != null) {
                        var showMenu by remember { mutableStateOf(false) }
                        IconButton(onClick = { showMenu = true }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.group_detail_more))
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            shape = MaterialTheme.shapes.large
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.group_detail_edit)) },
                                onClick = { showMenu = false; viewModel.showEditDialog() },
                                leadingIcon = { Icon(Icons.Default.Edit, null) }
                            )
                            if (reimbursementMarkIds(uiState.linkedTransactions).isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_mark_reimbursable)) },
                                    onClick = { showMenu = false; viewModel.requestMarkAll() },
                                    leadingIcon = { Icon(Icons.Default.Receipt, null) }
                                )
                            }
                            if (uiState.linkedTransactions.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_detail_export_csv)) },
                                    onClick = { showMenu = false; showExportDialog = true },
                                    leadingIcon = { Icon(Icons.Default.FileDownload, null) }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.group_delete), color = MaterialTheme.colorScheme.error) },
                                onClick = { showMenu = false; viewModel.showDeleteDialog() },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Delete,
                                        null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            )
                        }
                    }
                },
                hazeState = hazeState
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { viewModel.showAddSheet() }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.group_detail_add_transaction))
            }
        }
    ) { paddingValues ->
        if (uiState.isLoading || group == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
            return@Scaffold
        }

        val accentColor = MaterialTheme.colorScheme.income
        val expenseColor = MaterialTheme.colorScheme.spending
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
                bottom = paddingValues.calculateBottomPadding() + 80.dp
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            flingBehavior = rememberOverscrollFlingBehavior { lazyListState }
        ) {
            // Summary card
            item {
                PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Text(
                            group.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        group.note?.takeIf { it.isNotBlank() }?.let { note ->
                            Text(
                                note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (group.isTrip) {
                            val status = group.tripStatus(tripNow)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        tripWindowText(group),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        stringResource(
                                            when (status) {
                                                TripStatus.SCHEDULED -> R.string.trip_status_scheduled
                                                TripStatus.RUNNING -> R.string.trip_status_running
                                                else -> R.string.trip_status_ended
                                            }
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (status == TripStatus.RUNNING) {
                                    TextButton(onClick = { confirmStopTrip = true }, shapes = ButtonDefaults.shapes()) {
                                        Text(stringResource(R.string.trip_stop))
                                    }
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.xs))
                        // Up to four figures (count, spent, invested, received),
                        // each possibly listing several currencies — wrap onto a
                        // second line on narrow screens instead of squeezing.
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    stringResource(R.string.group_detail_transactions),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "${uiState.linkedTransactions.size}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (uiState.expenseByCurrency.values.any { it.isPositive }) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        stringResource(R.string.group_detail_expenses),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        CurrencyFormatter.formatByCurrency(uiState.expenseByCurrency),
                                        style = PennyWiseText.amountMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = expenseColor
                                    )
                                }
                            }
                            if (uiState.investedByCurrency.values.any { it.isPositive }) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        stringResource(R.string.group_detail_invested),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        CurrencyFormatter.formatByCurrency(uiState.investedByCurrency),
                                        style = PennyWiseText.amountMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.investment
                                    )
                                }
                            }
                            if (uiState.incomeByCurrency.values.any { it.isPositive }) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        stringResource(R.string.group_detail_income),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        CurrencyFormatter.formatByCurrency(uiState.incomeByCurrency),
                                        style = PennyWiseText.amountMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accentColor
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // A running or ended trip with spending: its totals, days, average and top categories.
            val tripStatus = group.tripStatus(tripNow)
            if (tripStatus == TripStatus.RUNNING || tripStatus == TripStatus.ENDED) {
                val figures = tripSummaryOf(group, uiState.linkedTransactions, tripNow)
                if (figures.totalByCurrency.isNotEmpty()) {
                    item(key = "trip_summary") { TripSummaryCard(figures, tripStatus) }
                }
            }

            // Each account's part of the totals above, with the same figures and colours.
            // One account would just repeat the total, so it shows from two up.
            if (uiState.accountShares.size > 1) {
                item {
                    PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Text(
                                stringResource(R.string.analytics_group_by_account),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { heading() }
                            )
                            // With one kind of figure, the summary card above already names it.
                            val mixedKinds = listOf<(GroupTotals) -> Map<String, Money>>({ it.expense }, { it.invested }, { it.income })
                                .count { kind -> uiState.accountShares.any { share -> kind(share.totals).values.any { it.isPositive } } } > 1
                            uiState.accountShares.forEach { share ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        share.label ?: stringResource(R.string.add_sub_no_account),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Column(horizontalAlignment = Alignment.End) {
                                        listOf(
                                            Triple(share.totals.expense, expenseColor, R.string.group_detail_expenses),
                                            Triple(share.totals.invested, MaterialTheme.colorScheme.investment, R.string.group_detail_invested),
                                            Triple(share.totals.income, accentColor, R.string.group_detail_income)
                                        ).forEach { (amounts, color, kind) ->
                                            if (amounts.values.any { it.isPositive }) {
                                                // Named, not only coloured: the kind sits beside each figure.
                                                val kindLabel = stringResource(kind)
                                                val figure = CurrencyFormatter.formatByCurrency(amounts)
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier.clearAndSetSemantics { contentDescription = "$kindLabel $figure" }
                                                ) {
                                                    if (mixedKinds) {
                                                        Text(
                                                            kindLabel,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                    Text(
                                                        figure,
                                                        style = PennyWiseText.amountRow,
                                                        color = color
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

            if (uiState.linkedTransactions.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.group_detail_transactions),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                items(uiState.linkedTransactions, key = { it.id }) { txn ->
                    GroupTransactionItem(
                        transaction = txn,
                        onRemove = { removeTxn = txn },
                        onClick = { onNavigateToTransactionDetail(txn.id) },
                        modifier = Modifier.animateItem()
                    )
                }
            } else {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.xl),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            Icon(
                                Icons.Default.AddCircleOutline,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                stringResource(R.string.group_detail_empty_title),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                stringResource(R.string.group_detail_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    // Add transaction sheet
    if (uiState.showAddSheet) {
        AddTransactionToGroupSheet(
            searchQuery = uiState.addSearchQuery,
            onSearchQueryChange = { viewModel.updateAddSearchQuery(it) },
            ungroupedTransactions = uiState.ungroupedTransactions,
            onAdd = { viewModel.addTransaction(it) },
            onDismiss = { viewModel.hideAddSheet() }
        )
    }

    // Edit dialog
    var showUpgradeSheet by remember { mutableStateOf(false) }
    val isPro by viewModel.isProEntitled.collectAsStateWithLifecycle()
    if (uiState.showEditDialog && group != null) {
        EditGroupDialog(
            currentName = group.name,
            currentNote = group.note,
            currentTrip = TripDraft.of(group),
            alreadyTrip = group.isTrip,
            isPro = isPro,
            tripOverlap = uiState.tripOverlap,
            isSaving = uiState.isSaving,
            onTripDatesChanged = { viewModel.clearTripOverlap() },
            onNeedUpgrade = { showUpgradeSheet = true },
            onDismiss = { viewModel.hideEditDialog() },
            onSave = { name, note, trip -> viewModel.updateGroupName(name, note, trip) }
        )
    }
    uiState.backfill?.let { offer ->
        TripBackfillSheet(offer = offer, onAdd = viewModel::addBackfill, onSkip = viewModel::skipBackfill)
    }
    if (showUpgradeSheet || uiState.upgradeRequested) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false; viewModel.dismissUpgrade() })
    }

    // Export dialog — reuses the transactions CSV exporter (same Pro/free
    // row-limit behavior) on this group's linked transactions.
    if (showExportDialog) {
        ExportTransactionsDialog(
            transactions = uiState.linkedTransactions,
            onDismiss = { showExportDialog = false }
        )
    }

    uiState.markAllIds?.size?.let { count ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissMarkAll() },
            title = { Text(pluralStringResource(R.plurals.group_mark_reimbursable_title, count, count)) },
            text = { Text(stringResource(R.string.group_mark_reimbursable_message)) },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmMarkAll() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_mark_reimbursable_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissMarkAll() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_cancel))
                }
            }
        )
    }

    // Stopping can't be undone (and a free user can't start a trip again), so it asks first, as on Home.
    if (confirmStopTrip && group != null) {
        AlertDialog(
            onDismissRequest = { confirmStopTrip = false },
            title = { Text(stringResource(R.string.trip_stop_confirm_title, group.name)) },
            text = { Text(stringResource(R.string.trip_stop_confirm_message)) },
            confirmButton = {
                TextButton(onClick = { confirmStopTrip = false; viewModel.stopTrip() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.trip_stop))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopTrip = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_cancel))
                }
            }
        )
    }

    removeTxn?.let { txn ->
        AlertDialog(
            onDismissRequest = { removeTxn = null },
            title = { Text(stringResource(R.string.group_remove_confirm_title)) },
            text = { Text(stringResource(R.string.group_remove_confirm_message)) },
            confirmButton = {
                TextButton(onClick = { removeTxn = null; viewModel.removeTransaction(txn.id) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_detail_remove_from_group), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTxn = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_cancel))
                }
            }
        )
    }

    // Delete dialog
    if (uiState.showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.hideDeleteDialog() },
            title = { Text(stringResource(R.string.group_detail_delete_title)) },
            text = { Text(stringResource(R.string.group_detail_delete_message)) },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteGroup() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.hideDeleteDialog() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.group_cancel))
                }
            }
        )
    }
}

@Composable
private fun GroupTransactionItem(
    transaction: TransactionEntity,
    onRemove: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val color = when (transaction.transactionType) {
        TransactionType.CREDIT -> MaterialTheme.colorScheme.credit
        TransactionType.INCOME -> MaterialTheme.colorScheme.income
        TransactionType.TRANSFER -> MaterialTheme.colorScheme.transfer
        TransactionType.INVESTMENT -> MaterialTheme.colorScheme.investment
        else -> MaterialTheme.colorScheme.spending
    }
    val sign = when (transaction.transactionType) {
        TransactionType.EXPENSE, TransactionType.CREDIT -> "-"
        TransactionType.INCOME -> "+"
        else -> ""
    }

    PennyWiseCardV2(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Prefer the user-written description as the heading; fall back to the
            // (often cryptic) merchant name. (#383)
            val description = transaction.description?.takeIf { it.isNotBlank() }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    description?.let(CurrencyFormatter::maskAmountsIn) ?: transaction.merchantName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val secondary = buildString {
                    if (description != null) {
                        append(transaction.merchantName)
                        append(" · ")
                    }
                    append(transaction.dateTime.format(AppDates.dateFormatter()))
                }
                Text(
                    secondary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                CurrencyFormatter.signed(sign, CurrencyFormatter.formatCurrency(transaction.amount, transaction.currency)),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = color
            )
            Spacer(modifier = Modifier.width(Spacing.xs))
            IconButton(onClick = onRemove, modifier = Modifier.minimumInteractiveComponentSize().size(32.dp), shapes = IconButtonDefaults.shapes()) {
                Icon(
                    Icons.Default.RemoveCircleOutline,
                    contentDescription = stringResource(R.string.group_detail_remove_from_group),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddTransactionToGroupSheet(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    ungroupedTransactions: List<TransactionEntity>,
    onAdd: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .padding(horizontal = Dimensions.Padding.content)
                .navigationBarsPadding()
                .imePadding()
        ) {
            Text(
                stringResource(R.string.group_detail_picker_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(Spacing.sm))

            TextField(
                state = rememberSyncedTextFieldState(searchQuery, onSearchQueryChange),
                placeholder = { Text(stringResource(R.string.group_detail_picker_search)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                lineLimits = TextFieldLineLimits.SingleLine,
                shape = MaterialTheme.shapes.large,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(Spacing.sm))

            if (ungroupedTransactions.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (searchQuery.isBlank()) stringResource(R.string.group_detail_picker_empty) else stringResource(R.string.group_detail_picker_no_results),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    contentPadding = PaddingValues(bottom = Spacing.md)
                ) {
                    items(ungroupedTransactions, key = { it.id }) { txn ->
                        val color = when (txn.transactionType) {
                            TransactionType.CREDIT -> MaterialTheme.colorScheme.credit
                            TransactionType.INCOME -> MaterialTheme.colorScheme.income
                            TransactionType.TRANSFER -> MaterialTheme.colorScheme.transfer
                            TransactionType.INVESTMENT -> MaterialTheme.colorScheme.investment
                            else -> MaterialTheme.colorScheme.spending
                        }
                        val sign = when (txn.transactionType) {
                            TransactionType.EXPENSE, TransactionType.CREDIT -> "-"
                            TransactionType.INCOME -> "+"
                            else -> ""
                        }

                        PennyWiseCardV2(
                            modifier = Modifier.fillMaxWidth().animateItem(),
                            onClick = { onAdd(txn.id) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Match the description-first heading used on the group's
                                // own rows so the picker label is consistent with what
                                // the user will see once the txn is added. (#383)
                                val txnDescription = txn.description?.takeIf { it.isNotBlank() }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        txnDescription?.let(CurrencyFormatter::maskAmountsIn) ?: txn.merchantName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val pickerSecondary = buildString {
                                        if (txnDescription != null) {
                                            append(txn.merchantName)
                                            append(" · ")
                                        }
                                        append(txn.dateTime.format(AppDates.dayMonthFormatter()))
                                    }
                                    Text(
                                        pickerSecondary,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    CurrencyFormatter.signed(sign, CurrencyFormatter.formatCurrency(txn.amount, txn.currency)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = color
                                )
                                Spacer(modifier = Modifier.width(Spacing.xs))
                                Icon(
                                    Icons.Default.AddCircleOutline,
                                    contentDescription = stringResource(R.string.group_detail_picker_add),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditGroupDialog(
    currentName: String,
    currentNote: String?,
    currentTrip: TripDraft,
    alreadyTrip: Boolean,
    isPro: Boolean,
    tripOverlap: String?,
    isSaving: Boolean,
    onTripDatesChanged: () -> Unit,
    onNeedUpgrade: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String?, TripDraft) -> Unit
) {
    val nameState = rememberTextFieldState(currentName)
    val noteState = rememberTextFieldState(currentNote ?: "")
    // Survives rotation with its stored timestamps; keyed on the stored window, so a Stop (or any
    // change) behind the dialog resets the draft to it.
    var trip by rememberSaveable(currentTrip, stateSaver = TripDraft.Saver) { mutableStateOf(currentTrip) }

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.group_detail_edit_title),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.group_cancel),
                confirmText = stringResource(R.string.group_save),
                onConfirm = { onSave(nameState.text.toString(), noteState.text.toString().ifBlank { null }, trip) },
                confirmEnabled = nameState.text.isNotBlank() && !isSaving
            )
        }
    ) {
        TextField(
            state = nameState,
            label = { Text(stringResource(R.string.group_name)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            shape = RoundedField.shape,
            // The sheet itself is surfaceContainerLow; keep the old, visible fill.
            colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest),
            modifier = Modifier.fillMaxWidth()
        )
        TextField(
            state = noteState,
            label = { Text(stringResource(R.string.group_note)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            shape = RoundedField.shape,
            colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest),
            modifier = Modifier.fillMaxWidth()
        )
        TripFields(
            draft = trip,
            onChange = { trip = it },
            isPro = isPro,
            alreadyTrip = alreadyTrip,
            onNeedUpgrade = onNeedUpgrade,
            error = tripOverlap?.let { stringResource(R.string.trip_overlap_error, it) },
            onDatesChanged = onTripDatesChanged
        )
    }
}
