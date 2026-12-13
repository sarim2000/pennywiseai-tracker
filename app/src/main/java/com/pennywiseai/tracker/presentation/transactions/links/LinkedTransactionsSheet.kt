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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.LinkedItem
import com.pennywiseai.tracker.ui.components.BrandIcon
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkedTransactionsSheet(
    transaction: TransactionEntity,
    linkedItems: List<LinkedItem>,
    onDismiss: () -> Unit,
    onLinkAnother: () -> Unit,
    onUnlink: (Long) -> Unit,
    onNavigateToTransaction: (Long) -> Unit,
    isPrivacyLocked: Boolean = false,
    onUnlockIncome: (() -> Unit)? = null
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var itemToUnlink by remember { mutableStateOf<LinkedItem?>(null) }

    val isExpense = transaction.transactionType == TransactionType.EXPENSE ||
        transaction.transactionType == TransactionType.CREDIT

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
            // Header Title
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(
                        if (isExpense) R.string.txn_link_sheet_title_refunds
                        else R.string.txn_link_sheet_title_expenses
                    ),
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

            if (linkedItems.isEmpty()) {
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
                    items(linkedItems, key = { it.linkId }) { item ->
                        LinkedTransactionRow(
                            item = item,
                            currentCurrency = transaction.currency,
                            onUnlinkClick = { itemToUnlink = item },
                            onClick = { onNavigateToTransaction(item.linkedTransaction.id) },
                            isPrivacyLocked = isPrivacyLocked,
                            onUnlockIncome = onUnlockIncome
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(Spacing.lg))

            // Action Buttons: [ Link another ] and [ Done ]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onLinkAnother,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.txn_link_action_link_another))
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.txn_link_action_done))
                }
            }
        }
    }

    itemToUnlink?.let { item ->
        AlertDialog(
            onDismissRequest = { itemToUnlink = null },
            title = { Text(stringResource(R.string.txn_link_confirm_unlink_title)) },
            text = { Text(stringResource(R.string.txn_link_confirm_unlink_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUnlink(item.linkId)
                        itemToUnlink = null
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.txn_link_action_unlink))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { itemToUnlink = null },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.txn_detail_action_cancel))
                }
            }
        )
    }
}

@Composable
private fun LinkedTransactionRow(
    item: LinkedItem,
    currentCurrency: String,
    onUnlinkClick: () -> Unit,
    onClick: () -> Unit,
    isPrivacyLocked: Boolean = false,
    onUnlockIncome: (() -> Unit)? = null
) {
    val tx = item.linkedTransaction
    val dateText = tx.dateTime.format(AppDates.dayMonthTimeFormatter())
    val isSensitive = tx.transactionType == TransactionType.INCOME ||
        tx.transactionType == TransactionType.INVESTMENT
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
        // Unlink button with link-off / clip icon
        IconButton(
            onClick = onUnlinkClick,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Default.LinkOff,
                contentDescription = stringResource(R.string.txn_link_action_unlink),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(Spacing.xs))

        // Brand Icon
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
                merchantName = tx.merchantName,
                category = tx.category,
                size = Dimensions.Icon.list,
                showBackground = true
            )
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        // Merchant and Date/Account info
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isMasked) AmountPrivacy.MASK else tx.merchantName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val details = buildList {
                add(dateText)
                if (!isMasked) {
                    tx.accountNumber?.takeLast(4)?.let { add("••$it") }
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

        // Actual Transaction Amount & Linked Subtitle
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isMasked) AmountPrivacy.MASK else CurrencyFormatter.formatCurrency(tx.amount, tx.currency),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            val isPartial = item.linkAmount.compareTo(tx.amount) != 0 || !currentCurrency.equals(tx.currency, ignoreCase = true)
            if (isPartial) {
                Text(
                    text = if (isMasked) "${AmountPrivacy.MASK} linked" else "${CurrencyFormatter.formatCurrency(item.linkAmount, currentCurrency)} linked",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
