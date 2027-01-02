package com.pennywiseai.tracker.presentation.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import com.pennywiseai.tracker.presentation.subscriptions.paymentsProgress
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.SHORT_DATE
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter

/** A loan's "EMI" row: what's due next, how much is paid and when it ends. A tap picks the bill that pays it (#2027). */
@Composable
fun LoanEmiCard(emi: LoanEmi, onLink: (Long?) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val canChoose = emi.canLink.isNotEmpty() || emi.linked.isNotEmpty()
    Box(Modifier.fillMaxWidth()) {
        PennyWiseCardV2(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            contentPadding = Spacing.md,
            onClick = if (canChoose) ({ choosing = true }) else null
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                IconTile(
                    icon = Icons.Default.EventRepeat,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                    Text(
                        text = stringResource(R.string.loan_emi_title),
                        style = PennyWiseText.rowTitle,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (emi.linked.isEmpty()) {
                        Text(
                            text = stringResource(if (canChoose) R.string.loan_emi_link else R.string.loan_emi_add),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    emi.linked.forEach { LinkedEmi(it) }
                }
                if (canChoose) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(R.string.loan_emi_edit),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(Dimensions.Icon.inline)
                    )
                }
            }
        }
        DropdownMenu(shape = MaterialTheme.shapes.large, expanded = choosing, onDismissRequest = { choosing = false }) {
            fun pick(id: Long?) {
                onLink(id)
                choosing = false
            }
            SelectableDropdownMenuItem(
                selected = emi.linked.isEmpty(),
                shapes = MenuDefaults.itemShape(0, 1),
                colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                text = { Text(stringResource(R.string.loan_emi_none)) },
                onClick = { pick(null) },
                leadingIcon = { Icon(Icons.Default.Block, contentDescription = null) },
                selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
            )
            HorizontalDivider()
            emi.canLink.forEachIndexed { index, bill ->
                SelectableDropdownMenuItem(
                    selected = emi.linked.any { it.id == bill.id },
                    shapes = MenuDefaults.itemShape(index, emi.canLink.size),
                    colors = MenuDefaults.selectableItemColors(containerColor = Color.Transparent),
                    text = {
                        Column {
                            Text(bill.merchantName)
                            val amount = CurrencyFormatter.formatCurrency(bill.amount, bill.currency)
                            val otherLoan = bill.loanAccount?.takeIf { emi.linked.none { linked -> linked.id == bill.id } }
                            Text(
                                // Picking another loan's EMI moves it here, so say whose it is.
                                if (otherLoan == null) amount else stringResource(
                                    R.string.loan_emi_other_loan,
                                    amount,
                                    AccountBalanceEntity.accountLabel(otherLoan.substringBeforeLast('_'), otherLoan.substringAfterLast('_'))
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    onClick = { pick(bill.id) },
                    leadingIcon = { Icon(Icons.Default.EventRepeat, contentDescription = null) },
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                )
            }
        }
    }
}

@Composable
private fun LinkedEmi(bill: SubscriptionEntity) {
    val amount = CurrencyFormatter.formatCurrency(bill.amount, bill.currency)
    val due = bill.nextPaymentDate?.takeUnless { RecurringCharge.isPlanDone(bill) }
    Text(
        text = if (due == null) stringResource(R.string.loan_emi_linked, bill.merchantName, amount)
        else stringResource(R.string.loan_emi_linked_due, bill.merchantName, amount, due.format(SHORT_DATE)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    paymentsProgress(bill)?.let { progress ->
        Text(progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
