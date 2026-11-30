package com.pennywiseai.tracker.presentation.household

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.household.BillStatus
import com.pennywiseai.tracker.presentation.transactions.CurrencyDropdown
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.warning
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.toUtcDate
import com.pennywiseai.tracker.utils.toUtcMillis
import java.time.Instant
import java.time.LocalDate

/*
 * Shared bills: what's due next, who handles it and how the last one went. One tap
 * opens the bill's actions (mark paid, skip, hand over, edit, end).
 */

private const val MAX_BILL_NAME = 80
private val PERIODS = listOf(1, 3, 12)

private sealed interface BillSheet {
    data class Actions(val uid: String) : BillSheet
    data class Edit(val uid: String?) : BillSheet
}

@Composable
internal fun HouseholdBillsSection(state: HouseholdBillsState, paused: Boolean, defaultCurrency: String, viewModel: HouseholdViewModel) {
    var sheet by remember { mutableStateOf<BillSheet?>(null) }
    SectionHeaderV2(
        title = stringResource(R.string.household_bills),
        subtitle = stringResource(R.string.household_bills_body),
        action = { TextButton(onClick = { sheet = BillSheet.Edit(null) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_add_bill)) } }
    )
    if (state.bills.isEmpty()) {
        Text(stringResource(R.string.household_no_bills), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // Also with no bills: a partner's new one may be what hasn't arrived.
    if (state.stale) {
        Text(
            state.lastSynced?.let { stringResource(R.string.household_bills_stale, DateUtils.getRelativeTimeSpanString(it).toString()) }
                ?: stringResource(R.string.household_bills_never_synced),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.warning
        )
    }
    GroupedList {
        state.bills.forEachIndexed { i, status ->
            GroupedRow(position = ListItemPosition.from(i, state.bills.size), onClick = { sheet = BillSheet.Actions(status.bill.uid) }) {
                RowLabels(
                    title = status.bill.name,
                    subtitle = state.summary(status),
                    subtitleColor = if (status.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(status.amountText(), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }

    when (val open = sheet) {
        null -> Unit
        is BillSheet.Actions -> state.bills.find { it.bill.uid == open.uid }?.let { status ->
            BillActionsSheet(status, state, paused, viewModel, onDismiss = { sheet = null }, onEdit = { sheet = BillSheet.Edit(open.uid) })
        }
        is BillSheet.Edit -> if (open.uid == null) {
            BillEditSheet(null, state, defaultCurrency, viewModel, onDismiss = { sheet = null })
        } else {
            // Ended meanwhile: the editor goes, rather than turning into a new bill.
            state.bills.find { it.bill.uid == open.uid }?.let { BillEditSheet(it, state, defaultCurrency, viewModel, onDismiss = { sheet = null }) }
        }
    }
}

@Composable
private fun BillStatus.amountText() = bill.amount?.let { CurrencyFormatter.formatCurrency(it, bill.currency) } ?: stringResource(R.string.household_bill_varies)

@Composable
private fun HouseholdBillsState.nameOf(uid: String) = members[uid]?.takeIf { it.isNotBlank() } ?: stringResource(R.string.household_partner_fallback)

/** "Due 5 Dec · You handle it · Paid by Sam, 5 Nov". */
@Composable
private fun HouseholdBillsState.summary(status: BillStatus): String {
    val formatter = AppDates.dateFormatter()
    val due = stringResource(if (status.overdue) R.string.household_bill_overdue else R.string.household_bill_due, status.due.format(formatter))
    val who = if (status.bill.assigneeMemberUid == myUid) {
        stringResource(R.string.household_bill_you_handle)
    } else {
        stringResource(R.string.household_bill_they_handle, nameOf(status.bill.assigneeMemberUid))
    }
    val last = status.last?.let { e ->
        val on = Instant.ofEpochMilli(e.at).atZone(zone).toLocalDate().format(formatter)
        when {
            e.skipped -> stringResource(R.string.household_bill_skipped, on)
            e.authorMemberUid == myUid -> stringResource(R.string.household_bill_paid_by_you, on)
            else -> stringResource(R.string.household_bill_paid_by, nameOf(e.authorMemberUid), on)
        }
    }
    return listOfNotNull(due, who, last).joinToString(" · ")
}

@Composable
private fun BillActionsSheet(status: BillStatus, state: HouseholdBillsState, paused: Boolean, viewModel: HouseholdViewModel, onDismiss: () -> Unit, onEdit: () -> Unit) {
    var confirmEnd by remember { mutableStateOf(false) }
    val bill = status.bill
    Sheet(onDismiss) {
        Text(bill.name, style = MaterialTheme.typography.headlineSmall)
        Text(status.amountText(), style = MaterialTheme.typography.titleMedium)
        Text(state.summary(status), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Paused: a payment is mine to share, so none goes out (as with a missing charge).
        if (!paused) FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = {
                viewModel.markBill(status, skipped = true)
                onDismiss()
            }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_bill_skip)) }
            Button(onClick = {
                viewModel.markBill(status, skipped = false)
                onDismiss()
            }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_bill_mark_paid)) }
        }
        // Hand it over, or take it back: whoever holds the bill gets the reminder.
        val handTo = when {
            bill.assigneeMemberUid != state.myUid -> state.myUid to stringResource(R.string.household_bill_take_over)
            state.partnerUid != null -> state.partnerUid to stringResource(R.string.household_bill_hand_to, state.nameOf(state.partnerUid))
            else -> null
        }
        val rows = listOfNotNull(
            handTo?.let { (uid, label) -> label to { viewModel.reassignBill(bill.uid, uid); onDismiss() } },
            stringResource(R.string.household_bill_edit) to onEdit,
            stringResource(R.string.household_bill_end) to { confirmEnd = true }
        )
        GroupedList {
            rows.forEachIndexed { i, (label, action) ->
                GroupedRow(position = ListItemPosition.from(i, rows.size), onClick = action) {
                    RowLabels(title = label, titleColor = if (i == rows.lastIndex) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
    if (confirmEnd) {
        ConfirmDialog(R.string.household_bill_end_confirm_title, R.string.household_bill_end_confirm_body, R.string.household_bill_end, onDismiss = { confirmEnd = false }) {
            confirmEnd = false
            viewModel.endBill(bill.uid)
            onDismiss()
        }
    }
}

/**
 * A new bill, or an existing one as it was when opened. Save changes only the fields edited here, so a
 * partner's hand-over or paid mark synced meanwhile stands (its schedule moves only if the date or period is changed).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BillEditSheet(status: BillStatus?, state: HouseholdBillsState, defaultCurrency: String, viewModel: HouseholdViewModel, onDismiss: () -> Unit) {
    val bill = remember { status?.bill }
    val name = rememberTextFieldState(bill?.name.orEmpty())
    val amount = rememberTextFieldState(bill?.amount?.toPlainString().orEmpty())
    var currency by rememberSaveable { mutableStateOf(bill?.currency ?: defaultCurrency) }
    val shownDue = remember { status?.due ?: LocalDate.now(state.zone) }
    var due by rememberSaveable { mutableStateOf(shownDue) }
    var every by rememberSaveable { mutableIntStateOf(bill?.everyMonths ?: 1) }
    var assignee by rememberSaveable { mutableStateOf(bill?.assigneeMemberUid ?: state.myUid) }
    var invalid by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text(stringResource(if (bill == null) R.string.household_bill_new else R.string.household_bill_edit_title), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            state = name,
            label = { Text(stringResource(R.string.household_bill_name)) },
            // Bounded, as the other phone accepts it.
            inputTransformation = InputTransformation.maxLength(MAX_BILL_NAME),
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedField.shape
        )
        AmountField(amount, R.string.household_bill_amount, invalid)
        CurrencyDropdown(selectedCurrency = currency, onCurrencySelected = { currency = it })
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.household_bill_next_due, due.format(AppDates.dateFormatter())))
        }
        ConnectedChoiceRow(
            options = PERIODS,
            selected = every,
            onSelect = { every = it },
            label = {
                stringResource(
                    when (it) {
                        3 -> R.string.household_bill_quarterly
                        12 -> R.string.household_bill_yearly
                        else -> R.string.household_bill_monthly
                    }
                )
            }
        )
        val people = listOfNotNull(state.myUid, state.partnerUid ?: bill?.assigneeMemberUid?.takeIf { it != state.myUid })
        if (people.size > 1) {
            Text(stringResource(R.string.household_bill_who), style = MaterialTheme.typography.labelLarge)
            ConnectedChoiceRow(
                options = people,
                selected = assignee,
                onSelect = { assignee = it },
                label = { if (it == state.myUid) stringResource(R.string.household_bill_me) else state.nameOf(it) }
            )
        }
        Button(
            onClick = {
                // Unchanged, the bill keeps its own schedule (31 Jan stays the month's end); a new date or period starts on the date shown.
                val firstDue = if (bill != null && due == shownDue && every == bill.everyMonths) bill.firstDue else due
                if (viewModel.saveBill(bill, name.text.toString(), amount.text.toString(), currency, firstDue, every, assignee)) onDismiss() else invalid = true
            },
            enabled = name.text.isNotBlank(),
            modifier = Modifier.align(Alignment.End),
            shapes = ButtonDefaults.shapes()
        ) { Text(stringResource(R.string.household_save)) }
    }
    if (picking) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = due.toUtcMillis())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { due = it.toUtcDate() }
                    picking = false
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_bill_pick_date)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_cancel)) } }
        ) { DatePicker(state = picker) }
    }
}
