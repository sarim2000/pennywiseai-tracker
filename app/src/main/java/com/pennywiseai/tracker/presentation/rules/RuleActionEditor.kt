package com.pennywiseai.tracker.presentation.rules

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.model.rule.*
import com.pennywiseai.tracker.ui.components.CategoryIcon
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.icons.categoryLabel
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.theme.Spacing

@StringRes
private fun actionTypeLabel(type: ActionType): Int = when (type) {
    ActionType.BLOCK -> R.string.rules_action_type_block
    ActionType.SET -> R.string.rules_action_type_set
    ActionType.APPEND -> R.string.rules_action_type_append
    ActionType.PREPEND -> R.string.rules_action_type_prepend
    ActionType.CLEAR -> R.string.rules_action_type_clear
    ActionType.ADD_TAG -> R.string.rules_action_type_add_tag
    ActionType.REMOVE_TAG -> R.string.rules_action_type_remove_tag
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionEditor(
    action: RuleAction,
    onActionChange: (RuleAction) -> Unit,
    allAccounts: List<RulesViewModel.AccountInfo> = emptyList()
) {
    var actionTypeDropdownExpanded by remember { mutableStateOf(false) }
    var actionFieldDropdownExpanded by remember { mutableStateOf(false) }

    Column(
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        // Action type selector
        ExposedDropdownMenuBox(
            expanded = actionTypeDropdownExpanded,
            onExpandedChange = { actionTypeDropdownExpanded = !actionTypeDropdownExpanded }
        ) {
            TextField(
                state = rememberSyncedTextFieldState(stringResource(actionTypeLabel(action.actionType))) {},
                readOnly = true,
                label = { Text(stringResource(R.string.rules_action_type_label)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = actionTypeDropdownExpanded) },
                modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                shape = RoundedField.shape,
                colors = RoundedField.colors()
            )
            ExposedDropdownMenu(
                expanded = actionTypeDropdownExpanded,
                onDismissRequest = { actionTypeDropdownExpanded = false },
                shape = MaterialTheme.shapes.large
            ) {
                // Offer exactly what the engine can carry out on this field. The
                // list used to be hardcoded to Set/Clear, which hid the Append and
                // Prepend actions the engine has always supported on merchant and
                // description (#747).
                val fieldTypes = supportedActionTypes(action.field).map { it to actionTypeLabel(it) }
                (listOf(ActionType.BLOCK to actionTypeLabel(ActionType.BLOCK)) + fieldTypes).forEach { (type, label) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        onClick = {
                            onActionChange(
                                action.copy(
                                    actionType = type,
                                    value = if (type == ActionType.BLOCK) "" else action.value
                                )
                            )
                            actionTypeDropdownExpanded = false
                        }
                    )
                }
            }
        }

        // Show message for BLOCK action or field selector for others
        if (action.actionType == ActionType.BLOCK) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Spacing.xs),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Icon(
                        Icons.Default.Block,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = stringResource(R.string.rules_block_explainer),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        } else {
            // Action field selector for non-BLOCK actions
            ExposedDropdownMenuBox(
                expanded = actionFieldDropdownExpanded,
                onExpandedChange = { actionFieldDropdownExpanded = !actionFieldDropdownExpanded }
            ) {
                TextField(
                    state = rememberSyncedTextFieldState(
                        stringResource(
                            when (action.field) {
                                TransactionField.CATEGORY -> R.string.rules_field_category
                                TransactionField.MERCHANT -> R.string.rules_field_merchant_name
                                TransactionField.TYPE -> R.string.rules_field_transaction_type
                                TransactionField.NARRATION -> R.string.rules_field_description
                                TransactionField.BANK_NAME -> R.string.rules_field_account
                                TransactionField.TAGS -> R.string.rules_field_tags
                                TransactionField.TRANSFER_FROM_ACCOUNT -> R.string.rules_field_transfer_from_account
                                TransactionField.TRANSFER_TO_ACCOUNT -> R.string.rules_field_transfer_to_account
                                else -> R.string.rules_field_label
                            }
                        )
                    ) {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.rules_action)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = actionFieldDropdownExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    shape = RoundedField.shape,
                    colors = RoundedField.colors()
                )
                ExposedDropdownMenu(
                    expanded = actionFieldDropdownExpanded,
                    onDismissRequest = { actionFieldDropdownExpanded = false },
                    shape = MaterialTheme.shapes.large
                ) {
                    listOf(
                        TransactionField.CATEGORY to R.string.rules_field_category,
                        TransactionField.MERCHANT to R.string.rules_field_merchant_name,
                        TransactionField.TYPE to R.string.rules_field_transaction_type,
                        TransactionField.NARRATION to R.string.rules_field_description,
                        TransactionField.BANK_NAME to R.string.rules_field_account,
                        TransactionField.TAGS to R.string.rules_field_tags,
                        TransactionField.TRANSFER_FROM_ACCOUNT to R.string.rules_field_transfer_from_account,
                        TransactionField.TRANSFER_TO_ACCOUNT to R.string.rules_field_transfer_to_account
                    ).forEach { (field, label) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            onClick = {
                                // Keep the action type one the engine can carry out on the
                                // new field (SET on TAGS, or ADD_TAG on CATEGORY, would be dead).
                                val types = supportedActionTypes(field)
                                val actionType = if (action.actionType in types) action.actionType else types.first()
                                onActionChange(action.copy(field = field, actionType = actionType, value = ""))
                                actionFieldDropdownExpanded = false
                            }
                        )
                    }
                }
            }

            // Dynamic value input based on selected action field
            when (action.field) {
                TransactionField.CATEGORY -> {
                    // Category chips and input
                    val commonCategories = listOf(
                        "Food & Dining", "Transportation", "Shopping",
                        "Bills & Utilities", "Entertainment", "Healthcare",
                        "Investments", "Others"
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        commonCategories.forEach { category ->
                            val selected = action.value == category
                            FilterChip(
                                selected = selected,
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { onActionChange(action.copy(value = category)) },
                                label = { Text(categoryLabel(category), style = MaterialTheme.typography.bodySmall) },
                                leadingIcon = {
                                    CategoryIcon(
                                        category = category,
                                        size = FilterChipDefaults.IconSize,
                                        // Selected, the chip's own ink reads on its fill; the hue may not.
                                        tint = if (selected) LocalContentColor.current else null,
                                        decorative = true
                                    )
                                }
                            )
                        }
                    }

                    TextField(
                        state = rememberSyncedTextFieldState(action.value) { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_category_name_label)) },
                        placeholder = { Text(stringResource(R.string.rules_category_name_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        shape = RoundedField.shape,
                        colors = RoundedField.colors()
                    )
                }

                TransactionField.TYPE -> {
                    // Transaction type chips with user-friendly labels
                    Text(
                        text = stringResource(R.string.rules_select_transaction_type),
                        style = MaterialTheme.typography.bodySmall
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RULE_TRANSACTION_TYPE_OPTIONS.forEach { (type, displayLabel) ->
                            FilterChip(
                                selected = action.value.equals(type, ignoreCase = true),
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.filterChipColors(),
                                onClick = { onActionChange(action.copy(value = type)) },
                                label = {
                                    Text(
                                        stringResource(displayLabel),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            )
                        }
                    }
                }

                TransactionField.MERCHANT -> {
                    // Merchant name input with common suggestions
                    val commonMerchants = listOf(
                        "Amazon", "Swiggy", "Zomato", "Uber",
                        "Netflix", "Google", "Flipkart"
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        commonMerchants.forEach { merchant ->
                            ElevatedAssistChip(
                                onClick = { onActionChange(action.copy(value = merchant)) },
                                label = { Text(merchant, style = MaterialTheme.typography.bodySmall) }
                            )
                        }
                    }

                    TextField(
                        state = rememberSyncedTextFieldState(action.value) { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_field_merchant_name)) },
                        placeholder = { Text(stringResource(R.string.rules_merchant_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        shape = RoundedField.shape,
                        colors = RoundedField.colors()
                    )
                }

                TransactionField.NARRATION -> {
                    // Description/Narration input
                    TextField(
                        state = rememberSyncedTextFieldState(action.value) { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_field_description)) },
                        placeholder = { Text(stringResource(R.string.rules_description_value_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 3),
                        shape = RoundedField.shape,
                        colors = RoundedField.colors()
                    )
                }

                // CLEAR ignores the value, so it has no account to pick.
                TransactionField.BANK_NAME -> if (action.actionType != ActionType.CLEAR) {
                    // The account the transaction belongs to, picked from the tracked
                    // ones so the bank and number land together (#1394).
                    RuleAccountPicker(
                        value = action.value,
                        // A name holding "||" can't round-trip the key, and the engine
                        // would write the whole key as a bank name, so it's left out.
                        allAccounts = allAccounts.filter {
                            parseRuleAccountKey("${it.bankName}||${it.accountLast4}") == (it.bankName to it.accountLast4)
                        },
                        label = stringResource(R.string.rules_field_account),
                        onSelect = { onActionChange(action.copy(value = it)) }
                    )
                    // A rule saved before the picker holds a typed bank name; it still
                    // works, setting the bank name alone, until an account is picked.
                    if (action.actionType == ActionType.SET && action.value.isNotBlank() &&
                        parseRuleAccountKey(action.value) == null
                    ) {
                        Text(
                            text = stringResource(R.string.rules_account_legacy_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                TransactionField.TRANSFER_FROM_ACCOUNT,
                TransactionField.TRANSFER_TO_ACCOUNT -> {
                    RuleAccountPicker(
                        value = action.value,
                        allAccounts = allAccounts,
                        label = stringResource(
                            if (action.field == TransactionField.TRANSFER_TO_ACCOUNT) R.string.rules_field_transfer_to_account
                            else R.string.rules_field_transfer_from_account
                        ),
                        onSelect = { onActionChange(action.copy(value = it)) }
                    )
                    Text(
                        text = stringResource(R.string.rules_transfer_account_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                TransactionField.TAGS -> {
                    TextField(
                        state = rememberSyncedTextFieldState(action.value) { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_tag_name_label)) },
                        placeholder = { Text(stringResource(R.string.rules_value_placeholder_merchant)) },
                        modifier = Modifier.fillMaxWidth(),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        shape = RoundedField.shape,
                        colors = RoundedField.colors()
                    )
                }

                else -> {
                    // Generic text input for other fields
                    TextField(
                        state = rememberSyncedTextFieldState(action.value) { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_value_label)) },
                        placeholder = { Text(stringResource(R.string.rules_value_placeholder_generic)) },
                        modifier = Modifier.fillMaxWidth(),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        shape = RoundedField.shape,
                        colors = RoundedField.colors()
                    )
                }
            }
        }
    }
}
