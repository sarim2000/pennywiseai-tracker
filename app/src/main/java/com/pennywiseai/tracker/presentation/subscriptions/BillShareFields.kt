package com.pennywiseai.tracker.presentation.subscriptions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal

/** A people count: digits only, at most two. */
private val PEOPLE_COUNT_INPUT = InputTransformation {
    val typed = asCharSequence().toString()
    val filtered = typed.filter { it.isDigit() }.take(2)
    if (filtered != typed) replace(0, length, filtered)
}

/**
 * The edit sheet's "Shared with others" section: not shared, a fixed share of
 * yours (at most the bill), or the bill split equally between a number of people.
 * [billAmount] is the bill as typed in the sheet, null while it's unreadable.
 */
@Composable
internal fun BillShareFields(
    share: BillShareInput,
    onShareChange: (BillShareInput) -> Unit,
    billAmount: BigDecimal?,
    currency: String,
    error: BillShareError?,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.bill_share_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.bill_share_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ConnectedChoiceRow(
            options = BillShareMode.entries,
            selected = share.mode,
            onSelect = { onShareChange(share.copy(mode = it)) },
            label = { mode ->
                stringResource(
                    when (mode) {
                        BillShareMode.NONE -> R.string.bill_share_mode_none
                        BillShareMode.FIXED -> R.string.bill_share_mode_fixed
                        BillShareMode.EQUAL -> R.string.bill_share_mode_equal
                    }
                )
            },
        )
        when (share.mode) {
            BillShareMode.NONE -> Unit
            BillShareMode.FIXED -> {
                val amount = rememberAmountEntry(
                    share.amountText,
                    { onShareChange(share.copy(amountText = it.filter { c -> c.isDigit() || c == '.' })) },
                    currency
                )
                val amountSum = amount.sumHint
                val tooHigh = error == BillShareError.AMOUNT_TOO_HIGH && billAmount != null
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = amount.state,
                    inputTransformation = amount.inputTransformation,
                    label = { Text(stringResource(R.string.bill_share_amount, currency)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    supportingText = amountSum.orSupporting(
                        if (tooHigh) {
                            {
                                Text(
                                    stringResource(
                                        R.string.bill_share_amount_too_high,
                                        CurrencyFormatter.formatCurrency(requireNotNull(billAmount), currency)
                                    )
                                )
                            }
                        } else null
                    ),
                    isError = amountSum?.isError ?: (share.amountText.isNotEmpty() && error != null),
                    modifier = Modifier.fillMaxWidth().then(amount.modifier)
                )
            }
            BillShareMode.EQUAL -> {
                val peopleState = rememberTextFieldState(share.peopleText)
                // The field owns its text; the input follows it.
                val latestShare = androidx.compose.runtime.rememberUpdatedState(share)
                LaunchedEffect(peopleState) {
                    snapshotFlow { peopleState.text.toString() }.collect { text ->
                        if (text != latestShare.value.peopleText) onShareChange(latestShare.value.copy(peopleText = text))
                    }
                }
                val each = share.equalShare(billAmount)
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = peopleState,
                    inputTransformation = PEOPLE_COUNT_INPUT,
                    label = { Text(stringResource(R.string.bill_share_people)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = when {
                        each != null -> {
                            { Text(stringResource(R.string.bill_share_each, CurrencyFormatter.formatCurrency(each, currency))) }
                        }
                        share.peopleText.isNotEmpty() -> {
                            { Text(stringResource(R.string.bill_share_people_too_few)) }
                        }
                        else -> null
                    },
                    isError = share.peopleText.isNotEmpty() && error != null,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
