package com.pennywiseai.tracker.presentation.transactions.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy

data class AccountPickerItem(
    val bankName: String,
    val accountLast4: String,
    val displayName: String,
    val isCreditCard: Boolean = false
)

fun AccountBalanceEntity.toPickerItem(): AccountPickerItem = AccountPickerItem(
    bankName = this.bankName,
    accountLast4 = this.accountLast4,
    displayName = this.displayLabel,
    isCreditCard = this.isCreditCard
)

fun com.pennywiseai.tracker.presentation.transactions.TransactionDetailViewModel.AccountInfo.toPickerItem(): AccountPickerItem = AccountPickerItem(
    bankName = this.bankName,
    accountLast4 = this.accountLast4,
    displayName = this.displayName,
    isCreditCard = this.isCreditCard
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountPickerSheet(
    accounts: List<AccountPickerItem>,
    currentBank: String?,
    currentAccount: String?,
    onAccountSelected: (bankName: String?, accountNumber: String?) -> Unit,
    onDismiss: () -> Unit,
    isIncomeHiddenByDefault: Boolean = false,
    onUnlock: (() -> Unit)? = null
) {
    val isPrivacyLocked = AmountPrivacy.shouldMaskIncome(isIncomeHiddenByDefault)
    val visibleAccounts = if (isPrivacyLocked) {
        accounts.filter { it.bankName.equals("Cash", ignoreCase = true) }
    } else {
        accounts
    }
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md)
                .padding(bottom = Spacing.xl)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = stringResource(R.string.txn_detail_pick_account_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            if (isPrivacyLocked && accounts.size > visibleAccounts.size && onUnlock != null) {
                OutlinedButton(
                    onClick = onUnlock,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.sm),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(Dimensions.Icon.small)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(stringResource(R.string.income_privacy_prompt_title))
                }
            }

            for (account in visibleAccounts) {
                val isSelected = account.bankName.equals(currentBank, ignoreCase = true) &&
                        (account.accountLast4 == currentAccount || currentAccount.isNullOrBlank())

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.xs)
                        .clickable {
                            onAccountSelected(account.bankName, account.accountLast4)
                        },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
                    ) {
                        Icon(
                            imageVector = if (account.isCreditCard) Icons.Default.CreditCard else Icons.Default.AccountBalance,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = account.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                            )
                            if (account.accountLast4.isNotBlank()) {
                                Text(
                                    text = "•••• ${account.accountLast4}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}
