package com.pennywiseai.tracker.presentation.household

import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.household.HouseholdSettle
import com.pennywiseai.tracker.ui.components.PreferenceSwitch
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.warning
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.Money
import java.time.Instant
import kotlin.math.roundToInt

/*
 * Settle-up: who owes whom, one line per currency (never converted or blended).
 * A line opens "Mark as settled" for money that already moved; a settlement can
 * be undone. Nothing here moves money.
 */

private sealed interface SettleSheet {
    /** [owedToMe]: the direction shown when it opened. */
    data class Settle(val currency: String, val owedToMe: Boolean) : SettleSheet
    data object Split : SettleSheet
    data object History : SettleSheet
}

@Composable
internal fun HouseholdSettleSection(state: HouseholdSettleState, paused: Boolean, viewModel: HouseholdViewModel) {
    val settle = state.settle ?: return
    var sheet by remember { mutableStateOf<SettleSheet?>(null) }
    SectionHeaderV2(title = stringResource(R.string.household_settle), subtitle = stringResource(R.string.household_settle_body))
    val switch = @Composable { position: ListItemPosition ->
        PreferenceSwitch(
            title = stringResource(R.string.household_settle_switch),
            subtitle = stringResource(R.string.household_settle_switch_body),
            checked = state.on,
            onCheckedChange = viewModel::setSettleUp,
            position = position
        )
    }
    if (!state.on) {
        GroupedList { switch(ListItemPosition.Single) }
        return
    }
    val partner = state.partnerLabel()

    if (settle.balances.isEmpty()) {
        Text(stringResource(R.string.household_settle_even), style = MaterialTheme.typography.bodyLarge)
    }
    val balances = settle.balances.values.sortedBy { it.currency }
    GroupedList {
        balances.forEachIndexed { i, balance ->
            // Paused: a settlement is mine to share, so none is recorded (as with a bill payment).
            GroupedRow(position = ListItemPosition.from(i, balances.size), onClick = if (paused) null else ({ sheet = SettleSheet.Settle(balance.currency, balance.amount.signum() > 0) })) {
                RowLabels(
                    title = stringResource(if (balance.amount.signum() > 0) R.string.household_settle_they_owe else R.string.household_settle_you_owe, partner),
                    subtitle = if (paused) null else stringResource(R.string.household_settle_tap)
                )
                Text(CurrencyFormatter.formatCurrency(balance.amount.abs(), balance.currency), style = PennyWiseText.amountRow)
            }
        }
    }

    if (settle.changedAfterSettling.isNotEmpty()) {
        Text(stringResource(R.string.household_settle_changed), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.warning)
        GroupedList {
            settle.changedAfterSettling.forEachIndexed { i, entry ->
                GroupedColumn(position = ListItemPosition.from(i, settle.changedAfterSettling.size)) { EntryLine(entry, state.zone) }
            }
        }
    }

    GroupedList {
        GroupedRow(position = ListItemPosition.Top, onClick = { sheet = SettleSheet.Split }) {
            RowLabels(
                title = stringResource(R.string.household_settle_split),
                subtitle = stringResource(R.string.household_settle_split_value, state.myShare, partner, 100 - state.myShare)
            )
        }
        if (settle.settlements.isNotEmpty()) {
            GroupedRow(position = ListItemPosition.Middle, onClick = { sheet = SettleSheet.History }) {
                RowLabels(
                    title = stringResource(R.string.household_settle_history),
                    subtitle = pluralStringResource(R.plurals.household_settle_history_count, settle.settlements.size, settle.settlements.size)
                )
            }
        }
        switch(ListItemPosition.Bottom)
    }

    when (val open = sheet) {
        null -> Unit
        // Settled or turned the other way meanwhile (a partner's record arrived): the sheet goes.
        is SettleSheet.Settle -> when (val balance = settle.balances[open.currency]?.takeIf { (it.amount.signum() > 0) == open.owedToMe }) {
            null -> LaunchedEffect(open) { sheet = null }
            else -> SettleAmountSheet(balance, partner, viewModel, onDismiss = { sheet = null })
        }
        SettleSheet.Split -> SplitSheet(state, partner, viewModel, onDismiss = { sheet = null })
        SettleSheet.History -> HistorySheet(settle.settlements, state, paused, viewModel, onDismiss = { sheet = null })
    }
}

@Composable
private fun HouseholdSettleState.partnerLabel() = partnerName.ifBlank { stringResource(R.string.household_partner_fallback) }

/** The amount owed, ready to record whole (blank while amounts are hidden); changed, it records part of it. */
@Composable
private fun SettleAmountSheet(balance: Money, partner: String, viewModel: HouseholdViewModel, onDismiss: () -> Unit) {
    val amount = rememberTextFieldState(if (AmountPrivacy.hidden) "" else balance.amount.abs().toPlainString())
    var invalid by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // Hidden while open (a shake): the figure goes with the rest.
    LaunchedEffect(AmountPrivacy.hidden) { if (AmountPrivacy.hidden) amount.clearText() }
    Sheet(onDismiss) {
        Text(stringResource(R.string.household_settle_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(if (balance.amount.signum() > 0) R.string.household_settle_they_owe else R.string.household_settle_you_owe, partner),
            style = MaterialTheme.typography.titleMedium
        )
        Text(CurrencyFormatter.formatCurrency(balance.amount.abs(), balance.currency), style = PennyWiseText.amountLarge)
        Text(stringResource(R.string.household_settle_sheet_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountField(amount, R.string.household_settle_amount, invalid)
        if (failed) Text(stringResource(R.string.household_settle_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Button(
            onClick = {
                // One tap, one settlement: each records a new one.
                busy = true
                invalid = !viewModel.settle(balance, amount.text.toString()) { stored ->
                    if (stored) onDismiss() else {
                        busy = false
                        failed = true
                    }
                }
                if (invalid) busy = false
            },
            enabled = !busy && amount.text.isNotBlank(),
            modifier = Modifier.align(Alignment.End),
            shapes = ButtonDefaults.shapes()
        ) { Text(stringResource(R.string.household_settle_title)) }
    }
}

/** The household default: my share of what either of us pays, in steps of 5%. */
@Composable
private fun SplitSheet(state: HouseholdSettleState, partner: String, viewModel: HouseholdViewModel, onDismiss: () -> Unit) {
    var share by rememberSaveable { mutableIntStateOf(state.myShare.coerceIn(MIN_SHARE, MAX_SHARE)) }
    Sheet(onDismiss) {
        Text(stringResource(R.string.household_settle_split), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.household_settle_split_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.household_settle_split_value, share, partner, 100 - share), style = MaterialTheme.typography.titleMedium)
        Slider(
            value = share.toFloat(),
            onValueChange = { share = (it / STEP).roundToInt() * STEP },
            valueRange = MIN_SHARE.toFloat()..MAX_SHARE.toFloat(),
            steps = (MAX_SHARE - MIN_SHARE) / STEP - 1
        )
        Button(onClick = {
            viewModel.setDefaultSplit(share)
            onDismiss()
        }, modifier = Modifier.align(Alignment.End), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_save)) }
    }
}

@Composable
private fun HistorySheet(settlements: List<HouseholdEventEntity>, state: HouseholdSettleState, paused: Boolean, viewModel: HouseholdViewModel, onDismiss: () -> Unit) {
    var confirm by remember { mutableStateOf<String?>(null) }
    val partner = state.partnerLabel()
    Sheet(onDismiss) {
        Text(stringResource(R.string.household_settle_history), style = MaterialTheme.typography.headlineSmall)
        GroupedList {
            settlements.forEachIndexed { i, s ->
                val amount = CurrencyFormatter.formatCurrency(s.amount!!, s.currency!!)
                val fromPartner = HouseholdSettle.parties(s.uid)?.first != state.myUid
                GroupedRow(position = ListItemPosition.from(i, settlements.size)) {
                    RowLabels(
                        title = stringResource(if (fromPartner) R.string.household_settle_they_paid else R.string.household_settle_you_paid, partner, amount),
                        subtitle = Instant.ofEpochMilli(s.at).atZone(state.zone).toLocalDate().format(AppDates.dateFormatter())
                    )
                    if (!paused) TextButton(onClick = { confirm = s.uid }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_settle_undo)) }
                }
            }
        }
    }
    confirm?.let { uid ->
        ConfirmDialog(R.string.household_settle_undo_title, R.string.household_settle_undo_body, R.string.household_settle_undo, onDismiss = { confirm = null }) {
            confirm = null
            viewModel.undoSettlement(uid)
            if (settlements.size == 1) onDismiss()
        }
    }
}

private const val STEP = 5
private const val MIN_SHARE = 10
private const val MAX_SHARE = 90
