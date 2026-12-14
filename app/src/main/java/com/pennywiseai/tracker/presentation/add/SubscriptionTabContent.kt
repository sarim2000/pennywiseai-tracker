package com.pennywiseai.tracker.presentation.add

import com.pennywiseai.tracker.utils.AppDates

import com.pennywiseai.tracker.R
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.domain.model.displayName
import com.pennywiseai.tracker.domain.model.icon
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.presentation.accounts.AccountType
import com.pennywiseai.tracker.ui.components.CategoryMenuItems
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.SelectedCategoryIcon
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.time.format.DateTimeFormatter
import com.pennywiseai.tracker.ui.icons.categoryLabel
import androidx.compose.ui.platform.LocalDensity

private val subTopShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
private val subBottomShape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
private val subMiddleShape = RoundedCornerShape(4.dp)
private val subFullShape = RoundedCornerShape(16.dp)

@Composable
private fun subFilledColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(0.7f),
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    disabledIndicatorColor = Color.Transparent,
    disabledLabelColor = MaterialTheme.colorScheme.primary,
    disabledTextColor = MaterialTheme.colorScheme.onSurface,
    disabledTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionTabContent(
    viewModel: AddViewModel,
    onSave: () -> Unit
) {
    val uiState by viewModel.subscriptionUiState.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val isPrivacyLocked = com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)

    var showDatePicker by remember { mutableStateOf(false) }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var showBillingCycleMenu by remember { mutableStateOf(false) }
    var showCurrencyMenu by remember { mutableStateOf(false) }
    var showAccountMenu by remember { mutableStateOf(false) }

    val billingCycles = listOf("Monthly", "Quarterly", "Semi-Annual", "Annual", "Weekly")

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.content, vertical = Dimensions.Padding.content),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // Error Card
            uiState.error?.let { errorMessage ->
                PennyWiseCardV2(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    contentPadding = 12.dp
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Icon(
                            Icons.Default.Error,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(Dimensions.Icon.medium)
                        )
                        Text(
                            text = errorMessage.asString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // Income / Expense direction toggle (#371). Income subscriptions
            // get phantom-created on schedule (for accounts that don't send
            // SMS — wallets, allowances). Expense subscriptions match
            // incoming bank-debit SMS like today.
            val isIncome = uiState.direction ==
                com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME
            ConnectedChoiceRow(
                options = com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.entries,
                selected = uiState.direction,
                onSelect = { viewModel.updateSubscriptionDirection(it) },
                label = { direction ->
                    stringResource(
                        if (direction == com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME) {
                            R.string.add_sub_direction_income
                        } else {
                            R.string.add_sub_direction_expense
                        }
                    )
                }
            )

            // Info Card — copy adapts to the chosen direction.
            PennyWiseCardV2(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                contentPadding = 12.dp
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                    Text(
                        text = if (isIncome)
                            stringResource(R.string.add_sub_info_income)
                        else
                            stringResource(R.string.add_sub_info_expense),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            // Amount row: currency + amount
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.Top
            ) {
                ExposedDropdownMenuBox(
                    expanded = showCurrencyMenu,
                    onExpandedChange = { showCurrencyMenu = it },
                    modifier = Modifier.width(130.dp)
                ) {
                    TextField(
                        value = "${CurrencyFormatter.getCurrencySymbol(uiState.currency)} ${uiState.currency}",
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = showCurrencyMenu) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        singleLine = true,
                        shape = subFullShape,
                        colors = subFilledColors()
                    )
                    ExposedDropdownMenu(
                        expanded = showCurrencyMenu,
                        onDismissRequest = { showCurrencyMenu = false }
                    ) {
                        CurrencyFormatter.getSupportedCurrencies().forEach { currency ->
                            DropdownMenuItem(
                                text = { Text("${CurrencyFormatter.getCurrencySymbol(currency)} $currency") },
                                onClick = {
                                    viewModel.updateSubscriptionCurrency(currency)
                                    showCurrencyMenu = false
                                }
                            )
                        }
                    }
                }

                TextField(
                    value = uiState.amount,
                    onValueChange = viewModel::updateSubscriptionAmount,
                    label = { Text(stringResource(R.string.add_field_amount), fontWeight = FontWeight.SemiBold) },
                    textStyle = MaterialTheme.typography.headlineSmall,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = uiState.amountError != null,
                    supportingText = uiState.amountError?.let { { Text(it.asString()) } },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = subFullShape,
                    colors = subFilledColors()
                )
            }

            // Billing cycle + Next payment date row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Billing cycle
                ExposedDropdownMenuBox(
                    expanded = showBillingCycleMenu,
                    onExpandedChange = { showBillingCycleMenu = it },
                    modifier = Modifier.weight(1f)
                ) {
                    TextField(
                        value = billingCycleLabel(uiState.billingCycle),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.add_sub_billing_cycle), fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Default.EventRepeat, contentDescription = null) },
                        trailingIcon = { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        singleLine = true,
                        shape = subFullShape,
                        colors = subFilledColors()
                    )

                    ExposedDropdownMenu(
                        expanded = showBillingCycleMenu,
                        onDismissRequest = { showBillingCycleMenu = false }
                    ) {
                        billingCycles.forEach { cycle ->
                            DropdownMenuItem(
                                text = { Text(billingCycleLabel(cycle)) },
                                onClick = {
                                    viewModel.updateSubscriptionBillingCycle(cycle)
                                    showBillingCycleMenu = false
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(Spacing.sm))

                // Next payment date
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(Dimensions.CornerRadius.medium)
                        )
                        .padding(Spacing.sm)
                        .clickable(
                            onClick = { showDatePicker = true },
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Default.CalendarToday,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.size(Spacing.sm))
                        Column {
                            Text(
                                text = uiState.nextPaymentDate.format(DateTimeFormatter.ofPattern("yyyy")),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = uiState.nextPaymentDate.format(AppDates.pattern("dd MMMM")),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Ends after N payments (#1061): an EMI or instalment plan stops on its last one.
            if (!isIncome) {
                TextField(
                    value = uiState.totalPayments,
                    onValueChange = viewModel::updateSubscriptionTotalPayments,
                    label = { Text(stringResource(R.string.add_sub_ends_after), fontWeight = FontWeight.SemiBold) },
                    supportingText = { Text(stringResource(R.string.add_sub_ends_after_hint)) },
                    leadingIcon = { Icon(Icons.Default.Flag, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = subFullShape,
                    colors = subFilledColors()
                )
                if (uiState.totalPayments.isNotEmpty()) {
                    TextField(
                        value = uiState.paymentsMade,
                        onValueChange = viewModel::updateSubscriptionPaymentsMade,
                        label = { Text(stringResource(R.string.add_sub_already_paid), fontWeight = FontWeight.SemiBold) },
                        isError = uiState.paymentsMadeError,
                        supportingText = if (uiState.paymentsMadeError) {
                            { Text(stringResource(R.string.add_sub_already_paid_error)) }
                        } else null,
                        leadingIcon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = subFullShape,
                        colors = subFilledColors()
                    )
                }
            }

            // Service Name + Category + Notes (connected group)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                TextField(
                    value = uiState.serviceName,
                    onValueChange = viewModel::updateSubscriptionService,
                    label = { Text(stringResource(R.string.add_sub_service_name), fontWeight = FontWeight.SemiBold) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = subTopShape,
                    leadingIcon = { Icon(Icons.Default.Subscriptions, contentDescription = null) },
                    isError = uiState.serviceError != null,
                    supportingText = uiState.serviceError?.let { { Text(it.asString()) } },
                    colors = subFilledColors()
                )

                ExposedDropdownMenuBox(
                    expanded = showCategoryMenu,
                    onExpandedChange = { showCategoryMenu = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextField(
                        value = categoryLabel(uiState.category),
                        onValueChange = {},
                        label = { Text(stringResource(R.string.add_field_category), fontWeight = FontWeight.SemiBold) },
                        readOnly = true,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        shape = subMiddleShape,
                        leadingIcon = { SelectedCategoryIcon(categories.find { it.name == uiState.category }) },
                        trailingIcon = { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null) },
                        isError = uiState.categoryError != null,
                        supportingText = uiState.categoryError?.let { { Text(it.asString()) } },
                        colors = subFilledColors()
                    )

                    ExposedDropdownMenu(
                        expanded = showCategoryMenu,
                        onDismissRequest = { showCategoryMenu = false }
                    ) {
                        CategoryMenuItems(
                            categories = categories,
                            isIncome = uiState.direction == com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME,
                            onSelected = {
                                viewModel.updateSubscriptionCategory(it.name)
                                showCategoryMenu = false
                            }
                        )
                    }
                }

                TextField(
                    value = uiState.notes,
                    onValueChange = viewModel::updateSubscriptionNotes,
                    label = { Text(stringResource(R.string.add_field_notes), fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = subBottomShape,
                    leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                    colors = subFilledColors()
                )
            }

            // ── Funding account (optional) ──
            // When set, marking this subscription paid (or an auto-created
            // scheduled income) moves the chosen account's balance. Leaving it
            // unset keeps the subscription unlinked, exactly like before. (#570)
            Card(
                onClick = { showAccountMenu = true },
                modifier = Modifier.fillMaxWidth(),
                shape = subFullShape,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                border = null
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        (uiState.selectedAccount?.getAccountType() ?: AccountType.SAVINGS).icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        val isSubNonCashMasked = isPrivacyLocked && uiState.selectedAccount != null && uiState.selectedAccount?.getAccountType() != AccountType.CASH
                        Text(
                            // Alias-aware like the dropdown items, so the account
                            // doesn't change name when the menu closes (#637).
                            text = when {
                                isSubNonCashMasked -> com.pennywiseai.tracker.utils.AmountPrivacy.MASK
                                uiState.selectedAccount != null -> uiState.selectedAccount?.let { it.alias?.takeIf { a -> a.isNotBlank() } ?: it.bankName }.orEmpty()
                                else -> stringResource(R.string.add_sub_paid_from)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (uiState.selectedAccount != null)
                                MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (uiState.selectedAccount != null &&
                            !isSubNonCashMasked &&
                            uiState.selectedAccount?.accountLast4 != AccountBalanceEntity.WALLET_ACCOUNT_MARKER) {
                            Text(
                                text = "••${uiState.selectedAccount?.accountLast4}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (uiState.selectedAccount != null) {
                        IconButton(
                            onClick = { viewModel.updateSubscriptionAccount(null) },
                            modifier = Modifier.size(24.dp),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = stringResource(R.string.add_clear),
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Account selection dropdown menu
            DropdownMenu(
                expanded = showAccountMenu,
                onDismissRequest = { showAccountMenu = false }
            ) {
                SelectableDropdownMenuItem(
                    selected = uiState.selectedAccount == null,
                    shapes = MenuDefaults.itemShape(0, 1),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    text = {
                        Column {
                            Text(stringResource(R.string.add_sub_no_account))
                            Text(
                                stringResource(R.string.add_sub_no_account_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    onClick = {
                        viewModel.updateSubscriptionAccount(null)
                        showAccountMenu = false
                    },
                    leadingIcon = { Icon(Icons.Default.Block, contentDescription = null) },
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                )
                HorizontalDivider()
                val visibleAccounts = if (isPrivacyLocked) {
                    accounts.filter { it.getAccountType() == AccountType.CASH }
                } else {
                    accounts
                }
                val groupedAccounts = visibleAccounts.groupBy { it.getAccountType() }
                groupedAccounts.forEach { (accountType, accountList) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = accountType.displayName(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        onClick = {},
                        enabled = false
                    )
                    accountList.forEachIndexed { index, account ->
                        SelectableDropdownMenuItem(
                            selected = uiState.selectedAccount?.id == account.id,
                            shapes = MenuDefaults.itemShape(index, accountList.size),
                            colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                            text = {
                                Column {
                                    Text(account.displayLabel)
                                    Text(
                                        if (isPrivacyLocked) com.pennywiseai.tracker.utils.AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(account.balance, account.currency),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            onClick = {
                                viewModel.updateSubscriptionAccount(account)
                                showAccountMenu = false
                            },
                            leadingIcon = {
                                Icon(
                                    accountType.icon,
                                    contentDescription = null
                                )
                            },
                            selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                        )
                    }
                }
            }

            // Bottom padding for save button overlay
            Spacer(modifier = Modifier.height(72.dp + Spacing.lg))
        }

        // Sticky Save Button
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                // Fade in above the button only; behind it stays solid, so a
                // disabled (translucent) Save never shows the form through it.
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, MaterialTheme.colorScheme.surface),
                        endY = with(LocalDensity.current) { Spacing.lg.toPx() }
                    )
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Button(
                onClick = { viewModel.saveSubscription(onSuccess = onSave) },
                enabled = uiState.isValid && !uiState.isLoading,
                modifier = Modifier
                    .padding(top = Spacing.lg)
                    .navigationBarsPadding()
                    .padding(horizontal = Dimensions.Padding.content)
                    .fillMaxWidth()
                    .height(56.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                if (uiState.isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(Dimensions.Icon.small),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Default.Done, contentDescription = null)
                    Spacer(Modifier.width(Spacing.sm))
                    Text(stringResource(R.string.add_save), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }

    // Date Picker Dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = uiState.nextPaymentDate
                .atStartOfDay()
                .toInstant(java.time.ZoneOffset.UTC)
                .toEpochMilli()
        )

        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            viewModel.updateSubscriptionNextPaymentDate(millis)
                        }
                        showDatePicker = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.add_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.add_cancel)) }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

/** Billing cycles are stored as English keys; only the label is translated. */
@Composable
private fun billingCycleLabel(cycle: String): String = when (cycle) {
    "Monthly" -> stringResource(R.string.add_sub_cycle_monthly)
    "Quarterly" -> stringResource(R.string.add_sub_cycle_quarterly)
    "Semi-Annual" -> stringResource(R.string.add_sub_cycle_semi_annual)
    "Annual" -> stringResource(R.string.add_sub_cycle_annual)
    "Weekly" -> stringResource(R.string.add_sub_cycle_weekly)
    else -> cycle
}
