package com.pennywiseai.tracker.presentation.subscriptions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.flow.collectLatest
import java.math.BigDecimal

/** Turns away an edit that isn't a people count. */
private val PEOPLE_COUNT_INPUT = InputTransformation {
    val typed = asCharSequence().toString()
    when (val count = BillShareInput.peopleCount(typed)) {
        null -> revertAllChanges()
        typed -> Unit
        else -> replace(0, length, count)
    }
}

/**
 * Keeps a focused field in view with the line under it. On its own a field scrolls only
 * its cursor clear of the keyboard, which leaves that line behind the sheet's buttons.
 */
@Composable
private fun Modifier.keepSupportingLineInView(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    // Grows when the line under the field shows up.
    var height by remember { mutableIntStateOf(0) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(focused, height) {
        if (!focused) return@LaunchedEffect
        snapshotFlow { ime.getBottom(density) }.collectLatest {
            // The sheet takes the keyboard's new height in this frame's layout: scroll after it.
            withFrameNanos { }
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    return this
        .bringIntoViewRequester(requester)
        .onFocusChanged { focused = it.isFocused }
        .onSizeChanged { height = it.height }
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
                    currency,
                    allowZero = true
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
                    // Over the bill comes first: a sum's "= 50" would leave Save off with no reason.
                    supportingText = if (tooHigh) {
                        {
                            Text(
                                stringResource(
                                    R.string.bill_share_amount_too_high,
                                    CurrencyFormatter.formatCurrency(requireNotNull(billAmount), currency)
                                )
                            )
                        }
                    } else {
                        amountSum.orSupporting()
                    },
                    isError = tooHigh || amountSum?.isError ?: (share.amountText.isNotEmpty() && error != null),
                    modifier = Modifier
                        .fillMaxWidth()
                        .keepSupportingLineInView()
                        .then(amount.modifier)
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
                val tooFew = share.peopleText.isNotEmpty() && error == BillShareError.TOO_FEW_PEOPLE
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
                        tooFew -> {
                            { Text(stringResource(R.string.bill_share_people_too_few)) }
                        }
                        else -> null
                    },
                    isError = tooFew,
                    modifier = Modifier.fillMaxWidth().keepSupportingLineInView()
                )
            }
        }
    }
}
