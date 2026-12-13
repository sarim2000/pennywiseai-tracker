package com.pennywiseai.tracker.ui.components.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.income_dark
import com.pennywiseai.tracker.ui.theme.income_light
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal

@Composable
fun LinkedTransactionSummaryCard(
    transaction: TransactionEntity,
    summary: LinkedTransactionSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isMasked: Boolean = false
) {
    if (summary.linkCount == 0) return

    val isExpense = transaction.transactionType == TransactionType.EXPENSE ||
        transaction.transactionType == TransactionType.CREDIT

    val isEarnings = isExpense && summary.isReimbursementEarnings(transaction.amount)

    PennyWiseCardV2(
        onClick = onClick,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.Padding.cardCompact),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // Circular leading icon
            val iconBg = if (isEarnings) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            }
            val iconTint = if (isEarnings) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            }

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(iconBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isEarnings) Icons.Default.Savings else Icons.Default.Autorenew,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp)
                )
            }

            // Title and amount computation
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val title = when {
                    isEarnings -> stringResource(R.string.txn_link_reimbursement_earnings)
                    isExpense -> pluralStringResource(
                        R.plurals.txn_link_refund_count,
                        summary.linkCount,
                        summary.linkCount
                    )
                    else -> pluralStringResource(
                        R.plurals.txn_link_expense_count,
                        summary.linkCount,
                        summary.linkCount
                    )
                }

                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                val originalFormatted = CurrencyFormatter.formatCurrency(transaction.amount.abs(), transaction.currency)
                val subtitle = when {
                    isMasked -> AmountPrivacy.MASK
                    isEarnings -> {
                        val offsetFormatted = CurrencyFormatter.formatCurrency(
                            summary.totalExpenseOffset.abs(),
                            transaction.currency
                        )
                        val earningsFormatted = CurrencyFormatter.formatCurrency(
                            summary.reimbursementEarnings(transaction.amount).abs(),
                            transaction.currency
                        )
                        "-$originalFormatted (+$offsetFormatted) \u2192 +$earningsFormatted"
                    }
                    isExpense -> {
                        val offsetFormatted = CurrencyFormatter.formatCurrency(
                            summary.totalExpenseOffset.abs(),
                            transaction.currency
                        )
                        val net = summary.netExpense(transaction.amount)
                        val netFormatted = CurrencyFormatter.formatCurrency(
                            net.abs(),
                            transaction.currency
                        )
                        if (net > BigDecimal.ZERO) {
                            "-$originalFormatted (+$offsetFormatted) \u2192 -$netFormatted"
                        } else {
                            "-$originalFormatted (+$offsetFormatted) \u2192 $netFormatted"
                        }
                    }
                    else -> {
                        val spentFormatted = CurrencyFormatter.formatCurrency(
                            summary.totalIncomeOffset.abs(),
                            transaction.currency
                        )
                        val remainingFormatted = CurrencyFormatter.formatCurrency(
                            summary.netIncome(transaction.amount).abs(),
                            transaction.currency
                        )
                        "+$originalFormatted (-$spentFormatted) \u2192 +$remainingFormatted"
                    }
                }

                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isEarnings) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
