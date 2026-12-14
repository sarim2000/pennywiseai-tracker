package com.pennywiseai.tracker.presentation.groups

import com.pennywiseai.tracker.utils.AppDates

import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import com.pennywiseai.tracker.ui.theme.isDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.trip.TripStatus
import com.pennywiseai.tracker.data.trip.isTrip
import com.pennywiseai.tracker.data.trip.tripStatus
import com.pennywiseai.tracker.data.trip.tripSummaryOf
import com.pennywiseai.tracker.presentation.transactions.ExportTransactionsDialog
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.rememberTripNow
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.ui.effects.rememberOverscrollFlingBehavior
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.ui.theme.investment
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import java.time.format.DateTimeFormatter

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

    LaunchedEffect(uiState.isDeleted) {
        if (uiState.isDeleted) onNavigateBack()
    }

    val group = uiState.group
    val tripNow = rememberTripNow(listOfNotNull(group))

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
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
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.group_detail_edit)) },
                                onClick = { showMenu = false; viewModel.showEditDialog() },
                                leadingIcon = { Icon(Icons.Default.Edit, null) }
                            )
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

        val isDark = isDarkTheme()
        val accentColor = if (isDark) income_dark else income_light
        val expenseColor = if (isDark) expense_dark else expense_light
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
                        if (!group.note.isNullOrBlank()) {
                            Text(
                                group.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (group.isTrip) {
                            val status = group.tripStatus(tripNow)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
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
                                    TextButton(onClick = { viewModel.stopTrip() }, shapes = ButtonDefaults.shapes()) {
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
                                        style = MaterialTheme.typography.titleMedium,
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
                                        style = MaterialTheme.typography.titleMedium,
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
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accentColor
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val tripStatus = group.tripStatus(tripNow)
            if (tripStatus == TripStatus.RUNNING || tripStatus == TripStatus.ENDED) {
                val figures = tripSummaryOf(group, uiState.linkedTransactions, tripNow)
                if (figures.totalByCurrency.isNotEmpty()) {
                    item(key = "trip_summary") { TripSummaryCard(figures, tripStatus) }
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
                        onRemove = { viewModel.removeTransaction(txn.id) },
                        onClick = { onNavigateToTransactionDetail(txn.id) }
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
    if (uiState.showEditDialog && group != null) {
        EditGroupDialog(
            currentName = group.name,
            currentNote = group.note,
            currentTrip = TripDraft.of(group),
            tripOverlap = uiState.tripOverlap,
            isSaving = uiState.isSaving,
            onTripDatesChanged = { viewModel.clearTripOverlap() },
            onDismiss = { viewModel.hideEditDialog() },
            onSave = { name, note, trip -> viewModel.updateGroupName(name, note, trip) }
        )
    }
    uiState.backfill?.let { offer ->
        TripBackfillSheet(offer = offer, onAdd = viewModel::addBackfill, onSkip = viewModel::skipBackfill)
    }

    // Export dialog — reuses the transactions CSV exporter (same Pro/free
    // row-limit behavior) on this group's linked transactions.
    if (showExportDialog) {
        ExportTransactionsDialog(
            transactions = uiState.linkedTransactions,
            onDismiss = { showExportDialog = false }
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
    onClick: () -> Unit
) {
    val isDark = isDarkTheme()
    val color = when (transaction.transactionType) {
        TransactionType.EXPENSE, TransactionType.CREDIT -> if (isDark) expense_dark else expense_light
        TransactionType.INCOME -> if (isDark) income_dark else income_light
        else -> MaterialTheme.colorScheme.onSurface
    }
    val sign = when (transaction.transactionType) {
        TransactionType.EXPENSE, TransactionType.CREDIT -> "-"
        TransactionType.INCOME -> "+"
        else -> ""
    }

    PennyWiseCardV2(
        modifier = Modifier.fillMaxWidth(),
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
            val effectiveSign = if (CurrencyFormatter.SHOW_TRANSACTION_AMOUNT_SIGNS) sign else ""
            Text(
                CurrencyFormatter.signed(effectiveSign, CurrencyFormatter.formatCurrency(transaction.amount, transaction.currency)),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = color
            )
            Spacer(modifier = Modifier.width(Spacing.xs))
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp), shapes = IconButtonDefaults.shapes()) {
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
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text(stringResource(R.string.group_detail_picker_search)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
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
                        val isDark = isDarkTheme()
                        val color = when (txn.transactionType) {
                            TransactionType.EXPENSE, TransactionType.CREDIT ->
                                if (isDark) expense_dark else expense_light
                            TransactionType.INCOME -> if (isDark) income_dark else income_light
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        val sign = when (txn.transactionType) {
                            TransactionType.EXPENSE, TransactionType.CREDIT -> "-"
                            TransactionType.INCOME -> "+"
                            else -> ""
                        }

                        PennyWiseCardV2(
                            modifier = Modifier.fillMaxWidth(),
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
                                val effectiveSign = if (CurrencyFormatter.SHOW_TRANSACTION_AMOUNT_SIGNS) sign else ""
                                Text(
                                    CurrencyFormatter.signed(effectiveSign, CurrencyFormatter.formatCurrency(txn.amount, txn.currency)),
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
    tripOverlap: String?,
    isSaving: Boolean,
    onTripDatesChanged: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String?, TripDraft) -> Unit
) {
    var name by remember { mutableStateOf(currentName) }
    var note by remember { mutableStateOf(currentNote ?: "") }
    var trip by rememberSaveable(currentTrip, stateSaver = TripDraft.Saver) { mutableStateOf(currentTrip) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_detail_edit_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                TextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.group_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    shape = RoundedCornerShape(16.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                TextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.group_note)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                TripFields(
                    draft = trip,
                    onChange = { trip = it },
                    error = tripOverlap?.let { stringResource(R.string.trip_overlap_error, it) },
                    onDatesChanged = onTripDatesChanged
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, note.ifBlank { null }, trip) },
                enabled = name.isNotBlank() && !isSaving,
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.group_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.group_cancel))
            }
        }
    )
}
