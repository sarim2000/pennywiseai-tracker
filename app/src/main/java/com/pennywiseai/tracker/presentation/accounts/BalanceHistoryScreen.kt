package com.pennywiseai.tracker.presentation.accounts

import android.content.ClipData
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.ui.components.CustomTitleTopAppBar
import com.pennywiseai.tracker.ui.components.PennyWiseEmptyState
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.orSupporting
import com.pennywiseai.tracker.ui.components.rememberAmountEntry
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BalanceHistoryScreen(
    onNavigateBack: () -> Unit,
    viewModel: BalanceHistoryViewModel = hiltViewModel()
) {
    val loadedHistory by viewModel.history.collectAsStateWithLifecycle()
    val balanceHistory = loadedHistory.orEmpty()
    val bankName = viewModel.bankName
    val accountLast4 = viewModel.accountLast4
    var editingId by remember { mutableStateOf<Long?>(null) }
    var editingValue by remember { mutableStateOf("") }
    var showDeleteConfirmation by remember { mutableStateOf<Long?>(null) }
    var expandedSources by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val clipboard = LocalClipboard.current

    val scrollBehaviorSmall = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollBehaviorLarge = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehaviorLarge.nestedScrollConnection),
        containerColor = Color.Transparent,
        topBar = {
            CustomTitleTopAppBar(
                scrollBehaviorSmall = scrollBehaviorSmall,
                scrollBehaviorLarge = scrollBehaviorLarge,
                title = stringResource(R.string.balance_history_title),
                hasBackButton = true,
                navigationContent = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accounts_back))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = Dimensions.Padding.content)
        ) {
            Text(
                text = AccountBalanceEntity.accountLabel(bankName, accountLast4),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(Spacing.md))

            if (loadedHistory == null) {
                // Nothing until the first read: the empty state would flash on every open.
            } else if (balanceHistory.isEmpty()) {
                PennyWiseEmptyState(
                    icon = Icons.Default.History,
                    headline = stringResource(R.string.balance_history_empty_title),
                    description = stringResource(R.string.balance_history_empty_description),
                    modifier = Modifier.weight(1f)
                )
            } else {
                // Balance History List
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    items(balanceHistory, key = { it.id }) { balance ->
                        val isLatest = balance == balanceHistory.first()
                        val isOnlyRecord = balanceHistory.size == 1
                        val isExpanded = expandedSources.contains(balance.id)
                        // Resolve the row's currency the same way the rest of the
                        // account UI does: a MANUAL account keeps its stored currency
                        // (e.g. MXN); SMS-tracked rows fall back to the bank base. (#631)
                        val rowCurrency = CurrencyFormatter.resolveAccountCurrency(
                            sourceType = balance.sourceType,
                            storedCurrency = balance.currency,
                            bankName = bankName,
                            currencyChosen = balance.currencyChosen
                        )

                        BalanceHistoryItem(
                            balance = balance,
                            isLatest = isLatest,
                            isOnlyRecord = isOnlyRecord,
                            isExpanded = isExpanded,
                            editingId = editingId,
                            editingValue = editingValue,
                            accountPrimaryCurrency = rowCurrency,
                            onEditClick = {
                                editingId = balance.id
                                editingValue = balance.balance.toPlainString()
                            },
                            onDeleteClick = {
                                showDeleteConfirmation = balance.id
                            },
                            onEditValueChange = { value ->
                                if (value.isEmpty() || value.matches(Regex("^\\d*\\.?\\d*$"))) {
                                    editingValue = value
                                }
                            },
                            onSaveEdit = {
                                editingValue.toBigDecimalOrNull()?.let { newBalance ->
                                    viewModel.updateBalance(balance.id, newBalance)
                                    editingId = null
                                    editingValue = ""
                                }
                            },
                            onCancelEdit = {
                                editingId = null
                                editingValue = ""
                            },
                            onToggleExpand = {
                                expandedSources = if (isExpanded) {
                                    expandedSources - balance.id
                                } else {
                                    expandedSources + balance.id
                                }
                            },
                            clipboard = clipboard,
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }

            // Info text
            Text(
                text = pluralStringResource(R.plurals.balance_history_record_count, balanceHistory.size, balanceHistory.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.sm)
            )
        }
    }

    // Delete confirmation dialog
    showDeleteConfirmation?.let { balanceId ->
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = null },
            title = { Text(stringResource(R.string.balance_history_delete_title)) },
            text = { Text(stringResource(R.string.balance_history_delete_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteBalance(balanceId)
                        showDeleteConfirmation = null
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.accounts_action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.accounts_action_cancel))
                }
            }
        )
    }
}

@Composable
private fun BalanceHistoryItem(
    balance: AccountBalanceEntity,
    isLatest: Boolean,
    isOnlyRecord: Boolean,
    isExpanded: Boolean,
    editingId: Long?,
    editingValue: String,
    accountPrimaryCurrency: String,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onEditValueChange: (String) -> Unit,
    onSaveEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onToggleExpand: () -> Unit,
    clipboard: Clipboard,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    PennyWiseCardV2(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        colors = CardDefaults.cardColors(
            containerColor = if (isLatest) {
                MaterialTheme.colorScheme.surfaceContainerHighest
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // Header with date and badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    // Date with icon
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Schedule,
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.Icon.small),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = balance.timestamp.format(
                                AppDates.dateTimeFormatter()
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Badges row
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.Center
                    ) {
                        // Current badge
                        if (isLatest) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = stringResource(R.string.balance_history_current_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                                )
                            }
                        }

                        // Source type badge
                        val sourceInfo: Triple<androidx.compose.ui.graphics.vector.ImageVector?, String, androidx.compose.ui.graphics.Color> = when (balance.sourceType) {
                            "TRANSACTION" -> Triple(Icons.Default.SwapHoriz, stringResource(R.string.balance_history_source_transaction), MaterialTheme.colorScheme.tertiary)
                            "SMS_BALANCE" -> Triple(Icons.AutoMirrored.Filled.Message, stringResource(R.string.balance_history_source_sms), MaterialTheme.colorScheme.secondary)
                            AccountBalanceEntity.SOURCE_EMAIL -> Triple(Icons.AutoMirrored.Filled.Message, stringResource(R.string.balance_history_source_email), MaterialTheme.colorScheme.secondary)
                            "CARD_LINK" -> Triple(Icons.Default.CreditCard, stringResource(R.string.balance_history_source_card_link), MaterialTheme.colorScheme.primary)
                            "MANUAL" -> Triple(Icons.Default.Edit, stringResource(R.string.balance_history_source_manual), MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> if (balance.transactionId != null)
                                Triple(Icons.Default.SwapHoriz, stringResource(R.string.balance_history_source_transaction), MaterialTheme.colorScheme.tertiary)
                            else
                                Triple(null, "", MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val (sourceIcon, sourceText, sourceTint) = sourceInfo
                        // Secondary/tertiary are fills, not ink: check the label against
                        // the tinted chip as it composites over each neutral surface.
                        val sourceColor = sourceTint.readableOn(
                            MaterialTheme.colorScheme.neutralSurfaces.map { sourceTint.copy(alpha = 0.12f).compositeOver(it) }
                        )

                        if (sourceText.isNotEmpty()) {
                            Surface(
                                color = sourceTint.copy(alpha = 0.12f),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    sourceIcon?.let {
                                        Icon(
                                            imageVector = it,
                                            contentDescription = null,
                                            modifier = Modifier.size(Dimensions.Icon.small),
                                            tint = sourceColor
                                        )
                                    }
                                    Text(
                                        text = sourceText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = sourceColor
                                    )
                                }
                            }
                        }
                    }
                }

                // Action buttons
                if (editingId != balance.id && !isOnlyRecord) {
                    Row {
                        IconButton(onClick = onEditClick, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = stringResource(R.string.balance_history_edit_balance),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                        }
                        IconButton(onClick = onDeleteClick, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = stringResource(R.string.balance_history_delete_balance),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(Dimensions.Icon.medium)
                            )
                        }
                    }
                }
            }

            // Divider
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                thickness = 0.5.dp
            )

            // Balance display or edit field
            if (editingId == balance.id) {
                // Edit mode
                Column(
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    val entry = rememberAmountEntry(editingValue, onEditValueChange, accountPrimaryCurrency)
                    val sum = entry.sumHint
                    TextField(
                        state = entry.state,
                        inputTransformation = entry.inputTransformation,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal
                        ),
                        isError = sum?.isError == true,
                        supportingText = sum.orSupporting(),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth().then(entry.modifier),
                        label = { Text(stringResource(R.string.balance_history_new_balance)) },
                        leadingIcon = {
                            Text(
                                text = CurrencyFormatter.getCurrencySymbol(accountPrimaryCurrency),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        shape = MaterialTheme.shapes.large,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent
                        )
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Button(
                            onClick = withCommittedText(onSaveEdit),
                            enabled = editingValue.toBigDecimalOrNull() != null,
                            modifier = Modifier.weight(1f),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.accounts_action_save))
                        }
                        OutlinedButton(
                            onClick = onCancelEdit,
                            modifier = Modifier.weight(1f),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(Dimensions.Icon.small))
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.accounts_action_cancel))
                        }
                    }
                }
            } else {
                // Display mode - Balance
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.balance_history_balance_label),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = CurrencyFormatter.formatCurrency(balance.balance, accountPrimaryCurrency),
                        style = MaterialTheme.typography.titleLarge.money(),
                        fontWeight = FontWeight.Bold,
                        color = if (isLatest) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }

            // SMS Source (if available)
            balance.smsSource?.let { smsSource ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { onToggleExpand() },
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.sm)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Message,
                                        contentDescription = null,
                                        modifier = Modifier.size(Dimensions.Icon.small),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = stringResource(R.string.balance_history_sms_source),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (!isExpanded) {
                                        Text(
                                            text = pluralStringResource(R.plurals.balance_history_sms_chars, smsSource.length, smsSource.length),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(Spacing.xs))

                                Text(
                                    text = CurrencyFormatter.maskAmountsIn(smsSource).let { sms ->
                                        if (isExpanded) sms else stringResource(R.string.balance_history_sms_truncated, sms.take(80))
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isExpanded) {
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("SMS", smsSource)))
                                            }
                                        },
                                        shapes = IconButtonDefaults.shapes()
                                    ) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = stringResource(R.string.balance_history_copy_sms),
                                            modifier = Modifier.size(Dimensions.Icon.small),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Icon(
                                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (isExpanded) stringResource(R.string.balance_history_collapse_sms) else stringResource(R.string.balance_history_expand_sms),
                                    modifier = Modifier.size(Dimensions.Icon.medium),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
