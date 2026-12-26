package com.pennywiseai.tracker.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.repository.UnusedCredit
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter

/**
 * Asks whether the extra a person paid on a closed split bill (#1757), now counted as
 * income, covers a new amount lent to them ([onUse]) or stays separate ([onKeepSeparate],
 * not asked again for that payment). Dismissing saves nothing.
 * Used by the split sheet and "Mark as loan".
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoanCreditDialog(
    credit: UnusedCredit,
    onUse: () -> Unit,
    onKeepSeparate: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.loan_credit_title, credit.personName, CurrencyFormatter.formatCurrency(credit.amount, credit.currency))) },
        text = { Text(stringResource(R.string.loan_credit_message, credit.paidOn.format(AppDates.dateFormatter()))) },
        confirmButton = {
            TextButton(onClick = onUse, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.loan_credit_use)) }
        },
        dismissButton = {
            TextButton(onClick = onKeepSeparate, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.loan_credit_keep_separate)) }
        }
    )
}
