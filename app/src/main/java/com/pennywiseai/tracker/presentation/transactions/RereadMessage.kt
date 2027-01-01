package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.formatAmount
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.domain.usecase.LearnCategoryUseCase
import com.pennywiseai.tracker.ui.theme.Spacing
import java.time.ZoneId

enum class RereadField { MERCHANT, AMOUNT, TYPE }

/** What a row's own message says now: [fresh] as it would be saved today (null: not a transaction), and where it differs. */
data class Reread(val fresh: TransactionEntity?, val changes: Set<RereadField>)

/** The row still has its bank message, from a sender the app reads. */
internal fun TransactionEntity.canReread(): Boolean =
    !smsBody.isNullOrBlank() && smsSender?.let { BankParserFactory.getParsers(it).isNotEmpty() } == true

/** Reads the row's message with today's parsers; null when it isn't read as a transaction. */
internal fun TransactionEntity.readAgain(): TransactionEntity? {
    val body = smsBody ?: return null
    val sender = smsSender ?: return null
    val timestamp = dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val parsed = BankParserFactory.getParsers(sender).firstNotNullOfOrNull { it.parse(body, sender, timestamp) }
        ?.takeUnless { it.type == com.pennywiseai.parser.core.TransactionType.BALANCE_UPDATE } ?: return null
    // The row's own account: it may be one the user merged or picked, and rules can ask for it.
    return parsed.toEntity().copy(bankName = bankName, accountNumber = accountNumber)
}

internal fun TransactionEntity.changesIn(fresh: TransactionEntity): Set<RereadField> = setOfNotNull(
    RereadField.MERCHANT.takeIf { fresh.merchantName != merchantName },
    RereadField.AMOUNT.takeIf { fresh.amount.compareTo(amount) != 0 || fresh.currency != currency },
    // A transfer is more than its type (two accounts, maybe a pair): that stays with Edit.
    RereadField.TYPE.takeIf {
        fresh.transactionType != transactionType &&
            TransactionType.TRANSFER !in setOf(fresh.transactionType, transactionType)
    },
)

/** An income category isn't in the list a spend picks from (or the other way), so it goes with the type. */
internal fun TransactionEntity.categoryGoesWith(type: TransactionType): Boolean =
    transactionType !in LearnCategoryUseCase.sameKind(type)

@Composable
internal fun RereadDialog(
    transaction: TransactionEntity,
    reread: Reread,
    onApply: (Set<RereadField>) -> Unit,
    onReport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fresh = reread.fresh
    if (fresh == null || reread.changes.isEmpty()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.reread_same_title)) },
            text = { Text(stringResource(if (fresh == null) R.string.reread_unreadable else R.string.reread_same)) },
            confirmButton = {
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.reread_ok)) }
            },
            dismissButton = {
                TextButton(onClick = onReport, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.txn_detail_report_mistake)) }
            },
        )
        return
    }
    var picked by remember(reread) { mutableStateOf(reread.changes) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reread_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.reread_body))
                reread.changes.forEach { field ->
                    val (label, before, after) = when (field) {
                        RereadField.MERCHANT -> Triple(R.string.reread_merchant, transaction.merchantName, fresh.merchantName)
                        RereadField.AMOUNT -> Triple(R.string.reread_amount, transaction.formatAmount(), fresh.formatAmount())
                        RereadField.TYPE -> {
                            val withCategory = transaction.categoryGoesWith(fresh.transactionType)
                            val (was, now) = listOf(transaction, fresh).map {
                                val type = stringResource(transactionTypeLabel(it.transactionType))
                                if (withCategory) "$type · ${it.category}" else type
                            }
                            Triple(if (withCategory) R.string.reread_type_category else R.string.reread_type, was, now)
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(field in picked, role = Role.Checkbox) { picked = if (it) picked + field else picked - field },
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = field in picked, onCheckedChange = null)
                        Column {
                            Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                            Text(
                                before,
                                style = MaterialTheme.typography.bodyMedium,
                                textDecoration = TextDecoration.LineThrough
                            )
                            Text(
                                after,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(picked) }, enabled = picked.isNotEmpty(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.reread_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.txn_detail_action_cancel)) }
        },
    )
}
