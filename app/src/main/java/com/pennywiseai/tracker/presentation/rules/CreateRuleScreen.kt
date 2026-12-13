package com.pennywiseai.tracker.presentation.rules

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import com.pennywiseai.tracker.ui.effects.overScrollVertical
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.presentation.common.isCategoryCompatibleWithType
import com.pennywiseai.tracker.presentation.common.isCategoryNameCompatibleWithType
import com.pennywiseai.tracker.presentation.common.toFilter
import com.pennywiseai.tracker.utils.CurrencyUtils
import com.pennywiseai.tracker.utils.LocationUtils
import com.pennywiseai.tracker.utils.FOREGROUND_LOCATION_PERMISSIONS
import com.pennywiseai.tracker.utils.LocationPermissionRationaleDialog
import com.pennywiseai.tracker.utils.findFragmentActivity
import com.pennywiseai.tracker.utils.hasForegroundLocationPermission
import com.pennywiseai.tracker.utils.shouldShowForegroundLocationRationale
import com.pennywiseai.tracker.ui.components.CategoryChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import com.pennywiseai.tracker.ui.icons.CategoryMapping
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import com.pennywiseai.tracker.R
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.domain.model.rule.*
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.FinancialAccountIdentity
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.presentation.rules.RulesViewModel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.pennywiseai.tracker.ui.theme.Spacing
import java.util.UUID
import com.pennywiseai.tracker.ui.icons.categoryLabel

/**
 * Transaction-type options for rule condition/action pickers: stored enum name → display label.
 * Labels mirror the [com.pennywiseai.tracker.data.database.entity.TransactionType] names (e.g.
 * EXPENSE → "Expense") so what the user picks matches what the rule stores and applies.
 * Only the label is translated; the stored value stays the enum name.
 */
internal val RULE_TRANSACTION_TYPE_OPTIONS: List<Pair<String, Int>> = listOf(
    "INCOME" to R.string.rules_type_income,
    "EXPENSE" to R.string.rules_type_expense,
    "CREDIT" to R.string.rules_type_credit,
    "TRANSFER" to R.string.rules_type_transfer,
    "INVESTMENT" to R.string.rules_type_investment
)

/** User-facing label for a stored transaction-type value, falling back to the raw value. */
@Composable
internal fun ruleTransactionTypeLabel(value: String): String =
    RULE_TRANSACTION_TYPE_OPTIONS.firstOrNull { it.first.equals(value, ignoreCase = true) }
        ?.let { stringResource(it.second) }
        ?: value

/** Day-of-week condition values ("1" = Monday) → short display label. */
private val RULE_DAYS_OF_WEEK: List<Pair<String, Int>> = listOf(
    "1" to R.string.rules_day_mon,
    "2" to R.string.rules_day_tue,
    "3" to R.string.rules_day_wed,
    "4" to R.string.rules_day_thu,
    "5" to R.string.rules_day_fri,
    "6" to R.string.rules_day_sat,
    "7" to R.string.rules_day_sun
)

private val RULE_RADIUS_OPTIONS: List<Pair<Double, Int>> = listOf(
    50.0 to R.string.rules_radius_50m,
    200.0 to R.string.rules_radius_200m,
    500.0 to R.string.rules_radius_500m,
    1000.0 to R.string.rules_radius_1km
)

/** The operator a field should reset to when it becomes the condition's field. */
private fun TransactionField.defaultConditionOperator(): ConditionOperator = when (this) {
    TransactionField.AMOUNT -> ConditionOperator.LESS_THAN
    TransactionField.TRANSACTION_TIME -> ConditionOperator.LESS_THAN
    TransactionField.TRANSACTION_HOUR -> ConditionOperator.EQUALS
    TransactionField.TRANSACTION_DAY_OF_WEEK -> ConditionOperator.EQUALS
    TransactionField.TRANSACTION_DAY_OF_MONTH -> ConditionOperator.EQUALS
    TransactionField.TRANSACTION_DATE -> ConditionOperator.EQUALS
    TransactionField.ACCOUNT -> ConditionOperator.EQUALS
    TransactionField.TYPE -> ConditionOperator.EQUALS
    TransactionField.IS_RECURRING -> ConditionOperator.EQUALS
    TransactionField.EXCLUDED_FROM_ANALYTICS -> ConditionOperator.EQUALS
    TransactionField.CURRENCY -> ConditionOperator.EQUALS
    TransactionField.LOCATION -> ConditionOperator.WITHIN_RADIUS
    else -> ConditionOperator.CONTAINS
}

/**
 * Operators offered for a condition field, paired with their display label.
 *
 * The set and its order come from [supportedOperators] so the picker and the
 * rule importer can't drift apart; only the wording lives here, since the same
 * operator reads differently per field ("<" for an amount, "before" for a time).
 */
private fun conditionOperatorsForField(
    field: TransactionField
): List<Pair<ConditionOperator, Int>> =
    supportedOperators(field).map { operator -> operator to operator.labelFor(field) }

@StringRes
private fun ConditionOperator.labelFor(field: TransactionField): Int = when (field) {
    TransactionField.AMOUNT -> when (this) {
        ConditionOperator.LESS_THAN -> R.string.rules_op_less_than_symbol
        ConditionOperator.GREATER_THAN -> R.string.rules_op_greater_than_symbol
        else -> R.string.rules_op_equals_symbol
    }
    TransactionField.TRANSACTION_TIME -> when (this) {
        ConditionOperator.LESS_THAN -> R.string.rules_op_before
        ConditionOperator.GREATER_THAN -> R.string.rules_op_after
        ConditionOperator.GREATER_THAN_OR_EQUAL -> R.string.rules_op_at_or_after
        ConditionOperator.LESS_THAN_OR_EQUAL -> R.string.rules_op_at_or_before
        else -> R.string.rules_op_exactly_at
    }
    TransactionField.TRANSACTION_HOUR,
    TransactionField.TRANSACTION_DAY_OF_MONTH,
    TransactionField.TRANSACTION_DATE -> when (this) {
        ConditionOperator.LESS_THAN -> R.string.rules_op_before
        ConditionOperator.GREATER_THAN -> R.string.rules_op_after
        ConditionOperator.IN -> R.string.rules_op_is_any_of
        else -> R.string.rules_op_is
    }
    TransactionField.TYPE,
    TransactionField.TRANSACTION_DAY_OF_WEEK,
    TransactionField.ACCOUNT,
    TransactionField.CURRENCY,
    TransactionField.IS_RECURRING,
    TransactionField.EXCLUDED_FROM_ANALYTICS -> when (this) {
        ConditionOperator.NOT_EQUALS -> R.string.rules_op_is_not
        ConditionOperator.IN -> R.string.rules_op_is_any_of
        ConditionOperator.CONTAINS -> R.string.rules_op_contains
        else -> R.string.rules_op_is
    }
    TransactionField.LOCATION -> when (this) {
        ConditionOperator.IS_EMPTY -> R.string.rules_op_is_empty
        ConditionOperator.IS_NOT_EMPTY -> R.string.rules_op_is_not_empty
        else -> R.string.rules_op_within_radius
    }
    else -> when (this) {
        ConditionOperator.EQUALS -> R.string.rules_op_equals
        ConditionOperator.NOT_EQUALS -> R.string.rules_op_is_not
        ConditionOperator.STARTS_WITH -> R.string.rules_op_starts_with
        ConditionOperator.IN -> R.string.rules_op_is_any_of
        ConditionOperator.IS_EMPTY -> R.string.rules_op_is_empty
        ConditionOperator.IS_NOT_EMPTY -> R.string.rules_op_is_not_empty
        else -> R.string.rules_op_contains
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateRuleScreen(
    onNavigateBack: () -> Unit,
    onSaveRule: (TransactionRule) -> Unit,
    existingRule: TransactionRule? = null,
    // True only when editing a saved rule. A duplicate passes a prefilled [existingRule]
    // (carrying a fresh id) but isEditing = false, so it saves as a brand-new rule.
    // Defaults to false: a non-null prefill must NOT imply edit, or a duplicate that
    // omits this flag would overwrite its source. Callers state edit intent explicitly.
    isEditing: Boolean = false,
    allAccounts: List<RulesViewModel.AccountInfo> = emptyList(),
    allCategories: List<CategoryEntity> = emptyList(),
    allMerchants: List<String> = emptyList(),
    allTags: List<String> = emptyList(),
    onGetCurrentLocation: (() -> Pair<Double, Double>?)? = null
) {
    var ruleName by remember(existingRule) { mutableStateOf(existingRule?.name ?: "") }
    var description by remember(existingRule) { mutableStateOf(existingRule?.description ?: "") }

    // Initialize conditions list from existing rule or use single default condition
    var conditions by remember(existingRule) {
        mutableStateOf(existingRule?.conditions?.toMutableList() ?: mutableListOf(
            RuleCondition(
                field = TransactionField.AMOUNT,
                operator = ConditionOperator.LESS_THAN,
                value = ""
            )
        ))
    }

    // Initialize actions list from existing rule or use a single default action
    var actions by remember(existingRule) {
        mutableStateOf(
            existingRule?.actions?.takeIf { it.isNotEmpty() }
                ?: listOf(
                    RuleAction(
                        field = TransactionField.CATEGORY,
                        actionType = ActionType.SET,
                        value = ""
                    )
                )
        )
    }

    // Holds a pending switch-to-BLOCK while we confirm discarding the other actions.
    var pendingBlockAction by remember { mutableStateOf<RuleAction?>(null) }

    val categoryMap = remember(allCategories) { allCategories.associateBy { it.name } }
    val conditionConstrainedTypes = remember(conditions) {
        conditions.mapNotNull { cond ->
            if (cond.field == TransactionField.TYPE && cond.operator == ConditionOperator.EQUALS) {
                runCatching { TransactionType.valueOf(cond.value.trim().uppercase()) }.getOrNull()
            } else null
        }
    }
    val actionTargetType = remember(actions) {
        actions.lastOrNull { it.field == TransactionField.TYPE && it.actionType == ActionType.SET && it.value.isNotBlank() }
            ?.let { runCatching { TransactionType.valueOf(it.value.trim().uppercase()) }.getOrNull() }
    }
    val categoriesForConditions = remember(allCategories, conditionConstrainedTypes) {
        if (conditionConstrainedTypes.isEmpty()) allCategories
        else allCategories.filter { cat ->
            conditionConstrainedTypes.any { type -> isCategoryCompatibleWithType(cat, type.toFilter()) }
        }
    }
    val categoriesForActions = remember(allCategories, actionTargetType, conditionConstrainedTypes) {
        val types = actionTargetType?.let { listOf(it) } ?: conditionConstrainedTypes
        if (types.isEmpty()) allCategories
        else allCategories.filter { cat ->
            types.any { type -> isCategoryCompatibleWithType(cat, type.toFilter()) }
        }
    }

    // Common presets for quick setup
    val commonPresets = listOf(
        R.string.rules_preset_block_otps to {
            ruleName = "Block OTP Messages"
            conditions = mutableListOf(
                RuleCondition(
                    field = TransactionField.SMS_TEXT,
                    operator = ConditionOperator.CONTAINS,
                    value = "OTP"
                )
            )
            actions = listOf(
                RuleAction(
                    field = TransactionField.CATEGORY,
                    actionType = ActionType.BLOCK,
                    value = ""
                )
            )
        },
        R.string.rules_preset_block_small to {
            ruleName = "Block Small Transactions"
            conditions = mutableListOf(
                RuleCondition(
                    field = TransactionField.AMOUNT,
                    operator = ConditionOperator.LESS_THAN,
                    value = "10"
                )
            )
            actions = listOf(
                RuleAction(
                    field = TransactionField.CATEGORY,
                    actionType = ActionType.BLOCK,
                    value = ""
                )
            )
        },
        R.string.rules_preset_small_food to {
            ruleName = "Small Food Payments"
            conditions = mutableListOf(
                RuleCondition(
                    field = TransactionField.AMOUNT,
                    operator = ConditionOperator.LESS_THAN,
                    value = "200"
                )
            )
            actions = listOf(
                RuleAction(
                    field = TransactionField.CATEGORY,
                    actionType = ActionType.SET,
                    value = "Food & Dining"
                )
            )
        },
        R.string.rules_preset_standardize_merchant to {
            ruleName = "Standardize Merchant Name"
            conditions = mutableListOf(
                RuleCondition(
                    field = TransactionField.MERCHANT,
                    operator = ConditionOperator.CONTAINS,
                    value = "AMZN"
                )
            )
            actions = listOf(
                RuleAction(
                    field = TransactionField.MERCHANT,
                    actionType = ActionType.SET,
                    value = "Amazon"
                )
            )
        },
        R.string.rules_preset_mark_income to {
            ruleName = "Mark Credits as Income"
            conditions = mutableListOf(
                RuleCondition(
                    field = TransactionField.SMS_TEXT,
                    operator = ConditionOperator.CONTAINS,
                    value = "credited"
                )
            )
            actions = listOf(
                RuleAction(
                    field = TransactionField.TYPE,
                    actionType = ActionType.SET,
                    value = "INCOME"
                )
            )
        },
        R.string.rules_preset_daily_investment to {
            ruleName = "Daily Investment"
            conditions = mutableListOf(
                RuleCondition(
                    field = TransactionField.TRANSACTION_TIME,
                    operator = ConditionOperator.GREATER_THAN_OR_EQUAL,
                    value = "09:00"
                ),
                RuleCondition(
                    field = TransactionField.TRANSACTION_TIME,
                    operator = ConditionOperator.LESS_THAN,
                    value = "09:30"
                )
            )
            actions = listOf(
                RuleAction(
                    field = TransactionField.CATEGORY,
                    actionType = ActionType.SET,
                    value = "Investments"
                )
            )
        }
    )

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val hazeState = remember { HazeState() }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(if (isEditing) R.string.rules_edit_title else R.string.rules_create_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.rules_close))
                    }
                },
                actionContent = {
                    TextButton(
                        onClick = {
                            // Validate: rule name + all conditions have values + all actions are valid
                            val areConditionsValid = conditions.isNotEmpty() &&
                                conditions.all { it.validate() }
                            val isActionValid = actions.isNotEmpty() && actions.all { it.validate() }
                            val isValid = ruleName.isNotBlank() && areConditionsValid && isActionValid

                            if (isValid) {
                                val rule = TransactionRule(
                                    id = existingRule?.id ?: UUID.randomUUID().toString(),
                                    name = ruleName,
                                    description = description.takeIf { it.isNotBlank() },
                                    priority = existingRule?.priority ?: 100,
                                    conditions = conditions.toList(),
                                    actions = actions,
                                    isActive = existingRule?.isActive ?: true,
                                    isSystemTemplate = existingRule?.isSystemTemplate ?: false,
                                    createdAt = existingRule?.createdAt ?: System.currentTimeMillis(),
                                    updatedAt = System.currentTimeMillis()
                                )
                                onSaveRule(rule)
                            }
                        },
                        enabled = ruleName.isNotBlank() &&
                                 conditions.isNotEmpty() &&
                                 conditions.all { it.validate() } &&
                                 actions.isNotEmpty() &&
                                 actions.all { it.validate() },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.rules_save))
                    }
                },
                hazeState = hazeState
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .background(MaterialTheme.colorScheme.background)
                .padding(paddingValues)
                .padding(Dimensions.Padding.content)
                .imePadding()
                .overScrollVertical()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            // Quick presets
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(
                    modifier = Modifier.padding(Dimensions.Padding.content),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.rules_quick_templates),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        commonPresets.forEach { (label, action) ->
                            ElevatedAssistChip(
                                onClick = action,
                                label = { Text(stringResource(label), style = MaterialTheme.typography.bodySmall) }
                            )
                        }
                    }
                }
            }

            // Rule name and description
            TextField(
                value = ruleName,
                onValueChange = { ruleName = it },
                label = { Text(stringResource(R.string.rules_name_label)) },
                placeholder = { Text(stringResource(R.string.rules_name_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            TextField(
                value = description,
                onValueChange = { description = it },
                label = { Text(stringResource(R.string.rules_description_label)) },
                placeholder = { Text(stringResource(R.string.rules_description_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 3
            )

            // Conditions section (supports multiple)
            Card {
                Column(
                    modifier = Modifier.padding(Dimensions.Padding.content),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Icon(
                                Icons.Default.FilterList,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = stringResource(R.string.rules_when),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        TextButton(
                            onClick = {
                                conditions = (conditions + RuleCondition(
                                    field = TransactionField.AMOUNT,
                                    operator = ConditionOperator.LESS_THAN,
                                    value = ""
                                )).toMutableList()
                            },
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.rules_add_condition))
                        }
                    }

                    // Display all conditions
                    conditions.forEachIndexed { index, condition ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(Spacing.md),
                                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                // Header with logical-operator toggle and delete button
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (index == 0) {
                                        Text(
                                            text = stringResource(R.string.rules_condition),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium
                                        )
                                    } else {
                                        LogicalOperatorToggle(
                                            selected = condition.logicalOperator,
                                            onSelect = { newOp ->
                                                conditions = conditions.toMutableList().apply {
                                                    set(index, condition.copy(logicalOperator = newOp))
                                                }
                                            }
                                        )
                                    }
                                    if (conditions.size > 1) {
                                        IconButton(
                                            onClick = {
                                                conditions = conditions.toMutableList().apply { removeAt(index) }
                                            },
                                            modifier = Modifier.size(Dimensions.Component.minTouchTarget),
                                            shapes = IconButtonDefaults.shapes()
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = stringResource(R.string.rules_remove_condition),
                                                modifier = Modifier.size(Dimensions.Icon.small),
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }

                                // Field selector
                                ConditionFieldSelector(
                                    condition = condition,
                                    onConditionChange = { newCondition ->
                                        val updatedConditions = conditions.toMutableList().apply {
                                            set(index, newCondition)
                                        }
                                        // If a TYPE EQUALS condition changed, drop any now-incompatible CATEGORY condition/action (unless TYPE action overrides).
                                        val newTypes = updatedConditions.mapNotNull { c ->
                                            if (c.field == TransactionField.TYPE && c.operator == ConditionOperator.EQUALS) {
                                                runCatching { TransactionType.valueOf(c.value.trim().uppercase()) }.getOrNull()
                                            } else null
                                        }
                                        conditions = if (newTypes.isNotEmpty()) {
                                            updatedConditions.map { c ->
                                                if (c.field == TransactionField.CATEGORY && c.value.isNotBlank() &&
                                                    categoryMap.containsKey(c.value) &&
                                                    newTypes.none { t -> isCategoryNameCompatibleWithType(c.value, categoryMap, t) }
                                                ) {
                                                    c.copy(value = "")
                                                } else c
                                            }.toMutableList()
                                        } else {
                                            updatedConditions
                                        }
                                        if (actionTargetType == null && newTypes.isNotEmpty()) {
                                            actions = actions.map { a ->
                                                if (a.field == TransactionField.CATEGORY && a.actionType == ActionType.SET &&
                                                    a.value.isNotBlank() && categoryMap.containsKey(a.value) &&
                                                    newTypes.none { t -> isCategoryNameCompatibleWithType(a.value, categoryMap, t) }
                                                ) {
                                                    a.copy(value = "")
                                                } else a
                                            }
                                        }
                                    },
                                    allAccounts = allAccounts,
                                    allCategories = categoriesForConditions,
                                    allMerchants = allMerchants,
                                    allTags = allTags,
                                    onGetCurrentLocation = onGetCurrentLocation
                                )
                            }
                        }
                    }
                }
            }

            // Action section (supports multiple)
            Card {
                Column(
                    modifier = Modifier.padding(Dimensions.Padding.content),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = stringResource(R.string.rules_then),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        // BLOCK drops the transaction, so it's terminal — no further
                        // actions can run alongside it. Hide "Add Action" while one exists.
                        if (actions.none { it.actionType == ActionType.BLOCK }) {
                            TextButton(
                                onClick = {
                                    actions = actions + RuleAction(
                                        field = TransactionField.CATEGORY,
                                        actionType = ActionType.SET,
                                        value = ""
                                    )
                                },
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                                Spacer(modifier = Modifier.width(Spacing.xs))
                                Text(stringResource(R.string.rules_add_action))
                            }
                        }
                    }

                    // Display all actions
                    actions.forEachIndexed { index, action ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(Spacing.md),
                                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                // Header with delete button
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (actions.size > 1) stringResource(R.string.rules_action_numbered, index + 1) else stringResource(R.string.rules_action),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (actions.size > 1) {
                                        IconButton(
                                            onClick = {
                                                actions = actions.toMutableList().apply { removeAt(index) }
                                            },
                                            modifier = Modifier.size(Dimensions.Component.minTouchTarget),
                                            shapes = IconButtonDefaults.shapes()
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = stringResource(R.string.rules_remove_action),
                                                modifier = Modifier.size(Dimensions.Icon.small),
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }

                                // Per-action editor
                                ActionEditor(
                                    action = action,
                                    onActionChange = { updated ->
                                        // BLOCK is terminal — it drops the transaction, so the other
                                        // actions can't run. If the user switches to BLOCK while other
                                        // actions exist, confirm before discarding them (no silent
                                        // data loss); otherwise apply the change directly.
                                        if (updated.actionType == ActionType.BLOCK && actions.size > 1) {
                                            pendingBlockAction = updated
                                        } else {
                                            val updatedList = actions.toMutableList().apply { set(index, updated) }
                                            val resolvedType = if (updated.field == TransactionField.TYPE && updated.actionType == ActionType.SET) {
                                                runCatching { TransactionType.valueOf(updated.value.trim().uppercase()) }.getOrNull()
                                            } else {
                                                actionTargetType
                                            }
                                            actions = if (resolvedType != null) {
                                                updatedList.map { a ->
                                                    if (a.field == TransactionField.CATEGORY && a.actionType == ActionType.SET &&
                                                        a.value.isNotBlank() && categoryMap.containsKey(a.value) &&
                                                        !isCategoryNameCompatibleWithType(a.value, categoryMap, resolvedType)
                                                    ) {
                                                        a.copy(value = "")
                                                    } else a
                                                }
                                            } else {
                                                updatedList
                                            }
                                        }
                                    },
                                    allAccounts = allAccounts,
                                    allCategories = categoriesForActions,
                                    allMerchants = allMerchants,
                                    allTags = allTags,
                                    onGetCurrentLocation = onGetCurrentLocation
                                )
                            }
                        }
                    }
                }
            }

            // Preview
            val showPreview = ruleName.isNotBlank() &&
                             conditions.isNotEmpty() &&
                             conditions.all { it.validate() } &&
                             actions.isNotEmpty() &&
                             actions.all { it.validate() }
            if (showPreview) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(Dimensions.Padding.content),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Text(
                            text = stringResource(R.string.rules_preview_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = run {
                                val yesLabel = stringResource(R.string.rules_yes)
                                val noLabel = stringResource(R.string.rules_no)
                                val conditionTexts = conditions.map { condition ->
                                    val fieldName = stringResource(
                                        when (condition.field) {
                                            TransactionField.AMOUNT -> R.string.rules_preview_field_amount
                                            TransactionField.TYPE -> R.string.rules_preview_field_type
                                            TransactionField.CATEGORY -> R.string.rules_preview_field_category
                                            TransactionField.MERCHANT -> R.string.rules_preview_field_merchant
                                            TransactionField.NARRATION -> R.string.rules_preview_field_description
                                            TransactionField.SMS_TEXT -> R.string.rules_preview_field_sms_text
                                            TransactionField.BANK_NAME -> R.string.rules_preview_field_bank
                                            TransactionField.TRANSACTION_TIME -> R.string.rules_preview_field_time
                                            TransactionField.TRANSACTION_HOUR -> R.string.rules_preview_field_hour
                                            TransactionField.TRANSACTION_DAY_OF_WEEK -> R.string.rules_preview_field_day_of_week
                                            TransactionField.TRANSACTION_DAY_OF_MONTH -> R.string.rules_preview_field_day_of_month
                                            TransactionField.TRANSACTION_DATE -> R.string.rules_preview_field_date
                                            TransactionField.ACCOUNT -> R.string.rules_preview_field_account
                                            TransactionField.TAGS -> R.string.rules_preview_field_tags
                                            TransactionField.LOCATION -> R.string.rules_preview_field_location
                                            TransactionField.REFERENCE -> R.string.rules_preview_field_reference
                                            TransactionField.IS_RECURRING -> R.string.rules_preview_field_is_recurring
                                            TransactionField.EXCLUDED_FROM_ANALYTICS -> R.string.rules_preview_field_excluded_from_analytics
                                            TransactionField.CURRENCY -> R.string.rules_preview_field_currency
                                            TransactionField.SMS_SENDER -> R.string.rules_preview_field_sms_sender
                                        }
                                    )
                                    val operatorText = stringResource(
                                        when {
                                            // before/after reads as time; amounts compare as numbers.
                                            condition.field == TransactionField.AMOUNT && condition.operator == ConditionOperator.LESS_THAN -> R.string.rules_preview_op_less_than
                                            condition.field == TransactionField.AMOUNT && condition.operator == ConditionOperator.GREATER_THAN -> R.string.rules_preview_op_greater_than
                                            else -> when (condition.operator) {
                                                ConditionOperator.LESS_THAN -> R.string.rules_preview_op_before
                                                ConditionOperator.GREATER_THAN -> R.string.rules_preview_op_after
                                                ConditionOperator.LESS_THAN_OR_EQUAL -> R.string.rules_preview_op_at_or_before
                                                ConditionOperator.GREATER_THAN_OR_EQUAL -> R.string.rules_preview_op_at_or_after
                                                ConditionOperator.EQUALS -> R.string.rules_preview_op_is
                                                ConditionOperator.CONTAINS -> R.string.rules_preview_op_contains
                                                ConditionOperator.STARTS_WITH -> R.string.rules_preview_op_starts_with
                                                ConditionOperator.IN -> R.string.rules_preview_op_is_any_of
                                                ConditionOperator.NOT_EQUALS -> R.string.rules_preview_op_is_not
                                                ConditionOperator.WITHIN_RADIUS -> R.string.rules_preview_op_within_radius
                                                ConditionOperator.IS_EMPTY -> R.string.rules_preview_op_is_empty
                                                ConditionOperator.IS_NOT_EMPTY -> R.string.rules_preview_op_is_not_empty
                                                else -> R.string.rules_preview_op_matches
                                            }
                                        }
                                    )
                                    val valueText = when {
                                        condition.operator == ConditionOperator.IS_EMPTY ||
                                            condition.operator == ConditionOperator.IS_NOT_EMPTY -> ""
                                        condition.field == TransactionField.TYPE -> ruleTransactionTypeLabel(condition.value)
                                        condition.field == TransactionField.CATEGORY -> categoryLabel(condition.value)
                                        condition.field == TransactionField.TRANSACTION_DAY_OF_WEEK ->
                                            condition.value.split(",").map { day ->
                                                RULE_DAYS_OF_WEEK.firstOrNull { it.first == day.trim() }
                                                    ?.let { stringResource(it.second) } ?: day
                                            }.joinToString(", ")
                                        condition.field == TransactionField.ACCOUNT -> {
                                            val parts = condition.value.split("||")
                                            if (parts.size == 2) {
                                                AccountBalanceEntity.accountLabel(parts[0], parts[1])
                                            } else {
                                                condition.value
                                            }
                                        }
                                        condition.field == TransactionField.LOCATION -> {
                                            val parsed = LocationUtils.parseLocationCondition(condition.value)
                                            if (parsed != null) {
                                                val (lat, lng, radius) = parsed
                                                "${LocationUtils.formatCoordinates(lat, lng)} (${radius.toInt()}m)"
                                            } else {
                                                condition.value
                                            }
                                        }
                                        condition.field == TransactionField.IS_RECURRING ||
                                            condition.field == TransactionField.EXCLUDED_FROM_ANALYTICS ->
                                            if (condition.value.equals("true", ignoreCase = true)) yesLabel else noLabel
                                        else -> condition.value
                                    }
                                    if (valueText.isEmpty()) "$fieldName $operatorText"
                                    else stringResource(R.string.rules_preview_condition, fieldName, operatorText, valueText)
                                }
                                val actionTexts = actions.map { action ->
                                    if (action.actionType == ActionType.BLOCK) {
                                        stringResource(R.string.rules_preview_action_block)
                                    } else if (action.field == TransactionField.TAGS) {
                                        stringResource(
                                            if (action.actionType == ActionType.ADD_TAG) R.string.rules_preview_action_add_tag
                                            else R.string.rules_preview_action_remove_tag,
                                            action.value
                                        )
                                    } else {
                                        val fieldName = stringResource(
                                            when (action.field) {
                                                TransactionField.CATEGORY -> R.string.rules_preview_field_category
                                                TransactionField.MERCHANT -> R.string.rules_preview_field_merchant
                                                TransactionField.TYPE -> R.string.rules_preview_field_type
                                                TransactionField.NARRATION -> R.string.rules_preview_field_description
                                                TransactionField.BANK_NAME -> R.string.rules_preview_field_bank
                                                TransactionField.ACCOUNT -> R.string.rules_preview_field_account
                                                TransactionField.LOCATION -> R.string.rules_preview_field_location
                                                TransactionField.REFERENCE -> R.string.rules_preview_field_reference
                                                TransactionField.IS_RECURRING -> R.string.rules_preview_field_is_recurring
                                                TransactionField.EXCLUDED_FROM_ANALYTICS -> R.string.rules_preview_field_excluded_from_analytics
                                                TransactionField.CURRENCY -> R.string.rules_preview_field_currency
                                                else -> R.string.rules_preview_field_generic
                                            }
                                        )
                                        // Show user-friendly labels for structured action values too
                                        val displayValue = when (action.field) {
                                            TransactionField.TYPE -> ruleTransactionTypeLabel(action.value)
                                            TransactionField.CATEGORY -> categoryLabel(action.value)
                                            TransactionField.ACCOUNT -> {
                                                val parts = action.value.split("||")
                                                if (parts.size == 2) AccountBalanceEntity.accountLabel(parts[0], parts[1])
                                                else action.value
                                            }
                                            TransactionField.IS_RECURRING,
                                            TransactionField.EXCLUDED_FROM_ANALYTICS ->
                                                if (action.value.equals("true", ignoreCase = true)) yesLabel else noLabel
                                            else -> action.value
                                        }
                                        when (action.actionType) {
                                            ActionType.APPEND -> stringResource(R.string.rules_preview_action_append, displayValue, fieldName)
                                            ActionType.PREPEND -> stringResource(R.string.rules_preview_action_prepend, displayValue, fieldName)
                                            ActionType.CLEAR -> stringResource(R.string.rules_preview_action_clear, fieldName)
                                            else -> stringResource(R.string.rules_preview_action_set, fieldName, displayValue)
                                        }
                                    }
                                }
                                stringResource(
                                    R.string.rules_preview_sentence,
                                    joinPreviewConditions(
                                        conditionTexts,
                                        conditions.map { it.logicalOperator },
                                        andFormat = stringResource(R.string.rules_preview_conditions_and),
                                        orFormat = stringResource(R.string.rules_preview_conditions_or)
                                    ),
                                    actionTexts.reduce { acc, text -> stringResource(R.string.rules_preview_actions_and, acc, text) }
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }
    }

    // Confirm before BLOCK discards the other (possibly filled-in) actions.
    if (pendingBlockAction != null) {
        AlertDialog(
            onDismissRequest = { pendingBlockAction = null },
            title = { Text(stringResource(R.string.rules_block_confirm_title)) },
            text = {
                Text(stringResource(R.string.rules_block_confirm_body))
            },
            confirmButton = {
                TextButton(onClick = {
                    actions = listOf(pendingBlockAction!!)
                    pendingBlockAction = null
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.rules_block_confirm_action)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingBlockAction = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.rules_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConditionFieldSelector(
    condition: RuleCondition,
    onConditionChange: (RuleCondition) -> Unit,
    allAccounts: List<RulesViewModel.AccountInfo> = emptyList(),
    allCategories: List<CategoryEntity> = emptyList(),
    allMerchants: List<String> = emptyList(),
    allTags: List<String> = emptyList(),
    onGetCurrentLocation: (() -> Pair<Double, Double>?)? = null
) {
    var fieldDropdownExpanded by remember { mutableStateOf(false) }

    // Field selector
    ExposedDropdownMenuBox(
        expanded = fieldDropdownExpanded,
        onExpandedChange = { fieldDropdownExpanded = !fieldDropdownExpanded }
    ) {
        val fieldOptions = listOf(
            TransactionField.AMOUNT to R.string.rules_field_amount,
            TransactionField.TYPE to R.string.rules_field_transaction_type,
            TransactionField.CATEGORY to R.string.rules_field_category,
            TransactionField.MERCHANT to R.string.rules_field_merchant,
            TransactionField.NARRATION to R.string.rules_field_description,
            TransactionField.SMS_TEXT to R.string.rules_field_sms_text,
            TransactionField.SMS_SENDER to R.string.rules_field_sms_sender,
            TransactionField.BANK_NAME to R.string.rules_field_bank_name,
            TransactionField.ACCOUNT to R.string.rules_field_account,
            TransactionField.LOCATION to R.string.rules_field_location,
            TransactionField.REFERENCE to R.string.rules_field_reference,
            TransactionField.IS_RECURRING to R.string.rules_field_is_recurring,
            TransactionField.EXCLUDED_FROM_ANALYTICS to R.string.rules_field_excluded_from_analytics,
            TransactionField.CURRENCY to R.string.rules_field_currency,
            TransactionField.TRANSACTION_TIME to R.string.rules_field_time_of_day,
            TransactionField.TRANSACTION_HOUR to R.string.rules_field_hour,
            TransactionField.TRANSACTION_DAY_OF_WEEK to R.string.rules_field_day_of_week,
            TransactionField.TRANSACTION_DAY_OF_MONTH to R.string.rules_field_day_of_month,
            TransactionField.TRANSACTION_DATE to R.string.rules_field_date
        )
        TextField(
            value = stringResource(fieldOptions.firstOrNull { it.first == condition.field }?.second ?: R.string.rules_field_amount),
            onValueChange = { },
            readOnly = true,
            label = { Text(stringResource(R.string.rules_field_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = fieldDropdownExpanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = fieldDropdownExpanded,
            onDismissRequest = { fieldDropdownExpanded = false }
        ) {
            fieldOptions.forEach { (field, label) ->
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        // Reset value AND operator: the previous operator may be invalid for the
                        // new field (e.g. keeping "<" from Amount when switching to Transaction
                        // Type, which only supports is / is not).
                        onConditionChange(
                            condition.copy(
                                field = field,
                                value = "",
                                operator = field.defaultConditionOperator()
                            )
                        )
                        fieldDropdownExpanded = false
                    }
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(Spacing.sm))

    // Operator selector
    val operators = conditionOperatorsForField(condition.field)

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        modifier = Modifier.fillMaxWidth()
    ) {
        operators.forEach { (op, label) ->
            FilterChip(
                selected = condition.operator == op,
                shapes = FilterChipDefaults.shapes(),
                colors = FilterChipDefaults.filterChipColors(),
                onClick = { onConditionChange(condition.copy(operator = op)) },
                label = { Text(stringResource(label)) }
            )
        }
    }

    Spacer(modifier = Modifier.height(Spacing.sm))

    // Value input (hidden for IS_EMPTY / IS_NOT_EMPTY which take no value)
    if (condition.operator != ConditionOperator.IS_EMPTY &&
        condition.operator != ConditionOperator.IS_NOT_EMPTY
    ) when (condition.field) {
        TransactionField.TYPE -> {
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
                        selected = condition.value.equals(type, ignoreCase = true),
                        shapes = FilterChipDefaults.shapes(),
                        colors = FilterChipDefaults.filterChipColors(),
                        onClick = { onConditionChange(condition.copy(value = type)) },
                        label = {
                            Text(stringResource(displayLabel), style = MaterialTheme.typography.bodySmall)
                        }
                    )
                }
            }
        }

        TransactionField.TRANSACTION_DAY_OF_WEEK -> {
            val days = RULE_DAYS_OF_WEEK
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (condition.operator == ConditionOperator.IN ||
                    condition.operator == ConditionOperator.NOT_IN
                ) {
                    val selectedDays = condition.value.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
                    days.forEach { (value, label) ->
                        FilterChip(
                            selected = value in selectedDays,
                            shapes = FilterChipDefaults.shapes(),
                            colors = FilterChipDefaults.filterChipColors(),
                            onClick = {
                                val newSet = if (value in selectedDays) selectedDays - value else selectedDays + value
                                onConditionChange(condition.copy(value = newSet.sorted().joinToString(",")))
                            },
                            label = { Text(stringResource(label), style = MaterialTheme.typography.bodySmall) }
                        )
                    }
                } else {
                    days.forEach { (value, label) ->
                        FilterChip(
                            selected = condition.value == value,
                            shapes = FilterChipDefaults.shapes(),
                            colors = FilterChipDefaults.filterChipColors(),
                            onClick = { onConditionChange(condition.copy(value = value)) },
                            label = { Text(stringResource(label), style = MaterialTheme.typography.bodySmall) }
                        )
                    }
                }
            }
        }

        TransactionField.TRANSACTION_DAY_OF_MONTH -> {
            TextField(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) },
                label = { Text(stringResource(R.string.rules_day_of_month_label)) },
                placeholder = { Text(stringResource(R.string.rules_day_of_month_placeholder)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }

        TransactionField.TRANSACTION_TIME -> {
            var showTimePicker by remember { mutableStateOf(false) }
            val initialHour = condition.value.split(":").getOrNull(0)?.toIntOrNull() ?: 9
            val initialMinute = condition.value.split(":").getOrNull(1)?.toIntOrNull() ?: 0
            val timePickerState = rememberTimePickerState(
                initialHour = initialHour,
                initialMinute = initialMinute
            )

            TextField(
                value = condition.value,
                onValueChange = { },
                readOnly = true,
                label = { Text(stringResource(R.string.rules_time_label)) },
                placeholder = { Text(stringResource(R.string.rules_time_placeholder)) },
                trailingIcon = {
                    IconButton(onClick = { showTimePicker = true }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.AccessTime, contentDescription = stringResource(R.string.rules_pick_time))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            if (showTimePicker) {
                AlertDialog(
                    onDismissRequest = { showTimePicker = false },
                    confirmButton = {
                        TextButton(onClick = {
                            val formatted = String.format("%02d:%02d", timePickerState.hour, timePickerState.minute)
                            onConditionChange(condition.copy(value = formatted))
                            showTimePicker = false
                        }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.rules_ok)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showTimePicker = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.rules_cancel)) }
                    },
                    text = { TimePicker(state = timePickerState) }
                )
            }
        }

        TransactionField.TRANSACTION_HOUR -> {
            TextField(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) },
                label = { Text(stringResource(R.string.rules_hour_label)) },
                placeholder = { Text(stringResource(R.string.rules_hour_placeholder)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }

        TransactionField.TRANSACTION_DATE -> {
            TextField(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) },
                label = { Text(stringResource(R.string.rules_date_label)) },
                placeholder = { Text(stringResource(R.string.rules_date_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }

        TransactionField.CATEGORY -> {
            var categoryDropdownExpanded by remember { mutableStateOf(false) }
            val context = LocalContext.current
            val filteredCategories = remember(condition.value, allCategories, context) {
                val query = condition.value.trim()
                if (query.isEmpty()) allCategories
                else allCategories.filter {
                    it.name.contains(query, ignoreCase = true) ||
                    CategoryMapping.label(context, it.name).contains(query, ignoreCase = true)
                }
            }


            ExposedDropdownMenuBox(
                expanded = categoryDropdownExpanded,
                onExpandedChange = { categoryDropdownExpanded = it }
            ) {
                TextField(
                    value = condition.value,
                    onValueChange = {
                        onConditionChange(condition.copy(value = it))
                        categoryDropdownExpanded = true
                    },
                    label = { Text(stringResource(R.string.rules_field_category)) },
                    placeholder = { Text(stringResource(R.string.rules_category_name_placeholder)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryDropdownExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                    singleLine = true
                )
                if (filteredCategories.isNotEmpty()) {
                    ExposedDropdownMenu(
                        expanded = categoryDropdownExpanded,
                        onDismissRequest = { categoryDropdownExpanded = false }
                    ) {
                        filteredCategories.forEach { cat ->
                            DropdownMenuItem(
                                text = { CategoryChip(category = cat) },
                                onClick = {
                                    onConditionChange(condition.copy(value = cat.name))
                                    categoryDropdownExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        TransactionField.MERCHANT -> {
            var merchantDropdownExpanded by remember { mutableStateOf(false) }
            val filteredMerchants = remember(condition.value, allMerchants) {
                val query = condition.value.trim()
                if (query.isEmpty()) allMerchants
                else allMerchants.filter { it.contains(query, ignoreCase = true) }
            }


            ExposedDropdownMenuBox(
                expanded = merchantDropdownExpanded,
                onExpandedChange = { merchantDropdownExpanded = it }
            ) {
                TextField(
                    value = condition.value,
                    onValueChange = {
                        onConditionChange(condition.copy(value = it))
                        merchantDropdownExpanded = true
                    },
                    label = { Text(stringResource(R.string.rules_field_merchant)) },
                    placeholder = { Text(stringResource(R.string.rules_value_placeholder_merchant)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = merchantDropdownExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                    singleLine = true
                )
                if (filteredMerchants.isNotEmpty()) {
                    ExposedDropdownMenu(
                        expanded = merchantDropdownExpanded,
                        onDismissRequest = { merchantDropdownExpanded = false }
                    ) {
                        filteredMerchants.forEach { m ->
                            DropdownMenuItem(
                                text = { Text(m) },
                                onClick = {
                                    onConditionChange(condition.copy(value = m))
                                    merchantDropdownExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        TransactionField.TAGS -> {
            var tagDropdownExpanded by remember { mutableStateOf(false) }
            val filteredTags = remember(condition.value, allTags) {
                val query = condition.value.trim()
                if (query.isEmpty()) allTags
                else allTags.filter { it.contains(query, ignoreCase = true) }
            }
            val topTags = remember(allTags) { allTags.take(8) }

            if (topTags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    topTags.forEach { tag ->
                        ElevatedAssistChip(
                            onClick = { onConditionChange(condition.copy(value = tag)) },
                            label = { Text(tag, style = MaterialTheme.typography.bodySmall) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(Spacing.xs))
            }

            ExposedDropdownMenuBox(
                expanded = tagDropdownExpanded,
                onExpandedChange = { tagDropdownExpanded = it }
            ) {
                TextField(
                    value = condition.value,
                    onValueChange = {
                        onConditionChange(condition.copy(value = it))
                        tagDropdownExpanded = true
                    },
                    label = { Text(stringResource(R.string.rules_field_tags)) },
                    placeholder = { Text(stringResource(R.string.rules_tag_name_label)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = tagDropdownExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                    singleLine = true
                )
                if (filteredTags.isNotEmpty()) {
                    ExposedDropdownMenu(
                        expanded = tagDropdownExpanded,
                        onDismissRequest = { tagDropdownExpanded = false }
                    ) {
                        filteredTags.take(15).forEach { tag ->
                            DropdownMenuItem(
                                text = { Text(tag) },
                                onClick = {
                                    onConditionChange(condition.copy(value = tag))
                                    tagDropdownExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        TransactionField.BANK_NAME -> {
            var bankDropdownExpanded by remember { mutableStateOf(false) }
            val banks = remember(allAccounts) { allAccounts.map { it.bankName }.distinct().filter { it.isNotBlank() } }
            val filteredBanks = remember(condition.value, banks) {
                val query = condition.value.trim()
                if (query.isEmpty()) banks
                else banks.filter { it.contains(query, ignoreCase = true) }
            }

            ExposedDropdownMenuBox(
                expanded = bankDropdownExpanded,
                onExpandedChange = { bankDropdownExpanded = it }
            ) {
                TextField(
                    value = condition.value,
                    onValueChange = {
                        onConditionChange(condition.copy(value = it))
                        bankDropdownExpanded = true
                    },
                    label = { Text(stringResource(R.string.rules_field_bank_name)) },
                    placeholder = { Text(stringResource(R.string.rules_value_placeholder_bank)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = bankDropdownExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                    singleLine = true
                )
                if (filteredBanks.isNotEmpty()) {
                    ExposedDropdownMenu(
                        expanded = bankDropdownExpanded,
                        onDismissRequest = { bankDropdownExpanded = false }
                    ) {
                        filteredBanks.take(15).forEach { b ->
                            DropdownMenuItem(
                                text = { Text(b) },
                                onClick = {
                                    onConditionChange(condition.copy(value = b))
                                    bankDropdownExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        TransactionField.ACCOUNT -> {
            AccountDropdownPicker(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) },
                allAccounts = allAccounts
            )
        }

        TransactionField.LOCATION -> {
            LocationInputSection(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) },
                showRadius = true,
                onGetCurrentLocation = onGetCurrentLocation
            )
        }

        TransactionField.IS_RECURRING,
        TransactionField.EXCLUDED_FROM_ANALYTICS -> {
            BooleanFilterChips(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) }
            )
        }

        TransactionField.CURRENCY -> {
            CurrencyDropdownField(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) }
            )
        }

        else -> {
            TextField(
                value = condition.value,
                onValueChange = { onConditionChange(condition.copy(value = it)) },
                label = { Text(stringResource(R.string.rules_value_label)) },
                placeholder = {
                    Text(
                        stringResource(
                            when (condition.field) {
                                TransactionField.AMOUNT -> R.string.rules_value_placeholder_amount
                                TransactionField.SMS_TEXT -> R.string.rules_value_placeholder_sms_text
                                TransactionField.NARRATION -> R.string.rules_value_placeholder_description
                                TransactionField.REFERENCE -> R.string.rules_value_placeholder_reference
                                TransactionField.SMS_SENDER -> R.string.rules_value_placeholder_sms_sender
                                TransactionField.BANK_NAME -> R.string.rules_value_placeholder_bank
                                TransactionField.CATEGORY -> R.string.rules_value_placeholder_category
                                TransactionField.MERCHANT -> R.string.rules_value_placeholder_merchant
                                TransactionField.TYPE,
                                TransactionField.TRANSACTION_TIME,
                                TransactionField.TRANSACTION_HOUR,
                                TransactionField.TRANSACTION_DAY_OF_WEEK,
                                TransactionField.TRANSACTION_DAY_OF_MONTH,
                                TransactionField.TRANSACTION_DATE,
                                TransactionField.ACCOUNT,
                                TransactionField.TAGS,
                                TransactionField.LOCATION,
                                TransactionField.IS_RECURRING,
                                TransactionField.EXCLUDED_FROM_ANALYTICS,
                                TransactionField.CURRENCY -> R.string.rules_value_placeholder_generic
                            }
                        )
                    )
                },
                keyboardOptions = if (condition.field == TransactionField.AMOUNT) {
                    KeyboardOptions(keyboardType = KeyboardType.Number)
                } else {
                    KeyboardOptions.Default
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
    }
}

@Composable
private fun LogicalOperatorToggle(
    selected: LogicalOperator,
    onSelect: (LogicalOperator) -> Unit
) {
    ConnectedChoiceRow(
        options = listOf(LogicalOperator.AND, LogicalOperator.OR),
        selected = selected,
        onSelect = onSelect,
        label = { op ->
            stringResource(
                if (op == LogicalOperator.AND) R.string.rules_logical_and else R.string.rules_logical_or
            )
        },
        fillMaxWidth = false,
        textStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
    )
}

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
private fun ActionEditor(
    action: RuleAction,
    onActionChange: (RuleAction) -> Unit,
    allAccounts: List<RulesViewModel.AccountInfo> = emptyList(),
    allCategories: List<CategoryEntity> = emptyList(),
    allMerchants: List<String> = emptyList(),
    allTags: List<String> = emptyList(),
    onGetCurrentLocation: (() -> Pair<Double, Double>?)? = null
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
                value = stringResource(actionTypeLabel(action.actionType)),
                onValueChange = { },
                readOnly = true,
                label = { Text(stringResource(R.string.rules_action_type_label)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = actionTypeDropdownExpanded) },
                modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
            )
            ExposedDropdownMenu(
                expanded = actionTypeDropdownExpanded,
                onDismissRequest = { actionTypeDropdownExpanded = false }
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
                    value = stringResource(
                        when (action.field) {
                            TransactionField.CATEGORY -> R.string.rules_field_category
                            TransactionField.MERCHANT -> R.string.rules_field_merchant_name
                            TransactionField.TYPE -> R.string.rules_field_transaction_type
                            TransactionField.NARRATION -> R.string.rules_field_description
                            TransactionField.BANK_NAME -> R.string.rules_field_bank_name
                            TransactionField.ACCOUNT -> R.string.rules_field_account
                            TransactionField.LOCATION -> R.string.rules_field_location
                            TransactionField.REFERENCE -> R.string.rules_field_reference
                            TransactionField.IS_RECURRING -> R.string.rules_field_is_recurring
                            TransactionField.EXCLUDED_FROM_ANALYTICS -> R.string.rules_field_excluded_from_analytics
                            TransactionField.CURRENCY -> R.string.rules_field_currency
                            TransactionField.TAGS -> R.string.rules_field_tags
                            else -> R.string.rules_field_label
                        }
                    ),
                    onValueChange = { },
                    readOnly = true,
                    label = { Text(stringResource(R.string.rules_action)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = actionFieldDropdownExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                )
                ExposedDropdownMenu(
                    expanded = actionFieldDropdownExpanded,
                    onDismissRequest = { actionFieldDropdownExpanded = false }
                ) {
                    listOf(
                        TransactionField.CATEGORY to R.string.rules_field_category,
                        TransactionField.MERCHANT to R.string.rules_field_merchant_name,
                        TransactionField.TYPE to R.string.rules_field_transaction_type,
                        TransactionField.NARRATION to R.string.rules_field_description,
                        TransactionField.BANK_NAME to R.string.rules_field_bank_name,
                        TransactionField.ACCOUNT to R.string.rules_field_account,
                        TransactionField.LOCATION to R.string.rules_field_location,
                        TransactionField.REFERENCE to R.string.rules_field_reference,
                        TransactionField.IS_RECURRING to R.string.rules_field_is_recurring,
                        TransactionField.EXCLUDED_FROM_ANALYTICS to R.string.rules_field_excluded_from_analytics,
                        TransactionField.CURRENCY to R.string.rules_field_currency,
                        TransactionField.TAGS to R.string.rules_field_tags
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

            // Dynamic value input based on selected action field (hidden for CLEAR)
            if (action.actionType != ActionType.CLEAR) when (action.field) {
                TransactionField.CATEGORY -> {
                    var categoryDropdownExpanded by remember { mutableStateOf(false) }
                    val context = LocalContext.current
                    val filteredCategories = remember(action.value, allCategories, context) {
                        val query = action.value.trim()
                        if (query.isEmpty()) allCategories
                        else allCategories.filter {
                            it.name.contains(query, ignoreCase = true) ||
                            CategoryMapping.label(context, it.name).contains(query, ignoreCase = true)
                        }
                    }


                    ExposedDropdownMenuBox(
                        expanded = categoryDropdownExpanded,
                        onExpandedChange = { categoryDropdownExpanded = it }
                    ) {
                        TextField(
                            value = action.value,
                            onValueChange = {
                                onActionChange(action.copy(value = it))
                                categoryDropdownExpanded = true
                            },
                            label = { Text(stringResource(R.string.rules_category_name_label)) },
                            placeholder = { Text(stringResource(R.string.rules_category_name_placeholder)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = categoryDropdownExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                            singleLine = true
                        )
                        if (filteredCategories.isNotEmpty()) {
                            ExposedDropdownMenu(
                                expanded = categoryDropdownExpanded,
                                onDismissRequest = { categoryDropdownExpanded = false }
                            ) {
                                filteredCategories.forEach { cat ->
                                    DropdownMenuItem(
                                        text = { CategoryChip(category = cat) },
                                        onClick = {
                                            onActionChange(action.copy(value = cat.name))
                                            categoryDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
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
                    var merchantDropdownExpanded by remember { mutableStateOf(false) }
                    val filteredMerchants = remember(action.value, allMerchants) {
                        val query = action.value.trim()
                        if (query.isEmpty()) allMerchants
                        else allMerchants.filter { it.contains(query, ignoreCase = true) }
                    }


                    ExposedDropdownMenuBox(
                        expanded = merchantDropdownExpanded,
                        onExpandedChange = { merchantDropdownExpanded = it }
                    ) {
                        TextField(
                            value = action.value,
                            onValueChange = {
                                onActionChange(action.copy(value = it))
                                merchantDropdownExpanded = true
                            },
                            label = { Text(stringResource(R.string.rules_field_merchant_name)) },
                            placeholder = { Text(stringResource(R.string.rules_merchant_placeholder)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = merchantDropdownExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                            singleLine = true
                        )
                        if (filteredMerchants.isNotEmpty()) {
                            ExposedDropdownMenu(
                                expanded = merchantDropdownExpanded,
                                onDismissRequest = { merchantDropdownExpanded = false }
                            ) {
                                filteredMerchants.forEach { m ->
                                    DropdownMenuItem(
                                        text = { Text(m) },
                                        onClick = {
                                            onActionChange(action.copy(value = m))
                                            merchantDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                TransactionField.NARRATION -> {
                    // Description/Narration input
                    TextField(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_field_description)) },
                        placeholder = { Text(stringResource(R.string.rules_description_value_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 3
                    )
                }

                TransactionField.BANK_NAME -> {
                    var bankDropdownExpanded by remember { mutableStateOf(false) }
                    val banks = remember(allAccounts) { allAccounts.map { it.bankName }.distinct().filter { it.isNotBlank() } }
                    val filteredBanks = remember(action.value, banks) {
                        val query = action.value.trim()
                        if (query.isEmpty()) banks
                        else banks.filter { it.contains(query, ignoreCase = true) }
                    }

                    ExposedDropdownMenuBox(
                        expanded = bankDropdownExpanded,
                        onExpandedChange = { bankDropdownExpanded = it }
                    ) {
                        TextField(
                            value = action.value,
                            onValueChange = {
                                onActionChange(action.copy(value = it))
                                bankDropdownExpanded = true
                            },
                            label = { Text(stringResource(R.string.rules_account_bank_label)) },
                            placeholder = { Text(stringResource(R.string.rules_value_placeholder_bank)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = bankDropdownExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                            singleLine = true
                        )
                        if (filteredBanks.isNotEmpty()) {
                            ExposedDropdownMenu(
                                expanded = bankDropdownExpanded,
                                onDismissRequest = { bankDropdownExpanded = false }
                            ) {
                                filteredBanks.take(15).forEach { b ->
                                    DropdownMenuItem(
                                        text = { Text(b) },
                                        onClick = {
                                            onActionChange(action.copy(value = b))
                                            bankDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                TransactionField.TAGS -> {
                    var tagDropdownExpanded by remember { mutableStateOf(false) }
                    val filteredTags = remember(action.value, allTags) {
                        val query = action.value.trim()
                        if (query.isEmpty()) allTags
                        else allTags.filter { it.contains(query, ignoreCase = true) }
                    }
                    val topTags = remember(allTags) { allTags.take(8) }

                    if (topTags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            topTags.forEach { tag ->
                                ElevatedAssistChip(
                                    onClick = { onActionChange(action.copy(value = tag)) },
                                    label = { Text(tag, style = MaterialTheme.typography.bodySmall) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(Spacing.xs))
                    }

                    ExposedDropdownMenuBox(
                        expanded = tagDropdownExpanded,
                        onExpandedChange = { tagDropdownExpanded = it }
                    ) {
                        TextField(
                            value = action.value,
                            onValueChange = {
                                onActionChange(action.copy(value = it))
                                tagDropdownExpanded = true
                            },
                            label = { Text(stringResource(R.string.rules_tag_name_label)) },
                            placeholder = { Text(stringResource(R.string.rules_tag_name_label)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = tagDropdownExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
                            singleLine = true
                        )
                        if (filteredTags.isNotEmpty()) {
                            ExposedDropdownMenu(
                                expanded = tagDropdownExpanded,
                                onDismissRequest = { tagDropdownExpanded = false }
                            ) {
                                filteredTags.take(15).forEach { tag ->
                                    DropdownMenuItem(
                                        text = { Text(tag) },
                                        onClick = {
                                            onActionChange(action.copy(value = tag))
                                            tagDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                TransactionField.ACCOUNT -> {
                    AccountDropdownPicker(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) },
                        allAccounts = allAccounts
                    )
                }

                TransactionField.LOCATION -> {
                    LocationInputSection(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) },
                        showRadius = false,
                        onGetCurrentLocation = onGetCurrentLocation
                    )
                }

                TransactionField.REFERENCE -> {
                    TextField(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_field_reference)) },
                        placeholder = { Text(stringResource(R.string.rules_value_placeholder_reference)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }

                TransactionField.IS_RECURRING,
                TransactionField.EXCLUDED_FROM_ANALYTICS -> {
                    BooleanFilterChips(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) }
                    )
                }

                TransactionField.CURRENCY -> {
                    CurrencyDropdownField(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) }
                    )
                }

                else -> {
                    // Generic text input for other fields
                    TextField(
                        value = action.value,
                        onValueChange = { onActionChange(action.copy(value = it)) },
                        label = { Text(stringResource(R.string.rules_value_label)) },
                        placeholder = { Text(stringResource(R.string.rules_value_placeholder_generic)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountDropdownPicker(
    value: String,
    onValueChange: (String) -> Unit,
    allAccounts: List<RulesViewModel.AccountInfo>
) {
    var accountDropdownExpanded by remember { mutableStateOf(false) }
    val selectedAccount = allAccounts.firstOrNull {
        "${it.bankName}||${it.accountLast4}" == value
    }
    val displayText = selectedAccount?.displayName
        ?: if (value.isNotBlank()) value else stringResource(R.string.rules_select_account)

    Column {
        ExposedDropdownMenuBox(
            expanded = accountDropdownExpanded,
            onExpandedChange = { accountDropdownExpanded = !accountDropdownExpanded }
        ) {
            TextField(
                value = displayText,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.rules_field_account)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = accountDropdownExpanded) },
                modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
            )
            ExposedDropdownMenu(
                expanded = accountDropdownExpanded,
                onDismissRequest = { accountDropdownExpanded = false }
            ) {
                allAccounts.forEach { account ->
                    val key = "${account.bankName}||${account.accountLast4}"
                    val accountTypeLabel = when {
                        account.isCreditCard -> stringResource(R.string.rules_account_type_credit)
                        account.accountType != null -> account.accountType
                        else -> ""
                    }
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                FinancialAccountIdentity(
                                    bankName = account.bankName,
                                    accountLast4 = account.accountLast4
                                )
                                if (accountTypeLabel.isNotBlank()) {
                                    AssistChip(
                                        onClick = {},
                                        label = { Text(accountTypeLabel, style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.height(24.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            onValueChange(key)
                            accountDropdownExpanded = false
                        }
                    )
                }
            }
        }

        if (allAccounts.isEmpty()) {
            Text(
                text = stringResource(R.string.rules_no_accounts),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs)
            )
        }
    }
}

@Composable
private fun BooleanFilterChips(
    value: String,
    onValueChange: (String) -> Unit
) {
    Text(
        text = stringResource(R.string.rules_select_boolean),
        style = MaterialTheme.typography.bodySmall
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        modifier = Modifier.fillMaxWidth()
    ) {
        listOf("true" to R.string.rules_yes, "false" to R.string.rules_no).forEach { (stored, labelRes) ->
            FilterChip(
                selected = value.equals(stored, ignoreCase = true),
                shapes = FilterChipDefaults.shapes(),
                colors = FilterChipDefaults.filterChipColors(),
                onClick = { onValueChange(stored) },
                label = {
                    Text(stringResource(labelRes), style = MaterialTheme.typography.bodySmall)
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CurrencyDropdownField(
    value: String,
    onValueChange: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val currencies = remember { CurrencyUtils.sortCurrencies(CurrencyUtils.getAllSupportedCurrencies()) }
    val filtered = remember(value, currencies) {
        val query = value.trim()
        if (query.isEmpty()) currencies
        else currencies.filter { it.contains(query, ignoreCase = true) }
    }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it }
    ) {
        TextField(
            value = value,
            onValueChange = {
                onValueChange(it.uppercase())
                expanded = true
            },
            label = { Text(stringResource(R.string.rules_field_currency)) },
            placeholder = { Text(stringResource(R.string.rules_value_placeholder_currency)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            singleLine = true
        )
        if (filtered.isNotEmpty()) {
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                filtered.take(20).forEach { code ->
                    DropdownMenuItem(
                        text = { Text(code) },
                        onClick = {
                            onValueChange(code)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LocationInputSection(
    value: String,
    onValueChange: (String) -> Unit,
    showRadius: Boolean,
    onGetCurrentLocation: (() -> Pair<Double, Double>?)?
) {
    val coordsPart = remember(value, showRadius) {
        if (!showRadius) value
        else when {
            value.contains('|') -> value.substringBefore('|')
            value.split(',').size == 3 -> value.substringBeforeLast(',')
            else -> value
        }
    }
    var selectedRadius by remember {
        mutableDoubleStateOf(
            LocationUtils.parseLocationCondition(value)?.third ?: LocationUtils.DEFAULT_RADIUS_METERS
        )
    }
    LaunchedEffect(value) {
        if (showRadius) {
            LocationUtils.parseLocationCondition(value)?.let { (_, _, radius) ->
                selectedRadius = radius
            }
        }
    }
    var locationUnavailable by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var showMapPicker by remember { mutableStateOf(false) }
    var showLocationPermissionRationaleDialog by remember { mutableStateOf(false) }
    val locationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasForegroundLocationPermission(context)) {
            val coords = onGetCurrentLocation?.invoke()
            if (coords != null) {
                locationUnavailable = false
                onValueChange(
                    if (showRadius) {
                        LocationUtils.formatLocationCondition(coords.first, coords.second, selectedRadius)
                    } else {
                        LocationUtils.formatCoordinates(coords.first, coords.second)
                    }
                )
            } else {
                locationUnavailable = true
            }
        } else {
            showLocationPermissionRationaleDialog = true
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        TextField(
            value = coordsPart,
            onValueChange = { input ->
                locationUnavailable = false
                if (input.isBlank()) {
                    onValueChange("")
                } else if (showRadius) {
                    val rawCoords = input.substringBefore('|')
                    onValueChange("$rawCoords|${selectedRadius.toInt()}")
                } else {
                    onValueChange(input)
                }
            },
            label = { Text(stringResource(R.string.rules_location_coords_placeholder)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            if (onGetCurrentLocation != null) {
                OutlinedButton(
                    onClick = {
                        if (hasForegroundLocationPermission(context)) {
                            val coords = onGetCurrentLocation()
                            if (coords != null) {
                                locationUnavailable = false
                                onValueChange(
                                    if (showRadius) {
                                        LocationUtils.formatLocationCondition(coords.first, coords.second, selectedRadius)
                                    } else {
                                        LocationUtils.formatCoordinates(coords.first, coords.second)
                                    }
                                )
                            } else {
                                locationUnavailable = true
                            }
                        } else if (shouldShowForegroundLocationRationale(context.findFragmentActivity())) {
                            showLocationPermissionRationaleDialog = true
                        } else {
                            locationPermissionLauncher.launch(FOREGROUND_LOCATION_PERMISSIONS)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.MyLocation,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.rules_location_use_current))
                }
            }

            OutlinedButton(
                onClick = { showMapPicker = true },
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) {
                Icon(
                    Icons.Default.Map,
                    contentDescription = null,
                    modifier = Modifier.size(Dimensions.Icon.small)
                )
                Spacer(modifier = Modifier.width(Spacing.xs))
                Text(stringResource(R.string.txn_detail_location_pick_on_map))
            }
        }

        if (showMapPicker) {
            val parsedCoords = LocationUtils.parseCoordinates(value)
            com.pennywiseai.tracker.ui.components.MapPickerBottomSheet(
                initialLatitude = parsedCoords?.first,
                initialLongitude = parsedCoords?.second,
                onLocationPicked = { lat, lng ->
                    locationUnavailable = false
                    onValueChange(
                        if (showRadius) {
                            LocationUtils.formatLocationCondition(lat, lng, selectedRadius)
                        } else {
                            LocationUtils.formatCoordinates(lat, lng)
                        }
                    )
                },
                onDismiss = { showMapPicker = false }
            )
        }

        if (showLocationPermissionRationaleDialog) {
            LocationPermissionRationaleDialog(
                onDismiss = { showLocationPermissionRationaleDialog = false }
            )
        }

        if (locationUnavailable) {
            Text(
                text = stringResource(R.string.rules_location_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (showRadius) {
            Text(
                text = stringResource(R.string.rules_location_radius_label),
                style = MaterialTheme.typography.bodySmall
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.fillMaxWidth()
            ) {
                RULE_RADIUS_OPTIONS.forEach { (radius, labelRes) ->
                    FilterChip(
                        selected = kotlin.math.abs(selectedRadius - radius) < 1.0,
                        shapes = FilterChipDefaults.shapes(),
                        colors = FilterChipDefaults.filterChipColors(),
                        onClick = {
                            selectedRadius = radius
                            if (coordsPart.isNotBlank()) {
                                onValueChange("${coordsPart.trim()}|${radius.toInt()}")
                            }
                        },
                        label = {
                            Text(stringResource(labelRes), style = MaterialTheme.typography.bodySmall)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Joins condition phrases the way [com.pennywiseai.tracker.domain.service.RuleEngine] evaluates
 * them: left to right, no precedence. When the connector changes, what came before is
 * bracketed, so "A OR B AND C" reads "(A OR B) AND C".
 */
internal fun joinPreviewConditions(
    texts: List<String>,
    operators: List<LogicalOperator>,
    andFormat: String,
    orFormat: String
): String {
    var result = texts.first()
    for (i in 1 until texts.size) {
        if (i >= 2 && operators[i] != operators[i - 1]) result = "($result)"
        result = (if (operators[i] == LogicalOperator.OR) orFormat else andFormat).format(result, texts[i])
    }
    return result
}
