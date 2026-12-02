package com.pennywiseai.tracker.presentation.household

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.household.SharedGoal
import com.pennywiseai.tracker.presentation.plan.PlanIconBadge
import com.pennywiseai.tracker.presentation.transactions.CurrencyDropdown
import com.pennywiseai.tracker.ui.components.HideableMeter
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.WavyMeter
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.toUtcDate
import com.pennywiseai.tracker.utils.toUtcMillis
import java.time.Instant
import java.time.LocalDate

/*
 * Shared goals: saved of target in the goal's one currency, and what each of us put in.
 * A goal opens its contributions, "Add money", edit and remove. Nothing here moves money.
 */

private const val MAX_GOAL_NAME = 80

private sealed interface GoalSheet {
    data class Detail(val uid: String) : GoalSheet
    data class Edit(val uid: String?) : GoalSheet
    class Contribute(val uid: String) : GoalSheet
}

@Composable
internal fun HouseholdGoalsSection(state: HouseholdGoalsState, paused: Boolean, defaultCurrency: String, viewModel: HouseholdViewModel) {
    var sheet by remember { mutableStateOf<GoalSheet?>(null) }
    SectionHeaderV2(
        title = stringResource(R.string.household_goals),
        subtitle = stringResource(R.string.household_goals_body),
        action = { TextButton(onClick = { sheet = GoalSheet.Edit(null) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_add_goal)) } }
    )
    if (state.goals.isEmpty()) {
        Text(stringResource(R.string.household_no_goals), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    GroupedList {
        state.goals.forEachIndexed { i, shared ->
            GroupedRow(position = ListItemPosition.from(i, state.goals.size), onClick = { sheet = GoalSheet.Detail(shared.goal.uid) }) {
                PlanIconBadge(icon = Icons.Default.Savings, color = MaterialTheme.colorScheme.primary, index = i)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(shared.goal.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOfNotNull(shared.savedOf(), shared.goal.deadline?.let { stringResource(R.string.household_goal_by, it.format(AppDates.dateFormatter())) })
                            .joinToString(" · "),
                        style = PennyWiseText.rowSubtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HideableMeter(hidden = AmountPrivacy.hidden) {
                        WavyMeter(fraction = shared.fraction(), color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, dense = true)
                    }
                    Text(state.perMember(shared), style = PennyWiseText.rowSubtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    // A goal removed meanwhile (a partner's edit arrived): its sheet goes.
    fun live(uid: String) = state.goals.find { it.goal.uid == uid }
    when (val open = sheet) {
        null -> Unit
        is GoalSheet.Detail -> live(open.uid)?.let { shared ->
            GoalDetailSheet(
                shared, state, paused, viewModel,
                onDismiss = { sheet = null },
                onEdit = { sheet = GoalSheet.Edit(open.uid) },
                onAdd = { sheet = GoalSheet.Contribute(open.uid) }
            )
        }
        is GoalSheet.Edit -> if (open.uid == null) {
            GoalEditSheet(null, defaultCurrency, viewModel, onDismiss = { sheet = null })
        } else {
            live(open.uid)?.let { GoalEditSheet(it, defaultCurrency, viewModel, onDismiss = { sheet = null }) }
        }
        is GoalSheet.Contribute -> live(open.uid)?.let {
            ContributeSheet(it, viewModel, onDismiss = { if (sheet === open) sheet = GoalSheet.Detail(open.uid) })
        }
    }
}

@Composable
private fun SharedGoal.savedOf() = stringResource(
    R.string.household_goal_saved_of,
    CurrencyFormatter.formatCurrency(saved, goal.currency),
    CurrencyFormatter.formatCurrency(goal.target, goal.currency)
)

private fun SharedGoal.fraction() = if (goal.target.signum() > 0) saved.toFloat() / goal.target.toFloat() else 0f

@Composable
private fun HouseholdGoalsState.nameOf(uid: String) =
    if (uid == myUid) stringResource(R.string.household_goal_you) else members[uid]?.takeIf { it.isNotBlank() } ?: stringResource(R.string.household_partner_fallback)

/** "You AED 1,000 · Sam AED 367.25", me first: what each of us put in. */
@Composable
private fun HouseholdGoalsState.perMember(shared: SharedGoal): String {
    if (shared.byMember.isEmpty()) return stringResource(R.string.household_goal_nothing_yet)
    return shared.byMember.entries.sortedBy { it.key != myUid }.map { (uid, amount) ->
        stringResource(R.string.household_goal_member_put, nameOf(uid), CurrencyFormatter.formatCurrency(amount, shared.goal.currency))
    }.joinToString(" · ")
}

@Composable
private fun GoalDetailSheet(
    shared: SharedGoal,
    state: HouseholdGoalsState,
    paused: Boolean,
    viewModel: HouseholdViewModel,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onAdd: () -> Unit
) {
    var confirmRemove by remember { mutableStateOf(false) }
    var confirmUndo by remember { mutableStateOf<String?>(null) }
    val goal = shared.goal
    Sheet(onDismiss) {
        Text(goal.name, style = MaterialTheme.typography.headlineSmall)
        Text(CurrencyFormatter.formatCurrency(shared.saved, goal.currency), style = PennyWiseText.amountLarge)
        Text(
            listOfNotNull(
                stringResource(R.string.household_goal_saved_of, CurrencyFormatter.formatCurrency(shared.saved, goal.currency), CurrencyFormatter.formatCurrency(goal.target, goal.currency)),
                goal.deadline?.let { stringResource(R.string.household_goal_by, it.format(AppDates.dateFormatter())) }
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HideableMeter(hidden = AmountPrivacy.hidden) {
            WavyMeter(fraction = shared.fraction(), color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        }
        Text(state.perMember(shared), style = MaterialTheme.typography.bodyMedium)
        // Paused: money I put in is mine to share, so none is recorded (as with a bill payment).
        if (!paused) {
            Button(onClick = onAdd, modifier = Modifier.align(Alignment.End), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_goal_add_money)) }
        }
        if (shared.contributions.isNotEmpty()) {
            GroupedList {
                shared.contributions.forEachIndexed { i, c ->
                    val from = if (c.originalAmount != null && c.originalCurrency != null) {
                        stringResource(R.string.household_goal_from, CurrencyFormatter.formatCurrency(c.originalAmount, c.originalCurrency))
                    } else {
                        null
                    }
                    GroupedRow(position = ListItemPosition.from(i, shared.contributions.size)) {
                        RowLabels(
                            title = state.nameOf(c.authorMemberUid),
                            subtitle = listOfNotNull(Instant.ofEpochMilli(c.at).atZone(state.zone).toLocalDate().format(AppDates.dateFormatter()), from).joinToString(" · ")
                        )
                        Text(CurrencyFormatter.formatCurrency(c.amount!!, goal.currency), style = PennyWiseText.amountRow)
                        if (!paused && c.authorMemberUid == state.myUid) {
                            TextButton(onClick = { confirmUndo = c.uid }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_settle_undo)) }
                        }
                    }
                }
            }
        }
        GroupedList {
            GroupedRow(position = ListItemPosition.Top, onClick = onEdit) { RowLabels(title = stringResource(R.string.household_goal_edit)) }
            GroupedRow(position = ListItemPosition.Bottom, onClick = { confirmRemove = true }) {
                RowLabels(title = stringResource(R.string.household_goal_remove), titleColor = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirmRemove) {
        ConfirmDialog(R.string.household_goal_remove_title, R.string.household_goal_remove_body, R.string.household_goal_remove, onDismiss = { confirmRemove = false }) {
            confirmRemove = false
            viewModel.removeGoal(goal.uid)
            onDismiss()
        }
    }
    confirmUndo?.let { uid ->
        ConfirmDialog(R.string.household_goal_undo_title, R.string.household_goal_undo_body, R.string.household_settle_undo, onDismiss = { confirmUndo = null }) {
            confirmUndo = null
            viewModel.undoContribution(uid)
        }
    }
}

/**
 * A new goal, or an existing one as it was when opened. Save changes only the fields edited here, so a partner's
 * edit synced meanwhile stands. The currency is chosen once, so every contribution keeps counting.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GoalEditSheet(shared: SharedGoal?, defaultCurrency: String, viewModel: HouseholdViewModel, onDismiss: () -> Unit) {
    val goal = remember { shared?.goal }
    val name = rememberTextFieldState(goal?.name.orEmpty())
    val target = rememberTextFieldState(goal?.target?.toPlainString().orEmpty())
    var currency by rememberSaveable { mutableStateOf(goal?.currency ?: defaultCurrency) }
    var deadline by rememberSaveable { mutableStateOf(goal?.deadline) }
    var invalid by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text(stringResource(if (goal == null) R.string.household_goal_new else R.string.household_goal_edit_title), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            state = name,
            label = { Text(stringResource(R.string.household_goal_name)) },
            // Bounded, as the other phone accepts it.
            inputTransformation = InputTransformation.maxLength(MAX_GOAL_NAME),
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedField.shape
        )
        AmountField(target, R.string.household_goal_target, invalid)
        if (goal == null) {
            CurrencyDropdown(selectedCurrency = currency, onCurrencySelected = { currency = it })
        } else {
            Text(stringResource(R.string.household_goal_currency_kept, goal.currency), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
            Text(deadline?.let { stringResource(R.string.household_goal_by, it.format(AppDates.dateFormatter())) } ?: stringResource(R.string.household_goal_set_deadline))
        }
        Button(
            onClick = {
                if (viewModel.saveGoal(goal, name.text.toString(), target.text.toString(), currency, deadline)) onDismiss() else invalid = true
            },
            enabled = name.text.isNotBlank() && target.text.isNotBlank(),
            modifier = Modifier.align(Alignment.End),
            shapes = ButtonDefaults.shapes()
        ) { Text(stringResource(R.string.household_save)) }
    }
    if (picking) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = (deadline ?: LocalDate.now().plusYears(1)).toUtcMillis())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { deadline = it.toUtcDate() }
                    picking = false
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_bill_pick_date)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    deadline = null
                    picking = false
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_goal_no_deadline)) }
            }
        ) { DatePicker(state = picker) }
    }
}

/** "Add money": an amount in any currency; another one than the goal's is converted at the latest available rate and frozen. */
@Composable
private fun ContributeSheet(shared: SharedGoal, viewModel: HouseholdViewModel, onDismiss: () -> Unit) {
    val goal = shared.goal
    val amount = rememberTextFieldState()
    var currency by rememberSaveable { mutableStateOf(goal.currency) }
    var invalid by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    Sheet(onDismiss) {
        Text(goal.name, style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.household_goal_add_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountField(amount, R.string.household_goal_amount, invalid)
        CurrencyDropdown(selectedCurrency = currency, onCurrencySelected = { currency = it })
        if (currency != goal.currency) {
            Text(stringResource(R.string.household_goal_convert_hint, goal.currency), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        error?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = {
                // One tap, one contribution: each records a new one.
                busy = true
                error = null
                invalid = !viewModel.contribute(goal, amount.text.toString(), currency) { failure ->
                    if (failure == null) onDismiss() else {
                        busy = false
                        error = failure
                    }
                }
                if (invalid) busy = false
            },
            enabled = !busy && amount.text.isNotBlank(),
            modifier = Modifier.align(Alignment.End),
            shapes = ButtonDefaults.shapes()
        ) { Text(stringResource(R.string.household_goal_add_money)) }
    }
}
