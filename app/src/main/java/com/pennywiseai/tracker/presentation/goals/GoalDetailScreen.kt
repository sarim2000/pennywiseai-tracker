package com.pennywiseai.tracker.presentation.goals

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.repository.GoalDetail
import com.pennywiseai.tracker.data.repository.GoalProgress
import com.pennywiseai.tracker.data.repository.GoalStatus
import com.pennywiseai.tracker.domain.goals.crossedMilestone
import com.pennywiseai.tracker.domain.goals.toAmountIn
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.components.AmountBarHost
import com.pennywiseai.tracker.ui.components.GoalRing
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.celebration.Celebration
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.components.rememberCanPin
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.money
import com.pennywiseai.tracker.ui.theme.success
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.toUtcDate
import com.pennywiseai.tracker.utils.toUtcMillis
import com.pennywiseai.tracker.widget.WidgetPinning
import java.math.BigDecimal
import java.time.LocalDate

/** Which money sheet is open. */
private sealed interface MoneySheetMode {
    data object Add : MoneySheetMode
    data object TakeOut : MoneySheetMode
    data class Edit(val contribution: GoalContributionEntity) : MoneySheetMode
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GoalDetailScreen(
    onNavigateBack: () -> Unit,
    onEdit: (Long) -> Unit,
    onOpenGoal: (Long) -> Unit,
    onOpenTransaction: (Long) -> Unit = {},
    onShare: (Long) -> Unit = {},
    viewModel: GoalDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val merchants by viewModel.merchants.collectAsStateWithLifecycle()
    val sheet by viewModel.sheet.collectAsStateWithLifecycle()
    val celebrate by viewModel.celebrate.collectAsStateWithLifecycle()
    var mode by remember { mutableStateOf<MoneySheetMode?>(null) }
    var showDelete by rememberSaveable { mutableStateOf(false) }
    var deleteContributionId by remember { mutableStateOf<Long?>(null) }
    var showUpgrade by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state) { if (state is GoalDetailState.Gone) onNavigateBack() }
    // Set only by the user's own Add money; the ring clears it once the new portion settles.
    var addedFrom by remember { mutableStateOf<BigDecimal?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    // The 25 / 50 / 75% mark an Add just crossed, said once as the sweep lands. Keyed on the
    // privacy switch too: hiding amounts restarts this, which cancels showSnackbar and so takes
    // a message already on screen away with the ring, and drops one still waiting.
    var milestone by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(milestone, AmountPrivacy.hidden) {
        val m = milestone ?: return@LaunchedEffect
        if (!AmountPrivacy.hidden) snackbarHostState.showSnackbar(resources.getString(milestoneMessage(m)))
        milestone = null
    }
    LaunchedEffect(sheet.done) {
        if (sheet.done) { sheet.addedFrom?.let { addedFrom = it }; mode = null; viewModel.resetSheet() }
    }

    val detail = (state as? GoalDetailState.Loaded)?.detail
    val progress = detail?.progress
    fun open(m: MoneySheetMode) { viewModel.resetSheet(); mode = m }
    // Reached by Add money, or in the background since this device last saw it: the first
    // sight cheers. Goals already reached when this device first opened one never do.
    LaunchedEffect(progress?.status) { if (progress?.status == GoalStatus.REACHED) viewModel.onShownReached(progress.goal.uid) }

    Box(Modifier.fillMaxSize()) {
        PennyWiseScaffold(
            title = progress?.goal?.name.orEmpty(),
            snackbarHost = { SnackbarHost(snackbarHostState) { data -> Snackbar(data, shape = MaterialTheme.shapes.large) } },
            navigationIcon = {
                IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.goal_back))
                }
            },
            actions = {
                if (progress != null) {
                    IconButton(onClick = { onShare(progress.goal.id) }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Share, contentDescription = stringResource(R.string.goal_share))
                    }
                }
            },
        ) { padding ->
            if (detail == null || progress == null) {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
                return@PennyWiseScaffold
            }
            GoalDetailContent(
                detail = detail,
                padding = padding,
                onAdd = { open(MoneySheetMode.Add) },
                onTakeOut = { open(MoneySheetMode.TakeOut) },
                addedFrom = addedFrom,
                onAddedSettled = {
                    val from = addedFrom
                    addedFrom = null
                    // Not while amounts are hidden: the ring, and with it how far along the goal is,
                    // is hidden then too.
                    if (from != null && !AmountPrivacy.hidden) {
                        crossedMilestone(from, progress.saved, progress.goal.targetAmount)?.let { milestone = it }
                    }
                },
                merchants = merchants,
                management = {
                    GoalManagement(
                        progress = progress,
                        onEdit = { onEdit(progress.goal.id) },
                        onRepeat = { viewModel.repeatForNextYear(onCreated = onOpenGoal, onBlocked = { showUpgrade = true }) },
                        onArchive = { viewModel.setArchived(progress.status != GoalStatus.ARCHIVED) },
                        onDelete = { showDelete = true },
                    )
                },
                // A row taken from a transaction opens it; the rest open the edit sheet.
                onContribution = { c -> c.transactionId?.let(onOpenTransaction) ?: open(MoneySheetMode.Edit(c)) },
            )
        }
        Celebration(play = celebrate, onFinished = viewModel::onCelebrated)
    }

    val goal = progress?.goal
    mode?.let { m ->
        if (goal == null) return@let
        MoneySheet(
            mode = m,
            goalCurrency = goal.currency,
            saved = progress.saved,
            state = sheet,
            onDismiss = { mode = null },
            onSave = { amount, currency, date, note, manual ->
                when (m) {
                    MoneySheetMode.Add -> viewModel.saveMovement(false, amount, currency, date, note, manual)
                    MoneySheetMode.TakeOut -> viewModel.saveMovement(true, amount, currency, date, note, manual)
                    is MoneySheetMode.Edit -> viewModel.saveContributionEdit(m.contribution, amount, date, note)
                }
            },
            onDelete = (m as? MoneySheetMode.Edit)?.let { e -> { deleteContributionId = e.contribution.id } },
        )
    }

    deleteContributionId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteContributionId = null },
            title = { Text(stringResource(R.string.goal_contribution_delete_title)) },
            text = { Text(stringResource(R.string.goal_contribution_delete_message)) },
            confirmButton = {
                TextButton(onClick = { deleteContributionId = null; mode = null; viewModel.deleteContribution(id) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.goal_contribution_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteContributionId = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.goal_action_cancel)) } },
        )
    }

    if (showDelete && goal != null) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.goal_delete_title, goal.name)) },
            text = { Text(stringResource(R.string.goal_delete_message)) },
            confirmButton = {
                Button(
                    onClick = { showDelete = false; viewModel.delete() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.goal_menu_delete)) }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.goal_action_cancel)) } },
        )
    }

    if (showUpgrade) UpgradeSheet(
        onDismiss = { showUpgrade = false },
        limitReached = androidx.compose.ui.res.pluralStringResource(com.pennywiseai.tracker.R.plurals.upgrade_limit_goals, com.pennywiseai.tracker.core.entitlement.FreeTierLimits.MAX_ACTIVE_GOALS, com.pennywiseai.tracker.core.entitlement.FreeTierLimits.MAX_ACTIVE_GOALS),
    )
}

/** What the goal screen says when an Add crosses [milestone] (25, 50 or 75). */
@StringRes
private fun milestoneMessage(milestone: Int): Int = when (milestone) {
    25 -> R.string.goal_milestone_quarter
    50 -> R.string.goal_milestone_half
    else -> R.string.goal_milestone_three_quarters
}

@Composable
private fun GoalManagement(
    progress: GoalProgress,
    onEdit: () -> Unit,
    onRepeat: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val canPin = rememberCanPin(WidgetPinning::isSupported)
    val archived = progress.status == GoalStatus.ARCHIVED
    // Repeat fits a goal that has run its course: Reached, or Missed.
    val canRepeat = progress.status == GoalStatus.REACHED || progress.status == GoalStatus.MISSED
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), itemVerticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = onEdit, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.goal_menu_edit))
        }
        TextButton(onClick = onArchive, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(if (archived) R.string.goal_menu_unarchive else R.string.goal_menu_archive))
        }
        Box {
            IconButton(onClick = { open = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.goal_more))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
                if (canRepeat) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.goal_menu_repeat)) },
                        leadingIcon = { Icon(Icons.Default.Repeat, contentDescription = null) },
                        onClick = { open = false; onRepeat() },
                    )
                }
                // The widget shows only goals that aren't archived; an archived one would read "Goal removed".
                if (canPin && !archived) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.widget_add_to_home_screen)) },
                        leadingIcon = { Icon(Icons.Default.Widgets, contentDescription = null) },
                        onClick = { open = false; WidgetPinning.pinGoalWidget(context, progress.goal.id) },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.goal_menu_delete), color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    onClick = { open = false; onDelete() },
                )
            }
        }
    }
}

@Composable
private fun GoalDetailContent(
    detail: GoalDetail,
    padding: PaddingValues,
    onAdd: () -> Unit,
    onTakeOut: () -> Unit,
    addedFrom: BigDecimal?,
    onAddedSettled: () -> Unit,
    merchants: Map<Long, String>,
    management: @Composable () -> Unit,
    onContribution: (GoalContributionEntity) -> Unit,
) {
    val progress = detail.progress
    val goal = progress.goal
    val currency = goal.currency
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = Dimensions.Padding.content,
            end = Dimensions.Padding.content,
            top = padding.calculateTopPadding() + Spacing.sm,
            bottom = padding.calculateBottomPadding() + Spacing.Layout.scrollBottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        item {
            PennyWiseCardV2(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GoalRing(
                        progress,
                        Dimensions.Component.goalRing,
                        Dimensions.Component.goalRingStroke,
                        addedFrom = addedFrom,
                        onAddedSettled = onAddedSettled,
                        announceProgress = false,
                        milestones = true,
                    ) {}
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(
                            stringResource(
                                R.string.plan_goals_saved_of,
                                CurrencyFormatter.formatCurrency(progress.saved, currency),
                                CurrencyFormatter.formatCurrency(goal.targetAmount, currency),
                            ),
                            style = PennyWiseText.amountMedium,
                        )
                        GoalStatusPill(progress)
                        Text(
                            stringResource(R.string.goals_due_on, goal.dueDate.format(goalDateFormat)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.sm))
            MoneyButtons(canTakeOut = progress.saved.signum() > 0, onAdd = onAdd, onTakeOut = onTakeOut)
        }
        item { SectionHeaderV2(title = stringResource(R.string.goal_detail_history)) }
        val rows = detail.contributions
        val hasAlreadySaved = goal.alreadySaved.signum() > 0
        if (rows.isEmpty() && !hasAlreadySaved) {
            item {
                Text(
                    stringResource(R.string.goal_detail_history_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            item {
                val total = rows.size + if (hasAlreadySaved) 1 else 0
                GroupedList {
                    rows.forEachIndexed { i, c ->
                        ContributionRow(c, currency, c.transactionId?.let(merchants::get), ListItemPosition.from(i, total)) { onContribution(c) }
                    }
                    if (hasAlreadySaved) {
                        GroupedRow(position = ListItemPosition.from(total - 1, total)) {
                            RowLabels(
                                title = stringResource(R.string.goal_edit_already_saved),
                                subtitle = goal.createdAt.toLocalDate().format(goalDateFormat),
                            )
                            Text(
                                CurrencyFormatter.signed("+", CurrencyFormatter.formatCurrency(goal.alreadySaved, currency)),
                                style = PennyWiseText.amountRow,
                            )
                        }
                    }
                }
            }
        }
        item { management() }
    }
}

@Composable
private fun MoneyButtons(canTakeOut: Boolean, onAdd: () -> Unit, onTakeOut: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), itemVerticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onAdd, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.goal_add_money))
        }
        TextButton(onClick = onTakeOut, enabled = canTakeOut, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.goal_take_out))
        }
    }
}

@Composable
private fun ContributionRow(c: GoalContributionEntity, currency: String, merchant: String?, position: ListItemPosition, onClick: () -> Unit) {
    val withdrawal = c.amount.signum() < 0
    val subtitle = buildList {
        add(c.date.format(goalDateFormat))
        val originalAmount = c.originalAmount
        val originalCurrency = c.originalCurrency
        if (originalAmount != null && originalCurrency != null && !originalCurrency.equals(currency, ignoreCase = true)) {
            add(stringResource(R.string.goal_converted_from, CurrencyFormatter.formatCurrency(originalAmount.abs(), originalCurrency)))
        }
        c.note?.let(::add)
    }.joinToString(" · ")
    GroupedRow(position = position, onClick = onClick) {
        RowLabels(
            title = merchant ?: stringResource(if (withdrawal) R.string.goal_withdrawal else R.string.goal_contribution),
            subtitle = subtitle,
        )
        Text(
            CurrencyFormatter.signed(if (withdrawal) "-" else "+", CurrencyFormatter.formatCurrency(c.amount.abs(), currency)),
            style = PennyWiseText.amountRow,
            color = if (withdrawal) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.success,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoneySheet(
    mode: MoneySheetMode,
    goalCurrency: String,
    saved: BigDecimal,
    state: MoneySheetState,
    onDismiss: () -> Unit,
    onSave: (amount: BigDecimal?, currency: String, date: LocalDate, note: String, manual: BigDecimal?) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val existing = (mode as? MoneySheetMode.Edit)?.contribution
    var amount by rememberSaveable { mutableStateOf(existing?.amount?.abs()?.stripTrailingZeros()?.toPlainString().orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(goalCurrency) }
    var date by remember { mutableStateOf(existing?.date ?: LocalDate.now()) }
    val noteState = rememberTextFieldState(existing?.note.orEmpty())
    var manual by rememberSaveable { mutableStateOf("") }
    var showDatePicker by remember { mutableStateOf(false) }
    val askManual = state.error == MoneyError.NO_RATE || manual.isNotEmpty()
    val isWithdrawal = mode == MoneySheetMode.TakeOut || (existing != null && existing.amount.signum() < 0)
    val title = when (mode) {
        MoneySheetMode.Add -> R.string.goal_add_money
        MoneySheetMode.TakeOut -> R.string.goal_take_out
        is MoneySheetMode.Edit -> if (isWithdrawal) R.string.goal_edit_withdrawal else R.string.goal_edit_contribution
    }
    // An edited withdrawal can grow by what's saved plus what it already took out.
    val withdrawLimit = if (existing != null) saved + existing.amount.abs() else saved

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        AmountBarHost {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimensions.Padding.content)
                    .padding(bottom = Spacing.lg)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                if (isWithdrawal) {
                    Text(
                        stringResource(R.string.goal_money_saved_so_far, CurrencyFormatter.formatCurrency(saved, goalCurrency)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    CurrencyField(
                        currency = currency,
                        enabled = existing == null,
                        onSelect = { currency = it; manual = "" },
                        modifier = Modifier.weight(0.4f),
                    )
                    val amountError = when (state.error) {
                        MoneyError.AMOUNT_INVALID -> stringResource(R.string.goal_money_error_amount)
                        MoneyError.MORE_THAN_SAVED -> stringResource(
                            R.string.goal_money_error_more_than_saved, CurrencyFormatter.formatCurrency(withdrawLimit, goalCurrency)
                        )
                        else -> null
                    }
                    val amountEntry = rememberAmountEntry(amount, { if (it.matches(amountInput(currency))) amount = it }, currency)
                    val amountSum = amountEntry.sumHint
                    OutlinedTextField(
                        shape = RoundedField.shape,
                        state = amountEntry.state,
                        inputTransformation = amountEntry.inputTransformation,
                        label = { Text(stringResource(R.string.goal_money_amount)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = amountSum?.isError ?: (amountError != null),
                        supportingText = amountSum.orSupporting(amountError?.let { { Text(it) } }),
                        modifier = Modifier.weight(0.6f).then(amountEntry.modifier),
                    )
                }
                if (askManual && !currency.equals(goalCurrency, ignoreCase = true)) {
                    Text(
                        stringResource(R.string.goal_money_no_rate, currency, goalCurrency),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val manualEntry = rememberAmountEntry(manual, { if (it.matches(amountInput(goalCurrency))) manual = it }, goalCurrency)
                    val manualSum = manualEntry.sumHint
                    OutlinedTextField(
                        shape = RoundedField.shape,
                        state = manualEntry.state,
                        inputTransformation = manualEntry.inputTransformation,
                        label = { Text(stringResource(R.string.goal_money_converted, goalCurrency)) },
                        prefix = { Text(CurrencyFormatter.getCurrencySymbol(goalCurrency)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = manualSum?.isError == true,
                        supportingText = manualSum.orSupporting(),
                        modifier = Modifier.fillMaxWidth().then(manualEntry.modifier),
                    )
                }
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = rememberSyncedTextFieldState(date.format(goalDateFormat)) {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.goal_money_date)) },
                    trailingIcon = {
                        IconButton(onClick = { showDatePicker = true }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = stringResource(R.string.goal_money_date))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = noteState,
                    label = { Text(stringResource(R.string.goal_money_note)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.error == MoneyError.FAILED) {
                    Text(stringResource(R.string.goal_money_error_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    if (onDelete != null) {
                        TextButton(onClick = onDelete, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.goal_contribution_delete), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Box(Modifier.weight(1f))
                    Button(
                        onClick = withCommittedText { onSave(amount.toAmountIn(currency), currency, date, noteState.text.toString(), manual.toAmountIn(goalCurrency)?.takeIf { it.signum() > 0 }) },
                        enabled = !state.saving && isManualAmountOk(manual, goalCurrency),
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.goal_money_save)) }
                }
            }
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = date.toUtcMillis())
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { date = it.toUtcDate() }
                    showDatePicker = false
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.goal_action_ok)) }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.goal_action_cancel)) } },
        ) { DatePicker(state = pickerState) }
    }
}
