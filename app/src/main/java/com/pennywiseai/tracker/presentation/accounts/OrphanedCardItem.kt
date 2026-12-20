package com.pennywiseai.tracker.presentation.accounts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.FormSheetLabel
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.toShape
import com.pennywiseai.tracker.ui.theme.*
import com.pennywiseai.tracker.utils.CurrencyFormatter

@Composable
internal fun OrphanedCardItem(
    card: com.pennywiseai.tracker.data.database.entity.CardEntity,
    accounts: List<com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity>,
    position: ListItemPosition = ListItemPosition.Single,
    onLinkToAccount: (String) -> Unit,
    onDeleteCard: (Long) -> Unit,
    onUpdateCard: (
        bankName: String,
        cardType: com.pennywiseai.tracker.data.database.entity.CardType,
        nickname: String?
    ) -> Unit = { _, _, _ -> }
) {
    var showLinkDialog by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var expandedSource by remember { mutableStateOf(false) }
    val shape = position.toShape()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(
                // Nothing to expand without an SMS source.
                enabled = card.lastBalanceSource != null,
                role = Role.Button,
                onClickLabel = stringResource(
                    if (expandedSource) R.string.balance_history_collapse_sms else R.string.balance_history_expand_sms
                )
            ) { expandedSource = !expandedSource },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(Dimensions.Padding.card),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AccountBadge(name = card.bankName, kind = AccountBadgeKind.CARD)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs)
                ) {
                    Text(
                        text = "${card.bankName} ••${card.cardLast4}",
                        style = PennyWiseText.rowTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (card.cardType == com.pennywiseai.tracker.data.database.entity.CardType.CREDIT) stringResource(R.string.manage_accounts_unlinked_credit_card) else stringResource(R.string.manage_accounts_unlinked_debit_card),
                        style = PennyWiseText.rowSubtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // Show last known balance if available
                    if (card.lastBalance != null) {
                        Text(
                            text = stringResource(R.string.manage_accounts_last_balance, CurrencyFormatter.formatCurrency(card.lastBalance, card.currency)),
                            style = PennyWiseText.metadata,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Show source SMS that triggered card detection
            if (card.lastBalanceSource != null) {
                Text(
                    text = if (expandedSource) {
                        stringResource(R.string.manage_accounts_card_sms, CurrencyFormatter.maskAmountsIn(card.lastBalanceSource))
                    } else {
                        stringResource(R.string.manage_accounts_card_sms_truncated, CurrencyFormatter.maskAmountsIn(card.lastBalanceSource).take(80))
                    },
                    style = PennyWiseText.metadata,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expandedSource) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = AccountRowIndent)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = AccountRowIndent),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                FilledTonalButton(
                    onClick = { showLinkDialog = true },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        Icons.Default.Link,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.manage_accounts_action_link))
                }

                IconButton(onClick = { showEditDialog = true }, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = stringResource(R.string.manage_accounts_action_edit),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(onClick = { onDeleteCard(card.id) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.accounts_action_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }

    if (showLinkDialog) {
        LinkCardDialog(
            card = card,
            accounts = accounts.filter { it.bankName == card.bankName },
            onDismiss = { showLinkDialog = false },
            onConfirm = { accountLast4 ->
                onLinkToAccount(accountLast4)
                showLinkDialog = false
            }
        )
    }

    if (showEditDialog) {
        EditCardDialog(
            card = card,
            onDismiss = { showEditDialog = false },
            onConfirm = { bankName, cardType, nickname ->
                onUpdateCard(bankName, cardType, nickname)
                showEditDialog = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditCardDialog(
    card: com.pennywiseai.tracker.data.database.entity.CardEntity,
    onDismiss: () -> Unit,
    onConfirm: (
        bankName: String,
        cardType: com.pennywiseai.tracker.data.database.entity.CardType,
        nickname: String?
    ) -> Unit
) {
    val bankNameState = rememberTextFieldState(card.bankName)
    var cardType by remember { mutableStateOf(card.cardType) }
    val nicknameState = rememberTextFieldState(card.nickname.orEmpty())

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.manage_accounts_edit_card_title),
        subtitle = "••${card.cardLast4}",
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.accounts_action_cancel),
                confirmText = stringResource(R.string.accounts_action_save),
                onConfirm = {
                    onConfirm(bankNameState.text.toString(), cardType, nicknameState.text.toString().ifBlank { null })
                },
                confirmEnabled = bankNameState.text.isNotBlank()
            )
        }
    ) {
        OutlinedTextField(
            state = bankNameState,
            label = { Text(stringResource(R.string.manage_accounts_bank_label)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedField.shape
        )
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            FormSheetLabel(stringResource(R.string.manage_accounts_card_type_label))
            ConnectedChoiceRow(
                options = listOf(
                    com.pennywiseai.tracker.data.database.entity.CardType.DEBIT,
                    com.pennywiseai.tracker.data.database.entity.CardType.CREDIT
                ),
                selected = cardType,
                onSelect = { cardType = it },
                label = { type ->
                    stringResource(
                        if (type == com.pennywiseai.tracker.data.database.entity.CardType.CREDIT) {
                            R.string.manage_accounts_card_type_credit
                        } else {
                            R.string.manage_accounts_card_type_debit
                        }
                    )
                }
            )
        }
        OutlinedTextField(
            state = nicknameState,
            label = { Text(stringResource(R.string.manage_accounts_nickname_label)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedField.shape
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkCardDialog(
    card: com.pennywiseai.tracker.data.database.entity.CardEntity,
    accounts: List<com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var selectedAccount by remember { mutableStateOf<String?>(null) }

    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.manage_accounts_link_card_title),
        subtitle = "${card.bankName} ••${card.cardLast4}",
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.accounts_action_cancel),
                confirmText = stringResource(R.string.manage_accounts_action_link),
                onConfirm = { selectedAccount?.let(onConfirm) },
                confirmEnabled = selectedAccount != null
            )
        }
    ) {
        if (accounts.isEmpty()) {
            Text(
                text = stringResource(R.string.manage_accounts_link_no_accounts, card.bankName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = stringResource(R.string.manage_accounts_link_select_account),
                style = MaterialTheme.typography.bodyMedium
            )
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                accounts.forEach { account ->
                    Surface(
                        onClick = { selectedAccount = account.accountLast4 },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (selectedAccount == account.accountLast4) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(
                            1.dp,
                            if (selectedAccount == account.accountLast4) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                if (account.accountLast4 != AccountBalanceEntity.WALLET_ACCOUNT_MARKER) {
                                    Text(
                                        text = "••${account.accountLast4}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                Text(
                                    text = CurrencyFormatter.formatCurrency(account.balance, account.currency),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (selectedAccount == account.accountLast4) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            if (selectedAccount == account.accountLast4) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(Dimensions.Icon.medium)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
