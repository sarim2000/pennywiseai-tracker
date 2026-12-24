package com.pennywiseai.tracker.presentation.add

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.utils.CurrencyFormatter

/** A bank message already recorded what's being entered: Save still works, for a second payment of the same amount. */
@Composable
internal fun AlreadyRecordedNote(transaction: TransactionEntity, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(
            R.string.add_already_recorded,
            // Shown even with amounts hidden: it's the figure just typed above.
            CurrencyFormatter.formatCurrency(transaction.amount, transaction.currency, maskIfHidden = false),
            transaction.merchantName
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}
