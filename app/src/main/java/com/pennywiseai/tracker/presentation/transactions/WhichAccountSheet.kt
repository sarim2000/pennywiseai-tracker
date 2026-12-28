package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.theme.*

private val TransactionDetailViewModel.AccountInfo.key get() = "${bankName}_$accountLast4"

/** "Which account was this?" (#801), for a payment whose message named no account. */
@Composable
internal fun WhichAccountSheet(
    question: TransactionDetailViewModel.AccountQuestion,
    onDismiss: () -> Unit,
    onSave: (account: TransactionDetailViewModel.AccountInfo, remember: Boolean) -> Unit,
) {
    // Saved as the account's key, so a rotation keeps the choice.
    var pickedKey by rememberSaveable { mutableStateOf(question.rememberable?.key) }
    val picked = question.accounts.find { it.key == pickedKey }
    var useForFuture by rememberSaveable { mutableStateOf(false) }
    val canRemember = picked != null && picked == question.rememberable

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.which_account_title),
        subtitle = stringResource(R.string.which_account_message),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.txn_detail_action_cancel),
                confirmText = stringResource(R.string.txn_detail_action_save),
                onConfirm = { picked?.let { onSave(it, canRemember && useForFuture) } },
                confirmEnabled = picked != null
            )
        }
    ) {
        GroupedList {
            question.accounts.forEachIndexed { index, account ->
                GroupedRow(
                    position = ListItemPosition.from(index, question.accounts.size),
                    onClick = { pickedKey = account.key },
                    modifier = Modifier.semantics { selected = picked == account }
                ) {
                    Icon(
                        if (account.isCreditCard) Icons.Outlined.CreditCard else Icons.Outlined.AccountBalance,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(Dimensions.Icon.medium)
                    )
                    RowLabels(title = account.displayName)
                    if (picked == account) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(Dimensions.Icon.medium)
                        )
                    }
                }
            }
        }
        if (canRemember) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(value = useForFuture, role = Role.Checkbox, onValueChange = { useForFuture = it }),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = useForFuture,
                    onCheckedChange = null,
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
                Column {
                    Text(stringResource(R.string.which_account_remember), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.which_account_remember_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
