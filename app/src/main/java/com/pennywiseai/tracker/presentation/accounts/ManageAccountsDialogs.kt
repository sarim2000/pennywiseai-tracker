package com.pennywiseai.tracker.presentation.accounts

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.domain.model.AccountType
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateBalanceDialog(
    bankName: String,
    accountLast4: String,
    /** The account's resolved currency, the one its row shows. */
    currency: String,
    /** A bank account's balance can be overdrawn, so it may be entered below zero. */
    allowNegative: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (BigDecimal) -> Unit
) {
    var balanceText by remember { mutableStateOf("") }
    var isValid by remember { mutableStateOf(false) }

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.manage_accounts_update_balance),
        subtitle = AccountBalanceEntity.accountLabel(bankName, accountLast4),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.accounts_action_cancel),
                confirmText = stringResource(R.string.manage_accounts_action_update),
                onConfirm = withCommittedText {
                    balanceText.toBigDecimalOrNull()?.let { balance ->
                        onConfirm(balance)
                    }
                },
                confirmEnabled = isValid
            )
        }
    ) {
        val entry = rememberAmountEntry(
            balanceText,
            { text ->
                if (text.isEmpty() || text.matches(Regex("^-?\\d*\\.?\\d*$"))) {
                    balanceText = text
                    isValid = text.isNotBlank() && text.toDoubleOrNull() != null
                }
            },
            currency,
            allowNegative
        )
        val sum = entry.sumHint
        TextField(
            state = entry.state,
            inputTransformation = entry.inputTransformation,
            isError = sum?.isError == true,
            supportingText = sum.orSupporting(),
            label = { Text(stringResource(R.string.manage_accounts_new_balance)) },
            placeholder = { Text("0.00") },
            leadingIcon = {
                Text(
                    text = CurrencyFormatter.getCurrencySymbol(currency),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal
            ),
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth().then(entry.modifier),
            shape = RoundedField.shape,
            colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
        )
    }
}

/**
 * An investment account's value now and what was put in (#1799). [invested] is null when that
 * isn't known for the account, and then isn't asked. [onConfirm] gets it only when it was changed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateInvestmentDialog(
    account: AccountBalanceEntity,
    invested: BigDecimal?,
    onDismiss: () -> Unit,
    onConfirm: (value: BigDecimal, invested: BigDecimal?) -> Unit
) {
    var valueText by remember { mutableStateOf(account.balance.stripTrailingZeros().toPlainString()) }
    // What the field started from: a save still landing must not make untouched text look like a correction.
    val initialInvested = remember { invested }
    var investedText by remember { mutableStateOf(initialInvested?.stripTrailingZeros()?.toPlainString().orEmpty()) }

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.investment_update_value),
        subtitle = account.displayLabel,
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.accounts_action_cancel),
                confirmText = stringResource(R.string.manage_accounts_action_update),
                onConfirm = withCommittedText {
                    valueText.toBigDecimalOrNull()?.let { value ->
                        onConfirm(value, investedText.toBigDecimalOrNull()?.takeIf { initialInvested == null || it.compareTo(initialInvested) != 0 })
                    }
                },
                confirmEnabled = valueText.toBigDecimalOrNull() != null &&
                    (invested == null || investedText.toBigDecimalOrNull() != null)
            )
        }
    ) {
        InvestmentAmountField(valueText, { valueText = it }, R.string.investment_current_value, null, account.currency)
        if (invested != null) {
            Spacer(Modifier.height(Spacing.sm))
            InvestmentAmountField(
                investedText, { investedText = it }, R.string.investment_invested, R.string.investment_invested_hint, account.currency
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InvestmentAmountField(
    text: String,
    onTextChange: (String) -> Unit,
    @StringRes label: Int,
    @StringRes hint: Int?,
    currency: String
) {
    val entry = rememberAmountEntry(text, { if (it.isEmpty() || it.matches(Regex("^\\d*\\.?\\d*$"))) onTextChange(it) }, currency)
    val sum = entry.sumHint
    TextField(
        state = entry.state,
        inputTransformation = entry.inputTransformation,
        isError = sum?.isError == true,
        supportingText = sum.orSupporting(hint?.let { { Text(stringResource(it)) } }),
        label = { Text(stringResource(label)) },
        leadingIcon = {
            Text(
                text = CurrencyFormatter.getCurrencySymbol(currency),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        lineLimits = TextFieldLineLimits.SingleLine,
        modifier = Modifier.fillMaxWidth().then(entry.modifier),
        shape = RoundedField.shape,
        colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateCreditCardDialog(
    bankName: String,
    accountLast4: String,
    /** The account's resolved currency, the one its row shows. */
    currency: String,
    currentOutstanding: BigDecimal,
    currentLimit: BigDecimal,
    onDismiss: () -> Unit,
    onConfirm: (BigDecimal, BigDecimal) -> Unit
) {
    var outstandingText by remember { mutableStateOf(currentOutstanding.toString()) }
    var limitText by remember { mutableStateOf(currentLimit.takeIf { it.signum() > 0 }?.toString().orEmpty()) }
    // A sum that isn't an amount ("5÷0") also reports blank: only an empty field clears the limit.
    var limitFieldEmpty by remember { mutableStateOf(limitText.isBlank()) }
    val isValid = outstandingText.toDoubleOrNull() != null &&
        (limitText.toDoubleOrNull() != null || (limitText.isBlank() && limitFieldEmpty))

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.manage_accounts_update_credit_card),
        subtitle = AccountBalanceEntity.accountLabel(bankName, accountLast4),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.accounts_action_cancel),
                confirmText = stringResource(R.string.manage_accounts_action_update),
                onConfirm = withCommittedText {
                    val outstanding = outstandingText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    val limit = limitText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    onConfirm(outstanding, limit)
                },
                confirmEnabled = isValid
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            val outstandingEntry = rememberAmountEntry(
                outstandingText,
                { text ->
                    if (text.isEmpty() || text.matches(Regex("^\\d*\\.?\\d*$"))) {
                        outstandingText = text
                    }
                },
                currency
            )
            val outstandingEntrySum = outstandingEntry.sumHint
            TextField(
                state = outstandingEntry.state,
                inputTransformation = outstandingEntry.inputTransformation,
                isError = outstandingEntrySum?.isError == true,
                label = { Text(stringResource(R.string.manage_accounts_outstanding_balance)) },
                placeholder = { Text("0.00") },
                leadingIcon = {
                    Text(
                        text = CurrencyFormatter.getCurrencySymbol(currency),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                supportingText = outstandingEntrySum.orSupporting {
                    Text(stringResource(R.string.manage_accounts_outstanding_balance_hint))
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal
                ),
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth().then(outstandingEntry.modifier),
                shape = RoundedField.shape,
                colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
            )

            val limitEntry = rememberAmountEntry(
                limitText,
                { text ->
                    if (text.isEmpty() || text.matches(Regex("^\\d*\\.?\\d*$"))) {
                        limitText = text
                    }
                },
                currency
            )
            val limitEntrySum = limitEntry.sumHint
            SideEffect { limitFieldEmpty = limitEntry.state.text.isBlank() }
            TextField(
                state = limitEntry.state,
                inputTransformation = limitEntry.inputTransformation,
                isError = limitEntrySum?.isError == true,
                label = { Text(stringResource(R.string.manage_accounts_credit_limit)) },
                placeholder = { Text("50000.00") },
                leadingIcon = {
                    Text(
                        text = CurrencyFormatter.getCurrencySymbol(currency),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                supportingText = limitEntrySum.orSupporting {
                    Text(stringResource(R.string.add_account_credit_limit_hint))
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal
                ),
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth().then(limitEntry.modifier),
                shape = RoundedField.shape,
                colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
            )

            // Show available credit
            val outstanding = outstandingText.toBigDecimalOrNull() ?: BigDecimal.ZERO
            val limit = limitText.toBigDecimalOrNull() ?: BigDecimal.ZERO
            if (limit > BigDecimal.ZERO) {
                val available = limit - outstanding
                val utilization = ((outstanding.toDouble() / limit.toDouble()) * 100).toInt()

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.manage_accounts_available_credit_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = CurrencyFormatter.formatCurrency(available, currency),
                                style = MaterialTheme.typography.bodySmall.money(),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.manage_accounts_utilization_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "$utilization%",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                fontWeight = FontWeight.Medium,
                                // Drawn on secondaryContainer, not a neutral surface, so the
                                // status colour is made readable on that fill.
                                color = when {
                                    utilization > 70 -> MaterialTheme.colorScheme.error
                                    utilization > 30 -> MaterialTheme.colorScheme.warning
                                    else -> MaterialTheme.colorScheme.primary
                                }.readableOn(listOf(MaterialTheme.colorScheme.secondaryContainer))
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeleteAccountConfirmDialog(
    bankName: String,
    accountLast4: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(stringResource(R.string.manage_accounts_delete_title))
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = stringResource(R.string.manage_accounts_delete_message),
                    style = MaterialTheme.typography.bodyMedium
                )
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.AccountBalance,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column {
                            Text(
                                text = bankName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.manage_accounts_account_ending_in, accountLast4),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.manage_accounts_delete_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.accounts_action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.accounts_action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditAccountDialog(
    account: com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity,
    // Only an account kept by hand can become an investment (#1799).
    canBeInvestment: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (bankName: String, balance: BigDecimal, creditLimit: BigDecimal?, currency: String, type: AccountType) -> Unit
) {
    val bankNameState = rememberTextFieldState(account.bankName)
    val bankNameText = bankNameState.text.toString()
    var balanceText by remember { mutableStateOf(account.balance.toString()) }
    // A limit of 0 or less is no limit (#1854): shown blank, not as a 0 that can't be saved.
    var creditLimitText by remember { mutableStateOf(account.creditLimit?.takeIf { it.signum() > 0 }?.toString().orEmpty()) }
    // Pre-fill with the *resolved* currency (what the account actually displays), not
    // the raw stored value — an SMS-tracked non-INR account stores the INR default but
    // shows the parser currency. Seeding from the raw value would let an unrelated edit
    // silently lock the account to INR.
    var currencyText by remember {
        mutableStateOf(
            CurrencyFormatter.resolveAccountCurrency(
                sourceType = account.sourceType,
                storedCurrency = account.currency,
                bankName = account.bankName
            )
        )
    }
    var showCurrencyMenu by remember { mutableStateOf(false) }
    // Editable for every account, SMS-created ones included (#792).
    var selectedType by remember { mutableStateOf(account.getAccountType()) }
    var showTypeMenu by remember { mutableStateOf(false) }
    val isCreditForm = selectedType == AccountType.CREDIT
    // A sum that isn't an amount ("5÷0") hands on blank: it mustn't save as "no limit".
    var limitNotAnAmount by remember { mutableStateOf(false) }
    // An overdraft already saved may stay as it is (a rename); a new one only on a bank account.
    val keepsNegative = account.balance.signum() < 0 && balanceText == account.balance.toString()
    val isValid = bankNameText.isNotBlank() &&
        balanceText.toDoubleOrNull() != null &&
        (selectedType.canBeOverdrawn || keepsNegative || !balanceText.startsWith("-")) &&
        // The limit is optional, as it is when adding a card, but never 0.
        (!isCreditForm || (isCreditLimitValid(creditLimitText) && !limitNotAnAmount))

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.manage_accounts_edit_account_title),
        subtitle = selectedType.displayName(),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.accounts_action_cancel),
                confirmText = stringResource(R.string.accounts_action_save),
                onConfirm = withCommittedText {
                    val balance = balanceText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                    val creditLimit = if (isCreditForm) {
                        creditLimitText.toBigDecimalOrNull()
                    } else null
                    onConfirm(bankNameText, balance, creditLimit, currencyText, selectedType)
                },
                confirmEnabled = isValid
            )
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            // Bank Name (Editable)
            TextField(
                state = bankNameState,
                label = { Text(stringResource(R.string.manage_accounts_bank_name_label)) },
                leadingIcon = {
                    Icon(
                        selectedType.icon,
                        contentDescription = null
                    )
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedField.shape,
                colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
            )

            // Account Number (Read-only)
            TextField(
                state = rememberSyncedTextFieldState(AccountBalanceEntity.accountLabel("", account.accountLast4).trim()) {},
                label = { Text(stringResource(R.string.manage_accounts_account_number_label)) },
                enabled = false,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    disabledIndicatorColor = Color.Transparent,
                    disabledTextColor = MaterialTheme.colorScheme.onSurface,
                    disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                leadingIcon = {
                    Icon(Icons.Default.Lock, contentDescription = stringResource(R.string.manage_accounts_read_only))
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedField.shape
            )

            // Currency (editable — lets an existing account switch currency)
            Column {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.DropdownList) { showCurrencyMenu = true },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.add_account_currency_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "$currencyText   ${CurrencyFormatter.getCurrencySymbol(currencyText)}",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                DropdownMenu(
                    expanded = showCurrencyMenu,
                    onDismissRequest = { showCurrencyMenu = false },
                    shape = MaterialTheme.shapes.large
                ) {
                    CurrencyFormatter.getSupportedCurrencies().sorted().forEach { code ->
                        DropdownMenuItem(
                            text = { Text("$code   ${CurrencyFormatter.getCurrencySymbol(code)}") },
                            onClick = {
                                currencyText = code
                                showCurrencyMenu = false
                            }
                        )
                    }
                }
            }

            // Account type (#792). Changing it only changes how the balance is
            // counted from now on; past transactions are not rewritten.
            Column {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.DropdownList) { showTypeMenu = true },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.add_account_type_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                selectedType.icon,
                                contentDescription = null,
                                modifier = Modifier.size(Dimensions.Icon.small)
                            )
                            Text(
                                text = selectedType.displayName(),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
                DropdownMenu(
                    expanded = showTypeMenu,
                    onDismissRequest = { showTypeMenu = false },
                    shape = MaterialTheme.shapes.large
                ) {
                    AccountType.entries.filter { it != AccountType.INVESTMENT || canBeInvestment }.forEach { type ->
                        DropdownMenuItem(
                            text = { Text(type.displayName()) },
                            leadingIcon = { Icon(type.icon, contentDescription = null) },
                            onClick = {
                                selectedType = type
                                showTypeMenu = false
                            }
                        )
                    }
                }
                if (selectedType != account.getAccountType()) {
                    Text(
                        text = stringResource(R.string.manage_accounts_type_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.xs)
                    )
                }
            }

            if (isCreditForm) {
                // Outstanding Balance (Credit Card)
                val balanceEntry = rememberAmountEntry(
                    balanceText,
                    { text ->
                        if (text.isEmpty() || text.matches(Regex("^\\d*\\.?\\d*$"))) {
                            balanceText = text
                        }
                    },
                    currencyText,
                    allowNegative = keepsNegative
                )
                val balanceEntrySum = balanceEntry.sumHint
                TextField(
                    state = balanceEntry.state,
                    inputTransformation = balanceEntry.inputTransformation,
                    isError = balanceEntrySum?.isError == true,
                    label = { Text(stringResource(R.string.manage_accounts_outstanding_balance)) },
                    placeholder = { Text("0.00") },
                    leadingIcon = {
                        Text(
                            text = CurrencyFormatter.getCurrencySymbol(currencyText),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    supportingText = balanceEntrySum.orSupporting {
                        Text(stringResource(R.string.manage_accounts_outstanding_balance_hint))
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth().then(balanceEntry.modifier),
                    shape = RoundedField.shape,
                    colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
                )

                // Credit Limit
                val creditLimitEntry = rememberAmountEntry(
                    creditLimitText,
                    { text ->
                        if (text.isEmpty() || text.matches(Regex("^\\d*\\.?\\d*$"))) {
                            creditLimitText = text
                        }
                    },
                    currencyText
                )
                val creditLimitEntrySum = creditLimitEntry.sumHint
                SideEffect { limitNotAnAmount = creditLimitEntry.isNotAnAmount }
                val limitInvalid = !isCreditLimitValid(creditLimitText)
                TextField(
                    state = creditLimitEntry.state,
                    inputTransformation = creditLimitEntry.inputTransformation,
                    isError = creditLimitEntrySum?.isError == true || limitInvalid,
                    label = { Text(stringResource(R.string.manage_accounts_credit_limit)) },
                    placeholder = { Text("50000.00") },
                    leadingIcon = {
                        Text(
                            text = CurrencyFormatter.getCurrencySymbol(currencyText),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    supportingText = creditLimitEntrySum.orSupporting {
                        Text(stringResource(if (limitInvalid) R.string.add_account_credit_limit_invalid else R.string.add_account_credit_limit_hint))
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth().then(creditLimitEntry.modifier),
                    shape = RoundedField.shape,
                    colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
                )

                // Show available credit preview
                val outstanding = balanceText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                val limit = creditLimitText.toBigDecimalOrNull() ?: BigDecimal.ZERO
                if (limit > BigDecimal.ZERO) {
                    val available = limit - outstanding
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.manage_accounts_available_credit_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = CurrencyFormatter.formatCurrency(available, currencyText),
                                style = MaterialTheme.typography.bodySmall.money(),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            } else {
                // Account Balance (Regular Account)
                val balanceEntry = rememberAmountEntry(
                    balanceText,
                    { text ->
                        if (text.isEmpty() || text.matches(Regex("^-?\\d*\\.?\\d*$"))) {
                            balanceText = text
                        }
                    },
                    currencyText,
                    allowNegative = selectedType.canBeOverdrawn || keepsNegative
                )
                val balanceEntrySum = balanceEntry.sumHint
                TextField(
                    state = balanceEntry.state,
                    inputTransformation = balanceEntry.inputTransformation,
                    isError = balanceEntrySum?.isError == true,
                    label = {
                        Text(
                            if (selectedType == AccountType.LOAN) stringResource(R.string.manage_accounts_outstanding_balance)
                            else stringResource(R.string.manage_accounts_account_balance_label)
                        )
                    },
                    supportingText = balanceEntrySum.orSupporting(
                        if (selectedType == AccountType.LOAN) {
                            { Text(stringResource(R.string.manage_accounts_loan_outstanding_hint)) }
                        } else null
                    ),
                    placeholder = { Text("0.00") },
                    leadingIcon = {
                        Text(
                            text = CurrencyFormatter.getCurrencySymbol(currencyText),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth().then(balanceEntry.modifier),
                    shape = RoundedField.shape,
                    colors = RoundedField.colors(MaterialTheme.colorScheme.surfaceContainerHighest)
                )
            }
        }
    }
}
