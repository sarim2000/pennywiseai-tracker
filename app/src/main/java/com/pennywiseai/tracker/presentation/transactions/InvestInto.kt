package com.pennywiseai.tracker.presentation.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.ui.theme.Spacing

/** The investment accounts an Investment entry can go into (#1799); nothing when there are none. */
@Composable
internal fun <T> InvestIntoChips(accounts: List<T>, label: (T) -> String, onPick: (T) -> Unit) {
    if (accounts.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = Spacing.sm)) {
        Text(
            text = stringResource(R.string.txn_invest_into),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            accounts.forEach { account ->
                FilterChip(
                    selected = false,
                    onClick = { onPick(account) },
                    label = { Text(label(account)) },
                    shapes = FilterChipDefaults.shapes()
                )
            }
        }
    }
}

/** Under a transfer into an investment account: totals don't count it as a transfer. */
@Composable
internal fun CountsAsInvested() {
    Text(
        text = stringResource(R.string.txn_counts_as_invested),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
    )
}
