package com.pennywiseai.tracker.presentation.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.SHORT_DATE
import com.pennywiseai.tracker.ui.components.paymentsProgress
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.PennyWiseText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.time.LocalDate

/** A loan's "EMI" row: what's due next, how much is paid and when it ends. A tap picks the bill that pays it, or adds one (#2027). */
@Composable
fun LoanEmiCard(emi: LoanEmi, onLink: (Long?) -> Unit, onAddBill: () -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val canChoose = emi.canLink.isNotEmpty() || emi.linked.isNotEmpty()
    val today = LocalDate.now()
    val overdue = emi.linked.any { it.isOverdueEmi(today) }
    Box(Modifier.fillMaxWidth()) {
        PennyWiseCardV2(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = Spacing.md,
            onClick = { if (canChoose) choosing = true else onAddBill() }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                IconTile(
                    icon = Icons.Default.EventRepeat,
                    containerColor = if (overdue) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = if (overdue) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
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
                    emi.linked.forEach { LinkedEmi(it, today) }
                }
                Icon(
                    imageVector = if (canChoose) Icons.Default.Edit else Icons.Default.Add,
                    // With no bills, the text already says what a tap does.
                    contentDescription = if (canChoose) stringResource(R.string.loan_emi_edit) else null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(Dimensions.Icon.inline)
                )
            }
        }
        DropdownMenu(shape = MaterialTheme.shapes.large, expanded = choosing, onDismissRequest = { choosing = false }) {
            fun pick(id: Long?) {
                onLink(id)
                choosing = false
            }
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
                                // No colour of its own: the selected row's fill needs the row's.
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    },
                    onClick = { pick(bill.id) },
                    leadingIcon = { Icon(Icons.Default.EventRepeat, contentDescription = null) },
                    selectedLeadingIcon = { Icon(Icons.Default.Check, contentDescription = null) }
                )
            }
            if (emi.canLink.isNotEmpty()) HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.loan_emi_add_bill)) },
                leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                onClick = {
                    choosing = false
                    onAddBill()
                }
            )
            if (emi.linked.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.loan_emi_unlink)) },
                    leadingIcon = { Icon(Icons.Default.LinkOff, contentDescription = null) },
                    onClick = { pick(null) }
                )
            }
        }
    }
}

/** A paid-off plan keeps its last date, which is no longer due. */
private fun SubscriptionEntity.emiDue(): LocalDate? = nextPaymentDate?.takeUnless { RecurringCharge.isPlanDone(this) }

private fun SubscriptionEntity.isOverdueEmi(today: LocalDate) = emiDue()?.isBefore(today) == true

@Composable
private fun LinkedEmi(bill: SubscriptionEntity, today: LocalDate) {
    val amount = CurrencyFormatter.formatCurrency(bill.amount, bill.currency)
    val due = bill.emiDue()
    val overdue = bill.isOverdueEmi(today)
    if (!RecurringCharge.isPlanDone(bill)) {
        Text(
            text = when {
                due == null -> amount
                overdue -> stringResource(R.string.card_bill_overdue, amount, due.format(SHORT_DATE))
                else -> stringResource(R.string.card_bill_due, amount, due.format(SHORT_DATE))
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
    }
    // What's left isn't said: with interest it's more than the Outstanding above, and would look wrong there.
    listOfNotNull(bill.merchantName, paymentsProgress(bill, withLeft = false)).forEach {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
