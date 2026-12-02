package com.pennywiseai.tracker.presentation.household

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.household.HouseholdLine
import com.pennywiseai.tracker.data.household.HouseholdSettle
import com.pennywiseai.tracker.presentation.transactions.CurrencyDropdown
import com.pennywiseai.tracker.ui.components.HideableMeter
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.WavyMeter
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.warning
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.time.Instant
import java.time.ZoneId

/*
 * The household month: "left this month" per currency (never one blended figure),
 * the budget lines that open the expenses behind them, what "ask me" holds for my
 * tap, and the manual fixes. There is no per-member feed: an expense is only ever
 * seen behind the line it counts toward.
 */

private const val MAX_DESCRIPTION = 80

/** Which sheet is open; a line is keyed by category and currency so it stays current while open. */
private sealed interface MonthSheet {
    data class Line(val category: String?, val currency: String) : MonthSheet
    data class Budget(val line: HouseholdLine?) : MonthSheet
    data object Missing : MonthSheet
    data object Categories : MonthSheet
}

@Composable
internal fun HouseholdMonthSection(overview: HouseholdOverviewState, paused: Boolean, settle: HouseholdSettleState, viewModel: HouseholdViewModel) {
    val month = overview.month ?: return
    var sheet by remember { mutableStateOf<MonthSheet?>(null) }
    val budgeted = month.lines.any { it.budget != null }

    PennyWiseCardV2(modifier = Modifier.fillMaxWidth(), contentPadding = Dimensions.Padding.card) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(
                stringResource(if (budgeted) R.string.household_left_this_month else R.string.household_spent_this_month),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val figure = if (budgeted) month.left else month.spent
            if (figure.isEmpty()) {
                Text(stringResource(R.string.household_nothing_yet), style = MaterialTheme.typography.bodyLarge)
            } else {
                // Signed: a line over its budget is money short, not money left. One currency at a time, so a
                // budget spent to exactly 0 still shows; one mask for all, which doesn't say how many there are.
                val text = if (AmountPrivacy.hidden) {
                    AmountPrivacy.MASK
                } else {
                    figure.values.sortedByDescending { it.amount.abs() }.joinToString(" · ") {
                        CurrencyFormatter.formatByCurrency(mapOf(it.currency to it), maskIfHidden = false, keepSign = budgeted)
                    }
                }
                Text(text, style = PennyWiseText.amountLarge)
            }
        }
    }

    if (overview.held.isNotEmpty()) {
        SectionHeaderV2(title = stringResource(R.string.household_waiting_for_you), subtitle = stringResource(R.string.household_waiting_for_you_body))
        GroupedList {
            overview.held.forEachIndexed { i, entry ->
                GroupedColumn(position = ListItemPosition.from(i, overview.held.size)) {
                    EntryLine(entry, overview.zone)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { viewModel.withdraw(entry.uid) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_keep_mine)) }
                        FilledTonalButton(onClick = { viewModel.share(entry.uid) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_share_one)) }
                    }
                }
            }
        }
    }

    SectionHeaderV2(
        title = stringResource(R.string.household_this_month),
        action = {
            TextButton(onClick = { sheet = MonthSheet.Budget(null) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_add_budget)) }
        }
    )
    if (month.lines.isEmpty()) {
        Text(stringResource(R.string.household_no_budgets), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    GroupedList {
        month.lines.forEachIndexed { i, line ->
            GroupedColumn(position = ListItemPosition.from(i, month.lines.size), onClick = { sheet = MonthSheet.Line(line.categoryUid, line.currency) }) {
                LineSummary(line, overview)
            }
        }
    }

    GroupedList {
        val rows = listOfNotNull(
            (R.string.household_add_missing to MonthSheet.Missing).takeIf { !paused },
            R.string.household_categories to MonthSheet.Categories
        )
        rows.forEachIndexed { i, (title, target) ->
            GroupedRow(position = ListItemPosition.from(i, rows.size), onClick = { sheet = target }) {
                RowLabels(title = stringResource(title))
            }
        }
    }

    when (val open = sheet) {
        null -> Unit
        is MonthSheet.Line -> month.lines.find { it.categoryUid == open.category && it.currency == open.currency }?.let { line ->
            LineSheet(
                line, overview, settle, suggested = month.suggestedDuplicates, onDismiss = { sheet = null }, onEditBudget = { sheet = MonthSheet.Budget(line) },
                onDuplicate = viewModel::withdraw, onSplit = viewModel::setSplit
            )
        }
        is MonthSheet.Budget -> BudgetSheet(open.line, overview, onDismiss = { sheet = null }, onSave = viewModel::setBudget)
        MonthSheet.Missing -> MissingSheet(overview, onDismiss = { sheet = null }, onAdd = viewModel::addMissing)
        MonthSheet.Categories -> CategoriesSheet(overview, onDismiss = { sheet = null }, onMap = viewModel::mapCategory)
    }
}

private fun HouseholdOverviewState.nameOf(line: HouseholdLine): String? = line.categoryUid?.let { names[it] }

@Composable
private fun HouseholdOverviewState.lineTitle(line: HouseholdLine) = nameOf(line) ?: stringResource(R.string.household_uncategorized)

@Composable
private fun HouseholdOverviewState.editorLabel(line: HouseholdLine): String? {
    val editor = line.budget?.editedByMemberUid ?: return null
    if (editor == myUid) return stringResource(R.string.household_set_by_you)
    return stringResource(R.string.household_set_by, members[editor]?.takeIf { it.isNotBlank() } ?: stringResource(R.string.household_partner_fallback))
}

@Composable
private fun LineSummary(line: HouseholdLine, overview: HouseholdOverviewState) {
    val budget = line.budget
    val spent = CurrencyFormatter.formatCurrency(line.spent, line.currency)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        RowLabels(
            title = overview.lineTitle(line),
            subtitle = budget?.let {
                listOfNotNull(stringResource(R.string.household_line_spent_of, spent, CurrencyFormatter.formatCurrency(it.amount, it.currency)), overview.editorLabel(line))
                    .joinToString(" · ")
            }
        )
        val left = line.left
        when {
            left == null -> Text(spent, style = PennyWiseText.amountRow)
            left.signum() < 0 -> Text(
                stringResource(R.string.household_line_over, CurrencyFormatter.formatCurrency(left.negate(), line.currency)),
                style = PennyWiseText.amountRow,
                color = MaterialTheme.colorScheme.error
            )
            else -> Text(stringResource(R.string.household_line_left, CurrencyFormatter.formatCurrency(left, line.currency)), style = PennyWiseText.amountRow)
        }
    }
    if (budget != null && budget.amount.signum() > 0) HideableMeter(hidden = AmountPrivacy.hidden) {
        val progress = line.spent.toFloat() / budget.amount.toFloat()
        WavyMeter(
            fraction = progress,
            color = if (progress > 1f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            dense = true
        )
    }
}

/** An entry as the Household screen shows it: merchant, when, amount. Never who, unless it's mine. */
@Composable
internal fun EntryLine(entry: HouseholdEntryEntity, zone: ZoneId, subtitleExtra: String? = null) {
    val time = Instant.ofEpochMilli(entry.occurredAt).atZone(zone).toLocalDateTime().format(AppDates.dateTimeFormatter())
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        RowLabels(title = entry.merchant, subtitle = listOfNotNull(time, subtitleExtra).joinToString(" · "))
        Text(CurrencyFormatter.formatCurrency(entry.amount, entry.currency), style = PennyWiseText.amountRow)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.dialog)
                .padding(bottom = Dimensions.Padding.dialog),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd)
        ) { content() }
    }
}

/** The expenses behind one line, this month. Only my own carry a fix, and (with settle-up on) their split. */
@Composable
private fun LineSheet(
    line: HouseholdLine,
    overview: HouseholdOverviewState,
    settle: HouseholdSettleState,
    suggested: Set<String>,
    onDismiss: () -> Unit,
    onEditBudget: () -> Unit,
    onDuplicate: (String) -> Unit,
    onSplit: (String, String?) -> Unit
) {
    var confirm by remember { mutableStateOf<String?>(null) }
    Sheet(onDismiss) {
        Text("${overview.lineTitle(line)} · ${line.currency}", style = MaterialTheme.typography.headlineSmall)
        LineSummary(line, overview)
        if (line.categoryUid != null) {
            OutlinedButton(onClick = onEditBudget, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (line.budget != null) R.string.household_edit_budget else R.string.household_add_budget))
            }
        }
        if (line.entries.isEmpty()) {
            Text(stringResource(R.string.household_line_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        GroupedList {
            line.entries.forEachIndexed { i, entry ->
                val mine = entry.authorMemberUid == overview.myUid
                GroupedColumn(position = ListItemPosition.from(i, line.entries.size)) {
                    val split = if (settle.on) splitLabel(entry, settle.myUid) else null
                    EntryLine(entry, overview.zone, subtitleExtra = listOfNotNull(stringResource(R.string.household_yours).takeIf { mine }, split).joinToString(" · ").ifEmpty { null })
                    if (entry.uid in suggested) {
                        Text(stringResource(R.string.household_possible_duplicate), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.warning)
                    }
                    if (mine) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            if (settle.on) SplitPicker(entry, settle.myShare, onSplit)
                            TextButton(onClick = { confirm = entry.uid }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_mark_duplicate)) }
                        }
                    }
                }
            }
        }
    }
    confirm?.let { uid ->
        ConfirmDialog(R.string.household_duplicate_confirm_title, R.string.household_duplicate_confirm_body, R.string.household_mark_duplicate, onDismiss = { confirm = null }) {
            confirm = null
            onDuplicate(uid)
        }
    }
}

/** My share of an entry ("Your share 40%"), or "Joint money"; nothing for a rule this version can't read. */
@Composable
private fun splitLabel(entry: HouseholdEntryEntity, me: String): String? {
    if (entry.splitRule == HouseholdSettle.JOINT) return stringResource(R.string.household_split_joint_short)
    val payerShare = HouseholdSettle.payerShare(entry.splitRule) ?: return null
    val payer = entry.paidByMemberUid ?: entry.authorMemberUid
    return stringResource(R.string.household_split_share, if (payer == me) payerShare else 100 - payerShare)
}

/** The split of one of my entries: our default, half each, or joint money. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SplitPicker(entry: HouseholdEntryEntity, myShare: Int, onSplit: (String, String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // The payer is me, so a rule is my share.
    val current = HouseholdSettle.payerShare(entry.splitRule)
    val options = listOfNotNull(
        // An earlier default it still carries, so it shows checked rather than repriced by a tap.
        (entry.splitRule to stringResource(R.string.household_split_share, current ?: 0)).takeIf { current != null && current != myShare && current != HouseholdSettle.HALF },
        (myShare.toString() to stringResource(R.string.household_split_default, myShare)).takeIf { myShare != HouseholdSettle.HALF },
        null as String? to stringResource(R.string.household_split_half),
        HouseholdSettle.JOINT to stringResource(R.string.household_split_joint)
    )
    Box {
        TextButton(onClick = { open = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_split_change)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
            options.forEachIndexed { index, (rule, label) ->
                SelectableDropdownMenuItem(
                    selected = rule == entry.splitRule,
                    text = { Text(label) },
                    shapes = MenuDefaults.itemShape(index, options.size),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) },
                    onClick = {
                        onSplit(entry.uid, rule)
                        open = false
                    }
                )
            }
        }
    }
}

/** A new budget line, or the limit of an existing one (whose category and currency stay as they are). */
@Composable
private fun BudgetSheet(line: HouseholdLine?, overview: HouseholdOverviewState, onDismiss: () -> Unit, onSave: (CategoryOption, String, String) -> Boolean) {
    val existing = line?.categoryUid?.let { CategoryOption(it, overview.nameOf(line) ?: "") }
    var category by remember { mutableStateOf(existing) }
    var currency by rememberSaveable { mutableStateOf(line?.currency ?: overview.defaultCurrency) }
    val amount = rememberTextFieldState(line?.budget?.amount?.toPlainString().orEmpty())
    var invalid by remember { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text(stringResource(R.string.household_budget_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.household_budget_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (line == null) {
            CategoryField(overview.options, category, onSelect = { category = it })
            CurrencyDropdown(selectedCurrency = currency, onCurrencySelected = { currency = it })
        } else {
            Text("${overview.lineTitle(line)} · ${line.currency}", style = MaterialTheme.typography.titleMedium)
        }
        AmountField(amount, R.string.household_budget_amount, invalid)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End), modifier = Modifier.fillMaxWidth()) {
            if (line?.budget != null && existing != null) {
                TextButton(onClick = { if (onSave(existing, line.currency, "")) onDismiss() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.household_budget_remove), color = MaterialTheme.colorScheme.error)
                }
            }
            Button(
                onClick = { category?.let { if (onSave(it, currency, amount.text.toString())) onDismiss() else invalid = true } },
                enabled = category != null && amount.text.isNotBlank(),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.household_save)) }
        }
    }
}

@Composable
private fun MissingSheet(overview: HouseholdOverviewState, onDismiss: () -> Unit, onAdd: (String, String, String, CategoryOption?) -> Boolean) {
    var category by remember { mutableStateOf<CategoryOption?>(null) }
    var currency by rememberSaveable { mutableStateOf(overview.defaultCurrency) }
    val amount = rememberTextFieldState()
    val description = rememberTextFieldState()
    var invalid by remember { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text(stringResource(R.string.household_add_missing), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.household_add_missing_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountField(amount, R.string.household_missing_amount, invalid)
        CurrencyDropdown(selectedCurrency = currency, onCurrencySelected = { currency = it })
        OutlinedTextField(
            state = description,
            label = { Text(stringResource(R.string.household_missing_description)) },
            // Bounded, so one record can't outgrow a mailbox batch.
            inputTransformation = InputTransformation.maxLength(MAX_DESCRIPTION),
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedField.shape
        )
        CategoryField(overview.options, category, onSelect = { category = it })
        Button(
            onClick = { if (onAdd(amount.text.toString(), currency, description.text.toString(), category)) onDismiss() else invalid = true },
            enabled = amount.text.isNotBlank() && description.text.isNotBlank(),
            modifier = Modifier.align(Alignment.End),
            shapes = ButtonDefaults.shapes()
        ) { Text(stringResource(R.string.household_add)) }
    }
}

/** My categories and the household line each feeds; by default the one of the same name. */
@Composable
private fun CategoriesSheet(overview: HouseholdOverviewState, onDismiss: () -> Unit, onMap: (String, CategoryOption?) -> Unit) {
    Sheet(onDismiss) {
        Text(stringResource(R.string.household_categories), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.household_categories_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        overview.mapping.forEach { (local, target) ->
            CategoryField(
                options = overview.options,
                selected = overview.options.find { it.name == target },
                onSelect = { onMap(local, it) },
                label = local,
                none = stringResource(R.string.household_categories_same)
            )
        }
    }
}

@Composable
internal fun AmountField(state: androidx.compose.foundation.text.input.TextFieldState, label: Int, invalid: Boolean) {
    OutlinedTextField(
        state = state,
        label = { Text(stringResource(label)) },
        isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        lineLimits = TextFieldLineLimits.SingleLine,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedField.shape
    )
}

/** A read-only picker of household categories; [none], when given, is offered first and picks null. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryField(
    options: List<CategoryOption>,
    selected: CategoryOption?,
    onSelect: (CategoryOption?) -> Unit,
    label: String = stringResource(R.string.household_budget_category),
    none: String? = null
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected?.name ?: none.orEmpty(),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            shape = RoundedField.shape
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, shape = MaterialTheme.shapes.large) {
            none?.let {
                DropdownMenuItem(text = { Text(it) }, onClick = {
                    onSelect(null)
                    expanded = false
                })
            }
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option.name) }, onClick = {
                    onSelect(option)
                    expanded = false
                })
            }
        }
    }
}
