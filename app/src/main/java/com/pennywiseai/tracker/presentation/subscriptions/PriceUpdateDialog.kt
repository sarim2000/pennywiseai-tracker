package com.pennywiseai.tracker.presentation.subscriptions

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.utils.Money

/**
 * "Update Netflix from EGP 240 to EGP 300?" before a bill takes a charge's new
 * price, from the bill's menu or the Insights card. Nothing changes on a tap
 * elsewhere: a one-off buy at the merchant near the due date looks the same.
 * [secondaryLabel] is the other way out (cancel, or open the bill).
 */
@Composable
internal fun PriceUpdateDialog(
    merchantName: String,
    from: Money,
    to: Money,
    secondaryLabel: String,
    onUpdate: () -> Unit,
    onSecondary: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.price_update_question, merchantName, from.format(), to.format())) },
        text = { Text(stringResource(R.string.price_update_explainer)) },
        confirmButton = {
            TextButton(onClick = onUpdate, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.price_update_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onSecondary, shapes = ButtonDefaults.shapes()) { Text(secondaryLabel) }
        },
    )
}
