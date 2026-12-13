package com.pennywiseai.tracker.presentation.transactions.links

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionLinkPickerSheet(
    currentTransaction: TransactionEntity,
    candidates: List<TransactionEntity>,
    showPastTransactions: Boolean,
    onToggleShowPast: () -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectCandidate: suspend (TransactionEntity) -> Pair<BigDecimal, BigDecimal>,
    onConfirmLink: (candidate: TransactionEntity, expenseAmount: BigDecimal, incomeAmount: BigDecimal) -> Unit,
    onDismiss: () -> Unit,
    isPrivacyLocked: Boolean = false,
    onUnlockIncome: (() -> Unit)? = null
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    var selectedCandidate by remember { mutableStateOf<TransactionEntity?>(null) }
    var suggestedExpenseAmount by remember { mutableStateOf<BigDecimal?>(null) }
    var suggestedIncomeAmount by remember { mutableStateOf<BigDecimal?>(null) }

    val isExpense = currentTransaction.transactionType == TransactionType.EXPENSE ||
        currentTransaction.transactionType == TransactionType.CREDIT

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.txn_link_picker_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (isPrivacyLocked && onUnlockIncome != null) {
                    com.pennywiseai.tracker.ui.components.PrivacyLockIconButton(
                        isLocked = true,
                        onLock = { AmountPrivacy.incomeUnlocked = false },
                        onUnlock = onUnlockIncome
                    )
                }
            }

            // Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.txn_link_picker_search_hint)) },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = null)
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.medium
            )

            Spacer(modifier = Modifier.height(Spacing.xs))

            // Future vs Past Transactions Filter Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = showPastTransactions,
                    onClick = onToggleShowPast,
                    label = {
                        Text(
                            text = if (showPastTransactions) {
                                stringResource(R.string.txn_link_picker_show_past)
                            } else {
                                stringResource(R.string.txn_link_picker_future_only)
                            }
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }

            Spacer(modifier = Modifier.height(Spacing.sm))

            if (candidates.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.xxl),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.txn_link_picker_no_candidates),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                ) {
                    items(candidates, key = { it.id }) { candidate ->
                        CandidateRow(
                            candidate = candidate,
                            isPrivacyLocked = isPrivacyLocked,
                            onUnlockIncome = onUnlockIncome,
                            onClick = {
                                coroutineScope.launch {
                                    val (sugExp, sugInc) = onSelectCandidate(candidate)
                                    suggestedExpenseAmount = sugExp
                                    suggestedIncomeAmount = sugInc
                                    selectedCandidate = candidate
                                }
                            }
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        }
    }

    selectedCandidate?.let { candidate ->
        LinkAmountDialog(
            currentTransaction = currentTransaction,
            candidate = candidate,
            suggestedExpenseAmount = suggestedExpenseAmount,
            suggestedIncomeAmount = suggestedIncomeAmount,
            onDismiss = {
                selectedCandidate = null
                suggestedExpenseAmount = null
                suggestedIncomeAmount = null
            },
            onConfirm = { expAmt, incAmt ->
                onConfirmLink(candidate, expAmt, incAmt)
                selectedCandidate = null
                suggestedExpenseAmount = null
                suggestedIncomeAmount = null
                onDismiss()
            }
        )
    }
}

@Composable
private fun CandidateRow(
    candidate: TransactionEntity,
    isPrivacyLocked: Boolean = false,
    onUnlockIncome: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val dateText = candidate.dateTime.format(AppDates.dayMonthTimeFormatter())
    val isSensitive = candidate.transactionType == TransactionType.INCOME ||
        candidate.transactionType == TransactionType.INVESTMENT
    val isMasked = isPrivacyLocked && isSensitive

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                if (isMasked && onUnlockIncome != null) {
                    onUnlockIncome()
                } else {
                    onClick()
                }
            }
            .padding(vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isMasked) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(Dimensions.Icon.list)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = stringResource(R.string.income_privacy_prompt_title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        } else {
            BrandIcon(
                merchantName = candidate.merchantName,
                category = candidate.category,
                size = Dimensions.Icon.list,
                showBackground = true
            )
        }

        Spacer(modifier = Modifier.width(Spacing.md))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isMasked) AmountPrivacy.MASK else candidate.merchantName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val details = buildList {
                add(dateText)
                if (!isMasked) {
                    candidate.accountNumber?.takeLast(4)?.let { add("••$it") }
                } else {
                    add(AmountPrivacy.MASK)
                }
            }.joinToString(" · ")

            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        Text(
            text = if (isMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(candidate.amount, candidate.currency),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun LinkAmountDialog(
    currentTransaction: TransactionEntity,
    candidate: TransactionEntity,
    suggestedExpenseAmount: BigDecimal?,
    suggestedIncomeAmount: BigDecimal?,
    onDismiss: () -> Unit,
    onConfirm: (expenseAmount: BigDecimal, incomeAmount: BigDecimal) -> Unit
) {
    val isCurrentExpense = currentTransaction.transactionType == TransactionType.EXPENSE ||
        currentTransaction.transactionType == TransactionType.CREDIT

    val expenseTx = if (isCurrentExpense) currentTransaction else candidate
    val incomeTx = if (isCurrentExpense) candidate else currentTransaction

    val sameCurrency = expenseTx.currency.equals(incomeTx.currency, ignoreCase = true)

    val maxExpense = suggestedExpenseAmount ?: (if (sameCurrency) expenseTx.amount.min(incomeTx.amount) else expenseTx.amount)
    val maxIncome = suggestedIncomeAmount ?: incomeTx.amount

    val defaultExpense = maxExpense.stripTrailingZeros().toPlainString()
    val defaultIncome = maxIncome.stripTrailingZeros().toPlainString()

    var expenseAmountInput by remember { mutableStateOf(defaultExpense) }
    var incomeAmountInput by remember {
        mutableStateOf(defaultIncome)
    }

    val expVal = expenseAmountInput.toBigDecimalOrNull()
    val incVal = incomeAmountInput.toBigDecimalOrNull()

    val isExpError = expVal == null || expVal <= BigDecimal.ZERO || expVal > maxExpense
    val isIncError = !sameCurrency && (incVal == null || incVal <= BigDecimal.ZERO || incVal > maxIncome)
    val isConfirmEnabled = !isExpError && !isIncError

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.txn_link_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                if (sameCurrency) {
                    OutlinedTextField(
                        value = expenseAmountInput,
                        onValueChange = { expenseAmountInput = it },
                        label = { Text("${stringResource(R.string.txn_link_dialog_title)} (${expenseTx.currency})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        isError = isExpError,
                        supportingText = if (isExpError) {
                            {
                                Text(
                                    text = stringResource(
                                        R.string.txn_link_amount_max_error,
                                        CurrencyFormatter.formatCurrency(maxExpense, expenseTx.currency)
                                    ),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    // Cross-currency inputs
                    OutlinedTextField(
                        value = expenseAmountInput,
                        onValueChange = { expenseAmountInput = it },
                        label = { Text("${stringResource(R.string.txn_link_field_expense_amount)} (${expenseTx.currency})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        isError = isExpError,
                        supportingText = if (isExpError) {
                            {
                                Text(
                                    text = stringResource(
                                        R.string.txn_link_amount_max_error,
                                        CurrencyFormatter.formatCurrency(maxExpense, expenseTx.currency)
                                    ),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = incomeAmountInput,
                        onValueChange = { incomeAmountInput = it },
                        label = { Text("${stringResource(R.string.txn_link_field_income_amount)} (${incomeTx.currency})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        isError = isIncError,
                        supportingText = if (isIncError) {
                            {
                                Text(
                                    text = stringResource(
                                        R.string.txn_link_amount_max_error,
                                        CurrencyFormatter.formatCurrency(maxIncome, incomeTx.currency)
                                    ),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (expVal != null) {
                        val finalInc = if (sameCurrency) expVal else (incVal ?: incomeTx.amount)
                        onConfirm(expVal, finalInc)
                    }
                },
                enabled = isConfirmEnabled,
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.txn_link_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.txn_detail_action_cancel))
            }
        }
    )
}
