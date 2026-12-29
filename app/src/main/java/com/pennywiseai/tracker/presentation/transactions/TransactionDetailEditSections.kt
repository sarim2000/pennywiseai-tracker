package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.then
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.presentation.add.ReceiptPickerSection
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.LocalProfiles
import com.pennywiseai.tracker.ui.components.ProfileBadge
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.SelectedCategoryIcon
import com.pennywiseai.tracker.ui.components.SplitEditor
import com.pennywiseai.tracker.ui.components.SplitItem
import com.pennywiseai.tracker.ui.components.TagInputField
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.toShape
import com.pennywiseai.tracker.ui.components.displayName
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.money

// Reusable filled field colors for edit mode
@Composable
internal fun editFilledColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    focusedLabelColor = MaterialTheme.colorScheme.primary,
    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    disabledIndicatorColor = Color.Transparent,
    disabledLabelColor = MaterialTheme.colorScheme.primary,
    disabledTextColor = MaterialTheme.colorScheme.onSurface,
    disabledTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    disabledLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
)

private val editTopShape: Shape @Composable get() = ListItemPosition.Top.toShape()
private val editMiddleShape: Shape @Composable get() = ListItemPosition.Middle.toShape()
private val editBottomShape: Shape @Composable get() = ListItemPosition.Bottom.toShape()
internal val editFullShape: Shape @Composable get() = RoundedField.shape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditableTransactionHeader(
    transaction: TransactionEntity,
    viewModel: TransactionDetailViewModel
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // Amount and Currency
        val primaryCurrency by viewModel.primaryCurrency.collectAsStateWithLifecycle()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top
        ) {
            CurrencyDropdown(
                selectedCurrency = transaction.currency.ifEmpty { primaryCurrency },
                onCurrencySelected = { viewModel.updateCurrency(it) },
                modifier = Modifier.width(130.dp)
            )

            val amount = rememberAmountEntry(
                transaction.amount.stripTrailingZeros().toPlainString(),
                viewModel::updateAmount,
                transaction.currency.ifEmpty { primaryCurrency }
            )
            val amountSum = amount.sumHint
            val accounts by viewModel.availableAccounts.collectAsStateWithLifecycle()
            // A refused Save: the error sits under the field (a snackbar hides behind the
            // keyboard), and the field is scrolled into view each time.
            val refusals by viewModel.amountRefusals.collectAsStateWithLifecycle()
            val amountInView = remember { BringIntoViewRequester() }
            LaunchedEffect(refusals) { if (refusals > 0) amountInView.bringIntoView() }
            TextField(
                state = amount.state,
                inputTransformation = amount.inputTransformation,
                label = { Text(stringResource(R.string.txn_detail_field_amount), fontWeight = FontWeight.SemiBold) },
                textStyle = MaterialTheme.typography.headlineSmall.money(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = amountSum?.isError == true || refusals > 0,
                supportingText = amountSum.orSupporting(
                    if (refusals > 0) {
                        { Text(stringResource(R.string.txn_detail_error_amount_positive_number)) }
                    } else {
                        // #1541: a manual account's balance counts only rows in its own currency.
                        val rowCurrency = transaction.currency.ifEmpty { primaryCurrency }
                        accounts.matchFor(transaction.accountNumber, viewModel.resolvedBankName(transaction))
                            ?.manualCurrency?.takeIf { it != rowCurrency }
                            ?.let { accountCurrency ->
                                { Text(stringResource(R.string.txn_detail_currency_not_in_balance, rowCurrency, accountCurrency)) }
                            }
                    }
                ),
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.weight(1f).bringIntoViewRequester(amountInView).then(amount.modifier),
                shape = editFullShape,
                colors = editFilledColors()
            )
        }

        // Merchant + Description (connected group)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            TextField(
                state = rememberSyncedTextFieldState(transaction.merchantName) { viewModel.updateMerchantName(it) },
                label = { Text(stringResource(R.string.txn_detail_field_merchant), fontWeight = FontWeight.SemiBold) },
                leadingIcon = {
                    BrandIcon(
                        merchantName = transaction.merchantName,
                        category = transaction.category,
                        size = 24.dp,
                        showBackground = false
                    )
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
                shape = editTopShape,
                isError = transaction.merchantName.isBlank(),
                colors = editFilledColors()
            )

            // Display alias (#583): shown in place of the merchant everywhere,
            // for all transactions from it. The raw merchant above is unchanged.
            val merchantAlias by viewModel.merchantAlias.collectAsStateWithLifecycle()
            TextField(
                state = rememberSyncedTextFieldState(merchantAlias) { viewModel.updateMerchantAlias(it) },
                label = { Text(stringResource(R.string.txn_detail_field_alias), fontWeight = FontWeight.SemiBold) },
                placeholder = { Text(stringResource(R.string.txn_detail_field_alias_placeholder)) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Badge,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
                shape = editMiddleShape,
                colors = editFilledColors()
            )

            TextField(
                state = rememberSyncedTextFieldState(transaction.description ?: "") { viewModel.updateDescription(it) },
                label = { Text(stringResource(R.string.txn_detail_field_description), fontWeight = FontWeight.SemiBold) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Description,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = editMiddleShape,
                colors = editFilledColors()
            )

            // Only the extracted/typed reference; the view mode's smsSender
            // fallback is display-only and must never be saved as a reference.
            TextField(
                state = rememberSyncedTextFieldState(transaction.reference ?: "") { viewModel.updateReference(it) },
                label = { Text(stringResource(R.string.txn_detail_field_reference), fontWeight = FontWeight.SemiBold) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Tag,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
                shape = editBottomShape,
                colors = editFilledColors()
            )
        }

        // Tags (optional) — create or select existing
        val editTags by viewModel.editableTags.collectAsStateWithLifecycle()
        val allTagNames by viewModel.allTagNames.collectAsStateWithLifecycle()
        TagInputField(
            selectedTags = editTags,
            allTags = allTagNames,
            onAddTag = { viewModel.addTag(it) },
            onRemoveTag = { viewModel.removeTag(it) }
        )
        // #752: mirrors the category checkbox below — saved as a Smart Rule.
        if (editTags.isNotEmpty()) {
            val applyTagsToAll by viewModel.applyTagsToAllFromMerchant.collectAsStateWithLifecycle()
            // The rule keys on the merchant as saved before this edit, so name that one.
            val originalMerchant = viewModel.transaction.collectAsStateWithLifecycle().value?.merchantName
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = applyTagsToAll,
                    role = Role.Checkbox,
                    onValueChange = { viewModel.toggleApplyTagsToAllFromMerchant() }
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = applyTagsToAll,
                    onCheckedChange = null,
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
                Text(
                    text = stringResource(R.string.txn_detail_apply_tags_to_merchant, originalMerchant ?: transaction.merchantName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        // Transaction Type
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            TransactionType.values().forEach { type ->
                FilterChip(
                    selected = transaction.transactionType == type,
                    shapes = FilterChipDefaults.shapes(),
                    onClick = { viewModel.updateTransactionType(type) },
                    label = {
                        Text(
                            stringResource(transactionTypeLabel(type)),
                            maxLines = 1
                        )
                    },
                    leadingIcon = if (transaction.transactionType == type) {
                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small)) }
                    } else null,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(0.7f),
                        labelColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        borderWidth = 0.dp,
                        selected = transaction.transactionType == type,
                        enabled = true
                    )
                )
            }
        }

        // Date and Time
        DateTimeField(
            dateTime = transaction.dateTime,
            onDateTimeChange = { viewModel.updateDateTime(it) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditableExtractedInfoCard(
    transaction: TransactionEntity,
    applyToAllFromMerchant: Boolean,
    updateExistingTransactions: Boolean,
    existingTransactionCount: Int,
    accountProfileId: Long?,
    viewModel: TransactionDetailViewModel,
    splits: List<SplitItem>,
    showSplitEditor: Boolean
) {
    val categories by viewModel.categories.collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by viewModel.availableAccounts.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // Account + Category (connected group)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            if (transaction.transactionType == TransactionType.TRANSFER) {
                AccountNumberField(
                    accountNumber = transaction.fromAccount,
                    onAccountNumberChange = { viewModel.updateFromAccount(it) },
                    onAccountSelected = { bank, suffix -> viewModel.updateFromAccount(suffix, bank) },
                    bankName = transaction.fromBankName,
                    excludeBankName = transaction.toBankName,
                    viewModel = viewModel,
                    label = stringResource(R.string.txn_detail_field_from_account),
                    placeholder = stringResource(R.string.txn_detail_field_from_account_placeholder),
                    excludeAccount = transaction.toAccount
                )
                AccountNumberField(
                    accountNumber = transaction.toAccount,
                    onAccountNumberChange = { viewModel.updateToAccount(it) },
                    onAccountSelected = { bank, suffix -> viewModel.updateToAccount(suffix, bank) },
                    bankName = transaction.toBankName,
                    excludeBankName = transaction.fromBankName,
                    viewModel = viewModel,
                    label = stringResource(R.string.txn_detail_field_to_account),
                    placeholder = stringResource(R.string.txn_detail_field_to_account_placeholder),
                    excludeAccount = transaction.fromAccount
                )
            } else {
                AccountNumberField(
                    accountNumber = transaction.accountNumber,
                    onAccountNumberChange = { viewModel.updateAccountNumber(it) },
                    onAccountSelected = { bank, suffix -> viewModel.selectAccount(suffix, bank) },
                    viewModel = viewModel,
                    // Without the bank, two accounts sharing a number (HDFC ••1155
                    // and a wallet ••1155) were indistinguishable (#876).
                    bankName = viewModel.resolvedBankName(transaction)
                )
            }

            val investments = accounts.filter { it.investmentCurrency == transaction.currency }
            if (transaction.transactionType == TransactionType.INVESTMENT) {
                InvestIntoChips(investments, label = { it.displayName }, onPick = viewModel::investInto)
            } else if (transaction.transactionType == TransactionType.TRANSFER &&
                investments.any { it.bankName == transaction.toBankName && it.accountLast4 == transaction.toAccount } &&
                // A switch out of another fund invests nothing new.
                accounts.none {
                    it.investmentCurrency != null && it.accountLast4 == transaction.fromAccount &&
                        it.bankName == (transaction.fromBankName ?: transaction.bankName)
                }
            ) {
                CountsAsInvested()
            }

            if (!showSplitEditor) {
                CategoryDropdown(
                    selectedCategory = transaction.category,
                    onCategorySelected = { viewModel.updateCategory(it) },
                    isIncomeTransaction = transaction.transactionType == TransactionType.INCOME,
                    viewModel = viewModel
                )
            }
        }

        // Split button
        if (!showSplitEditor && transaction.transactionType in TransactionDetailViewModel.SPLITTABLE_TYPES) {
            OutlinedButton(
                onClick = { viewModel.enableSplitMode() },
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.CallSplit,
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text(stringResource(R.string.txn_detail_split_into_categories))
            }
        }

        // Checkboxes
        if (!showSplitEditor) {
            // The mapping keys on the merchant as saved before this edit, so name that one.
            val originalMerchant = viewModel.transaction.collectAsStateWithLifecycle().value?.merchantName
            // The whole row toggles, so tapping the label ticks the box (#911).
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = applyToAllFromMerchant,
                    role = Role.Checkbox,
                    onValueChange = { viewModel.toggleApplyToAllFromMerchant() }
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = applyToAllFromMerchant,
                    onCheckedChange = null,
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
                Text(
                    text = stringResource(R.string.txn_detail_apply_category_to_merchant, originalMerchant ?: transaction.merchantName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (existingTransactionCount > 0) {
                Spacer(modifier = Modifier.height(Spacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = updateExistingTransactions,
                        role = Role.Checkbox,
                        onValueChange = { viewModel.toggleUpdateExistingTransactions() }
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = updateExistingTransactions,
                        onCheckedChange = null,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    )
                    Text(
                        text = pluralStringResource(R.plurals.txn_detail_update_existing, existingTransactionCount, existingTransactionCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // A linked payment (#1525) already comes off its purchase: no budget impact of its own.
            val hasMoneyBack by viewModel.hasMoneyBack.collectAsStateWithLifecycle()
            if (transaction.transactionType == TransactionType.INCOME && !hasMoneyBack) {
                BudgetImpactSection(viewModel = viewModel)
            }
        }

        // Which profile the row counts in
        val accountDefault = accountProfileId ?: ProfileEntity.PERSONAL_ID
        val effectiveProfileId = transaction.profileId ?: accountDefault
        Text(
            text = stringResource(R.string.txn_list_filter_profile),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            LocalProfiles.current.forEach { profile ->
                val selected = profile.id == effectiveProfileId
                FilterChip(
                    selected = selected,
                    // Picking the account's own default clears the override.
                    onClick = { viewModel.updateProfileId(profile.id.takeIf { it != accountDefault }) },
                    shapes = FilterChipDefaults.shapes(shape = MaterialTheme.shapes.medium),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                    label = { Text(profile.displayName(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        if (selected) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize))
                        } else {
                            ProfileBadge(profile, FilterChipDefaults.IconSize)
                        }
                    }
                )
            }
        }

        // Recurring
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = transaction.isRecurring,
                onCheckedChange = { viewModel.updateRecurringStatus(it) }
            )
            Text(
                text = stringResource(R.string.txn_detail_recurring_checkbox),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // Receipt attachment
        val existingReceiptUri by viewModel.receiptUri.collectAsStateWithLifecycle()
        val pendingReceiptUri by viewModel.pendingReceiptUri.collectAsStateWithLifecycle()
        val receiptRemoved by viewModel.receiptRemoved.collectAsStateWithLifecycle()
        val displayReceiptUri = pendingReceiptUri ?: if (receiptRemoved) null else existingReceiptUri
        ReceiptPickerSection(
            receiptUri = displayReceiptUri,
            onReceiptSelected = { uri -> viewModel.updatePendingReceiptUri(uri) },
            onReceiptRemoved = { viewModel.removeReceipt() },
            onCreateCameraUri = { viewModel.createCameraUri() },
            receiptError = viewModel.receiptError.collectAsStateWithLifecycle().value?.asString(),
            checking = viewModel.checkingReceipt.collectAsStateWithLifecycle().value,
            onCancelCheck = viewModel::cancelReceiptCheck
        )

        // Bank (read-only)
        transaction.bankName?.let {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(
                    Icons.Default.AccountBalance,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Text(
                    text = stringResource(R.string.txn_detail_bank_read_only, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // Show SplitEditor when in split mode
    if (showSplitEditor) {
        Spacer(modifier = Modifier.height(Spacing.md))
        SplitEditor(
            totalAmount = transaction.amount,
            currency = transaction.currency,
            splits = splits,
            availableCategories = categories.map { it.name },
            onSplitsChanged = { viewModel.updateSplits(it) },
            onRemoveSplits = { viewModel.removeSplits() },
            modifier = Modifier.padding(horizontal = 0.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BudgetImpactSection(viewModel: TransactionDetailViewModel) {
    val budgetImpactType by viewModel.budgetImpactType.collectAsStateWithLifecycle()
    val budgetCategory by viewModel.budgetCategory.collectAsStateWithLifecycle()
    val activeBudgetCategories by viewModel.activeBudgetCategories.collectAsStateWithLifecycle()
    val refundCategories by viewModel.refundCategories.collectAsStateWithLifecycle()
    val pickable = if (budgetImpactType == BudgetImpactType.DEDUCT_SPENT) refundCategories else activeBudgetCategories

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Text(
            text = stringResource(R.string.txn_detail_budget_impact),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        ConnectedChoiceRow(
            options = listOf(null, BudgetImpactType.DEDUCT_SPENT, BudgetImpactType.ADD_TO_LIMIT),
            selected = budgetImpactType,
            onSelect = { viewModel.updateBudgetImpactType(it) },
            label = {
                stringResource(
                    when (it) {
                        null -> R.string.txn_detail_budget_impact_none
                        BudgetImpactType.DEDUCT_SPENT -> R.string.txn_detail_budget_impact_refund
                        BudgetImpactType.ADD_TO_LIMIT -> R.string.txn_detail_budget_impact_extra
                    }
                )
            },
            textStyle = MaterialTheme.typography.labelSmall
        )

        if (budgetImpactType != null) {
            var expanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it }
            ) {
                OutlinedTextField(
                    shape = RoundedField.shape,
                    state = rememberSyncedTextFieldState(
                        budgetCategory?.let { categoryLabel(it) } ?: stringResource(R.string.txn_detail_budget_select_category)
                    ) {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.txn_detail_budget_category)) },
                    leadingIcon = budgetCategory?.let { { SelectedCategoryIcon(it) } },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors()
                )
                ExposedDropdownMenu(
                    shape = MaterialTheme.shapes.large,
                    expanded = expanded,
                    onDismissRequest = { expanded = false }
                ) {
                    if (pickable.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.txn_detail_budget_no_categories)) },
                            onClick = { expanded = false },
                            enabled = false
                        )
                    } else {
                        pickable.forEach { category ->
                            DropdownMenuItem(
                                text = { Text(categoryLabel(category)) },
                                leadingIcon = { CategoryIcon(category, size = Dimensions.Icon.inline, decorative = true) },
                                onClick = {
                                    viewModel.updateBudgetCategory(category)
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@androidx.annotation.StringRes
internal fun transactionTypeLabel(type: TransactionType): Int = when (type) {
    TransactionType.INCOME -> R.string.txn_type_income
    TransactionType.EXPENSE -> R.string.txn_type_expense
    TransactionType.CREDIT -> R.string.txn_type_credit
    TransactionType.TRANSFER -> R.string.txn_type_transfer
    TransactionType.INVESTMENT -> R.string.txn_type_investment
}
