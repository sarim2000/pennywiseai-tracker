package com.pennywiseai.tracker.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pennywiseai.tracker.email.conflict.ConflictSideSnapshot
import com.pennywiseai.tracker.email.conflict.PendingTransactionConflict
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val CONFLICT_TIME_FORMAT = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a")

/**
 * Mandatory blocking dialog shown whenever unresolved SMS <-> Email conflicts exist.
 * Users cannot dismiss this dialog via Back or outside tap until they pick
 * either Duplicate or Different.
 */
@Composable
fun EmailConflictDialog(
    conflict: PendingTransactionConflict,
    totalPendingCount: Int,
    isResolving: Boolean,
    onMarkDuplicate: () -> Unit,
    onMarkDifferent: () -> Unit
) {
    val smsSide = remember(conflict.id) {
        if (conflict.existingSnapshot.channelLabel == "SMS") conflict.existingSnapshot else conflict.incomingSnapshot
    }
    val emailSide = remember(conflict.id) {
        if (conflict.existingSnapshot.channelLabel == "Email") conflict.existingSnapshot else conflict.incomingSnapshot
    }

    Dialog(
        onDismissRequest = { /* Mandatory confirmation: cannot dismiss without choosing. */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.md),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Possible Duplicate Transaction",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = Spacing.sm)
                    )
                    if (totalPendingCount > 1) {
                        Text(
                            text = "1 of $totalPendingCount",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            softWrap = false,
                            maxLines = 1
                        )
                    }
                }

                Text(
                    text = "An SMS and an Email look similar, so ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} paused to avoid merging wrong data. Choose whether they represent the same transaction or two separate ones.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Why flagged: ${conflict.conflictReason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.Medium
                )

                ConflictSideCard(
                    title = "SMS (Primary Values)",
                    snapshot = smsSide
                )

                ConflictSideCard(
                    title = "Email (Extra Values)",
                    snapshot = emailSide
                )

                Text(
                    text = "If marked as duplicate, SMS values stay primary and missing or differing Email values are added cleanly to fields or Description.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Button(
                        onClick = onMarkDuplicate,
                        enabled = !isResolving,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Same Transaction (Merge Duplicate)")
                    }
                    OutlinedButton(
                        onClick = onMarkDifferent,
                        enabled = !isResolving,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Different Transactions (Keep Both)")
                    }
                }
            }
        }
    }
}

@Composable
private fun ConflictSideCard(
    title: String,
    snapshot: ConflictSideSnapshot
) {
    val formattedAmount = remember(snapshot.amount, snapshot.currency) {
        CurrencyFormatter.formatCurrency(
            amount = BigDecimal(snapshot.amount),
            currencyCode = snapshot.currency
        )
    }
    val formattedTime = remember(snapshot.dateTimeMillis) {
        Instant.ofEpochMilli(snapshot.dateTimeMillis)
            .atZone(ZoneId.systemDefault())
            .format(CONFLICT_TIME_FORMAT)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "$formattedAmount • ${snapshot.transactionType}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Merchant: ${snapshot.merchant}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "Time: $formattedTime",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            snapshot.accountLast4?.takeIf { it.isNotBlank() }?.let { acct ->
                Text(
                    text = "Account / Card: **$acct (${snapshot.bankName.orEmpty().ifBlank { "Bank" }})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            snapshot.reference?.takeIf { it.isNotBlank() }?.let { ref ->
                Text(
                    text = "Reference: $ref",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (snapshot.rawSnippet.isNotBlank()) {
                Text(
                    text = snapshot.rawSnippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
