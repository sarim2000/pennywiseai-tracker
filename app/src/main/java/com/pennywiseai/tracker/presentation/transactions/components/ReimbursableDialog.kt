package com.pennywiseai.tracker.presentation.transactions.components

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Dialog for marking or editing a transaction's expected reimbursement.
 *
 * Positioned near the top of the window (with [imePadding] + scrolling) so the numeric
 * keyboard never covers the Cancel / Save buttons on initial open.
 *
 * When [autoFocusAndSelect] is true (initial "Mark as reimbursable" flow), the amount field
 * pre-fills the full transaction amount, pre-selects all digits, and pops up the numeric keyboard
 * automatically — matching the transaction amount edit popup.
 * When false (tapping the hero indicator or notification "Postpone"), the keyboard stays hidden
 * and the amount is not pre-selected.
 */
@Composable
fun ReimbursableDialog(
    maxAmount: BigDecimal,
    currency: String,
    existingAmount: BigDecimal?,
    existingDueAt: LocalDateTime?,
    existingRemind: Boolean?,
    defaultTime: LocalTime = LocalTime.now(),
    autoFocusAndSelect: Boolean,
    onSave: (amount: BigDecimal, dueAt: LocalDateTime, remind: Boolean) -> Unit,
    onRemove: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val initialAmountStr = remember(existingAmount, maxAmount) {
        (existingAmount ?: maxAmount).stripTrailingZeros().toPlainString()
    }
    var amountField by remember {
        mutableStateOf(
            TextFieldValue(
                text = initialAmountStr,
                selection = if (autoFocusAndSelect) TextRange(0, initialAmountStr.length) else TextRange(initialAmountStr.length)
            )
        )
    }
    val defaultDueAt = remember(existingDueAt, defaultTime) {
        existingDueAt ?: LocalDateTime.of(
            LocalDate.now().plusDays(7),
            defaultTime.withSecond(0).withNano(0)
        )
    }
    var selectedDate by remember { mutableStateOf(defaultDueAt.toLocalDate()) }
    var selectedTime by remember { mutableStateOf(defaultDueAt.toLocalTime().withSecond(0).withNano(0)) }
    var remindEnabled by remember { mutableStateOf(existingRemind ?: true) }

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(autoFocusAndSelect) {
        if (autoFocusAndSelect) {
            delay(100)
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    val parsedAmount = remember(amountField.text) {
        amountField.text.trim().replace(",", "").toBigDecimalOrNull()
    }
    val dueDateTime = remember(selectedDate, selectedTime) {
        LocalDateTime.of(selectedDate, selectedTime)
    }
    val now = LocalDateTime.now()

    val amountError = remember(amountField.text, parsedAmount, maxAmount, currency) {
        when {
            amountField.text.isBlank() -> context.getString(R.string.reimbursable_error_amount_invalid)
            parsedAmount == null || parsedAmount.signum() <= 0 -> context.getString(R.string.reimbursable_error_amount_zero)
            parsedAmount > maxAmount -> context.getString(
                R.string.reimbursable_error_amount_max,
                CurrencyFormatter.formatCurrency(maxAmount, currency, maskIfHidden = false)
            )
            else -> null
        }
    }
    val dateUnchangedFromExisting = existingDueAt != null &&
        dueDateTime.withSecond(0).withNano(0) == existingDueAt.withSecond(0).withNano(0)
    val dateError = remember(dueDateTime, now, dateUnchangedFromExisting) {
        if (!dateUnchangedFromExisting && dueDateTime.isBefore(now)) {
            context.getString(R.string.reimbursable_error_past_date)
        } else {
            null
        }
    }
    val canSave = amountError == null && dateError == null && parsedAmount != null

    val dateLabel = remember(selectedDate) {
        selectedDate.format(AppDates.dateFormatter())
    }
    val timeLabel = remember(selectedTime) {
        selectedTime.format(DateTimeFormatter.ofPattern("h:mm a"))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl),
            contentAlignment = Alignment.TopCenter
        ) {
            // Dismiss when tapping the backdrop outside the card.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
            Surface(
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .padding(top = Spacing.lg)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = stringResource(
                            if (existingAmount == null) R.string.reimbursable_dialog_title_mark
                            else R.string.reimbursable_dialog_title_edit
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                        color = AlertDialogDefaults.titleContentColor
                    )

                    Spacer(modifier = Modifier.height(Spacing.xxs))

                    OutlinedTextField(
                        value = amountField,
                        onValueChange = { amountField = it },
                        label = { Text(stringResource(R.string.reimbursable_field_amount)) },
                        prefix = { Text("${CurrencyFormatter.getCurrencySymbol(currency)} ") },
                        singleLine = true,
                        isError = amountError != null,
                        supportingText = amountError?.let { err -> { Text(err) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                    )

                    Text(
                        text = stringResource(R.string.reimbursable_field_expected_by),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val picker = DatePickerDialog(
                                    context,
                                    { _, year, month, dayOfMonth ->
                                        selectedDate = LocalDate.of(year, month + 1, dayOfMonth)
                                    },
                                    selectedDate.year,
                                    selectedDate.monthValue - 1,
                                    selectedDate.dayOfMonth
                                )
                                picker.datePicker.minDate = System.currentTimeMillis() - 1000L
                                picker.show()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs)
                        ) {
                            Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(dateLabel, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        selectedTime = LocalTime.of(hour, minute)
                                    },
                                    selectedTime.hour,
                                    selectedTime.minute,
                                    false
                                ).show()
                            },
                            modifier = Modifier.weight(0.9f),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs)
                        ) {
                            Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(timeLabel, maxLines = 1)
                        }
                    }

                    if (dateError != null) {
                        Text(
                            text = dateError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { remindEnabled = !remindEnabled }
                            .padding(vertical = Spacing.xxs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = remindEnabled,
                            onCheckedChange = { remindEnabled = it }
                        )
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(
                            text = stringResource(R.string.reimbursable_checkbox_remind, timeLabel),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    Spacer(modifier = Modifier.height(Spacing.xs))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onRemove != null) {
                            TextButton(
                                onClick = {
                                    onRemove()
                                    onDismiss()
                                },
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text(stringResource(R.string.reimbursable_action_remove))
                            }
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.accounts_action_cancel))
                        }
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Button(
                            onClick = {
                                val amount = parsedAmount ?: return@Button
                                val due = LocalDateTime.of(selectedDate, selectedTime)
                                val unchanged = existingDueAt != null &&
                                    due.withSecond(0).withNano(0) == existingDueAt.withSecond(0).withNano(0)
                                if (amount.signum() > 0 && amount <= maxAmount && (unchanged || !due.isBefore(LocalDateTime.now()))) {
                                    onSave(amount, due, remindEnabled)
                                    onDismiss()
                                }
                            },
                            enabled = canSave
                        ) {
                            Text(stringResource(R.string.accounts_action_save))
                        }
                    }
                }
            }
        }
    }
}
