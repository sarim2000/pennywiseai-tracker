package com.pennywiseai.tracker.presentation.subscriptions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.ledger.TransferRows
import com.pennywiseai.tracker.domain.spending.RecurringSuggestion
import com.pennywiseai.tracker.ui.animations.pwCollapse
import com.pennywiseai.tracker.ui.animations.pwExpand
import com.pennywiseai.tracker.ui.components.AmountBarHost
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.TransactionCornerBadge
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.launch
import java.math.BigDecimal

/** A billing cycle as a capitalized label ("Monthly"). */
@Composable
internal fun billingCycleLabel(cycle: String): String = stringResource(
    when (cycle) {
        "Weekly" -> R.string.add_sub_cycle_weekly
        "Quarterly" -> R.string.add_sub_cycle_quarterly
        "Semi-Annual" -> R.string.add_sub_cycle_semi_annual
        "Annual" -> R.string.add_sub_cycle_annual
        else -> R.string.add_sub_cycle_monthly
    }
)

/**
 * The typed amount, or null. The last separator is the decimal point and any
 * before it group thousands, so "1,234.50" and "1.234,50" both read as 1234.50.
 * A lone separator is always decimal: "19,900" is a 3-decimal dinar amount.
 */
internal fun parseAmount(text: String): BigDecimal? {
    val trimmed = text.trim().replace(" ", "")
    val decimalAt = maxOf(trimmed.lastIndexOf('.'), trimmed.lastIndexOf(','))
    val normalized = if (decimalAt < 0) trimmed else {
        trimmed.substring(0, decimalAt).replace(".", "").replace(",", "") + "." + trimmed.substring(decimalAt + 1)
    }
    return normalized.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
}

/** "15.49" for a fixed bill, "27.10–31.40" for one whose amount moves. */
@Composable
private fun suggestionAmount(suggestion: RecurringSuggestion): String =
    if (suggestion.isVariable && suggestion.minAmount.compareTo(suggestion.maxAmount) != 0) {
        stringResource(
            R.string.subscription_suggestion_amount_range,
            CurrencyFormatter.formatCurrency(suggestion.minAmount, suggestion.currency),
            CurrencyFormatter.formatCurrency(suggestion.maxAmount, suggestion.currency)
        )
    } else {
        CurrencyFormatter.formatCurrency(suggestion.amount, suggestion.currency)
    }

/** The merchant's logo with its category as a corner badge, or the category glyph alone. */
@Composable
private fun SuggestionIcon(suggestion: RecurringSuggestion, backdrop: Color, describe: Boolean) {
    Box {
        BrandIcon(merchantName = suggestion.merchantName, category = suggestion.category, size = Dimensions.Icon.avatar)
        TransactionCornerBadge(
            merchantName = suggestion.merchantName,
            category = suggestion.category,
            backdrop = backdrop,
            modifier = Modifier.align(Alignment.BottomEnd),
            describe = describe
        )
    }
}

/**
 * One suggested bill: what repeats and how often, with Review / Not recurring.
 * [position] places it in the segmented Suggested block.
 */
@Composable
internal fun SuggestedSubscriptionItem(
    suggestion: RecurringSuggestion,
    onReview: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    position: ListItemPosition = ListItemPosition.Single,
) {
    GroupedRow(position = position, modifier = modifier) {
        // The row doesn't name the category, so its badge on a logo says it.
        SuggestionIcon(suggestion, backdrop = MaterialTheme.colorScheme.surfaceContainerLow, describe = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(suggestion.merchantName, style = PennyWiseText.rowTitle)
            Text(
                stringResource(
                    R.string.subscription_suggestion_pattern,
                    billingCycleLabel(suggestion.billingCycle),
                    pluralStringResource(
                        R.plurals.subscription_suggestion_payments,
                        suggestion.payments.size,
                        suggestion.payments.size
                    )
                ),
                style = PennyWiseText.rowSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(suggestionAmount(suggestion), style = PennyWiseText.amountRow)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                TextButton(onClick = onReview, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.subscription_suggestion_review))
                }
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.subscription_suggestion_not_recurring))
                }
            }
        }
    }
}

/**
 * Review before tracking: the payments the suggestion is built on, the amount
 * to track (editable — a bill that varies has no single right answer) and the
 * next expected date.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecurringSuggestionSheet(
    suggestion: RecurringSuggestion,
    onDismiss: () -> Unit,
    onTrack: (BigDecimal) -> Unit,
    onNotRecurring: () -> Unit,
    /** The payments' transactions by id; null while they load. */
    paymentDetails: Map<Long, TransactionEntity>? = null,
    /** Opens a payment's full transaction; null hides the link, as does a payment whose transaction is gone. */
    onOpenTransaction: ((Long) -> Unit)? = null,
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var amountText by remember(suggestion.key) { mutableStateOf(suggestion.amount.toPlainString()) }
    val amount = parseAmount(amountText)

    val closeThen: (() -> Unit) -> Unit = { action ->
        action()
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars },
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        // Scrolls, so a year of payments on a small screen can't push the amount
        // and Track bill out of reach.
        AmountBarHost {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Dimensions.Padding.content, vertical = Spacing.md),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SuggestionIcon(suggestion, backdrop = MaterialTheme.colorScheme.surface, describe = false)
                    Spacer(Modifier.width(Spacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = suggestion.merchantName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(
                                R.string.subscription_suggestion_sheet_subtitle,
                                billingCycleLabel(suggestion.billingCycle),
                                categoryLabel(suggestion.category)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(Spacing.lg))

                Text(
                    text = pluralStringResource(
                        R.plurals.subscription_suggestion_sheet_found,
                        suggestion.payments.size,
                        suggestion.payments.size
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.sm))
                val dateFormatter = AppDates.dateFormatter()
                var showAllPayments by remember(suggestion.key) { mutableStateOf(false) }
                val newestFirst = suggestion.payments.asReversed()
                val shownPayments = if (showAllPayments) newestFirst else newestFirst.take(PAYMENTS_PREVIEW)
                // Several can be open at once, to compare one month's SMS with the next.
                var openPayments by remember(suggestion.key) { mutableStateOf(emptySet<Long>()) }
                GroupedList {
                    shownPayments.forEachIndexed { index, payment ->
                        key(payment.transactionId) {
                            val open = payment.transactionId in openPayments
                            SuggestionPaymentRow(
                                payment = payment,
                                detail = paymentDetails?.get(payment.transactionId),
                                loading = paymentDetails == null,
                                currency = suggestion.currency,
                                position = ListItemPosition.from(index, shownPayments.size),
                                open = open,
                                onToggle = {
                                    openPayments = if (open) openPayments - payment.transactionId
                                    else openPayments + payment.transactionId
                                },
                                // The sheet is a window over the screen: hide it first, or it
                                // would cover the transaction as that screen comes in.
                                onOpenTransaction = onOpenTransaction?.let { navigate ->
                                    {
                                        scope.launch {
                                            sheetState.hide()
                                            onDismiss()
                                            navigate(payment.transactionId)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                if (newestFirst.size > PAYMENTS_PREVIEW) {
                    TextButton(onClick = { showAllPayments = !showAllPayments }, shapes = ButtonDefaults.shapes()) {
                        Text(
                            if (showAllPayments) stringResource(R.string.subscriptions_suggested_show_less)
                            else stringResource(R.string.subscriptions_suggested_show_all, newestFirst.size)
                        )
                    }
                }
                Spacer(Modifier.height(Spacing.md))

                val amountEntry = rememberAmountEntry(amountText, { amountText = it }, suggestion.currency)
                val amountSum = amountEntry.sumHint
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = amountEntry.state,
                    inputTransformation = amountEntry.inputTransformation,
                    label = { Text(stringResource(R.string.subscription_suggestion_sheet_amount, suggestion.currency)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    isError = amountSum?.isError ?: (amount == null),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    supportingText = amountSum.orSupporting(
                        if (suggestion.isVariable) {
                            { Text(stringResource(R.string.subscription_suggestion_sheet_variable_hint)) }
                        } else null
                    ),
                    modifier = Modifier.fillMaxWidth().then(amountEntry.modifier),
                )
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    text = stringResource(
                        R.string.subscription_suggestion_sheet_next,
                        suggestion.nextDueDate.format(dateFormatter)
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.lg))

                Button(
                    onClick = withCommittedText { parseAmount(amountText)?.let { closeThen { onTrack(it) } } },
                    enabled = amount != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(Dimensions.Component.buttonHeight),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text(
                        text = stringResource(R.string.subscription_suggestion_sheet_track),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(
                    onClick = { closeThen(onNotRecurring) },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.subscription_suggestion_not_recurring))
                }
                Text(
                    text = stringResource(R.string.subscription_suggestion_sheet_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Spacer(Modifier.height(Spacing.sm))
            }
        }
    }
}

/**
 * A payment in the review sheet. Tapping it opens what was paid, so a vague
 * merchant ("Unknown") can be checked month by month: the time and account,
 * the SMS (amounts masked while hidden) or the note of one added by hand, and a
 * link to the full transaction.
 */
@Composable
private fun SuggestionPaymentRow(
    payment: RecurringSuggestion.Payment,
    /** The payment's transaction; null while loading, or when it's gone. */
    detail: TransactionEntity?,
    loading: Boolean,
    currency: String,
    position: ListItemPosition,
    open: Boolean,
    onToggle: () -> Unit,
    onOpenTransaction: (() -> Unit)?,
) {
    GroupedColumn(
        position = position,
        onClick = onToggle,
        // No gap here: the details carry their own, so it closes with them instead of
        // dropping out once the collapse has settled.
        verticalArrangement = Arrangement.Top,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(
                    if (open && detail != null) {
                        detail.dateTime.format(AppDates.dateTimeFormatter())
                    } else {
                        payment.date.format(AppDates.dateFormatter())
                    },
                    style = PennyWiseText.rowSubtitle
                )
                Text(CurrencyFormatter.formatCurrency(payment.amount, currency), style = PennyWiseText.amountRow)
            }
            Icon(
                if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = stringResource(
                    if (open) R.string.subscription_suggestion_payment_hide else R.string.subscription_suggestion_payment_show
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(Dimensions.Icon.medium)
            )
        }
        AnimatedVisibility(visible = open, enter = pwExpand(), exit = pwCollapse()) {
            Column(
                modifier = Modifier.padding(top = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                detail?.let(::paymentAccount)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val sms = detail?.smsBody?.takeIf { it.isNotBlank() }
                val note = detail?.description?.takeIf { it.isNotBlank() }
                // Read in a blink; nothing is shown rather than a flash of "no message".
                if (!loading) Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = when {
                            sms != null -> CurrencyFormatter.maskAmountsIn(sms)
                            note != null -> CurrencyFormatter.maskAmountsIn(note)
                            else -> stringResource(R.string.subscription_suggestion_payment_no_sms)
                        },
                        style = if (sms != null) {
                            MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        } else {
                            MaterialTheme.typography.bodySmall
                        },
                        color = if (sms == null && note == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                        modifier = Modifier.padding(Spacing.smd)
                    )
                }
                if (detail != null && onOpenTransaction != null) {
                    TextButton(onClick = onOpenTransaction, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.subscription_suggestion_payment_open))
                    }
                }
            }
        }
    }
}

/** "HDFC ••1234": the bank and the account's last four, whichever the payment has. */
private fun paymentAccount(transaction: TransactionEntity): String? {
    val last4 = transaction.accountNumber?.let { TransferRows.shortAccount(it) }?.let { "••$it" }
    return listOfNotNull(transaction.bankName?.takeIf { it.isNotBlank() }, last4)
        .joinToString(" ")
        .ifEmpty { null }
}

/** Payments listed in the review sheet before "Show all". */
private const val PAYMENTS_PREVIEW = 4
