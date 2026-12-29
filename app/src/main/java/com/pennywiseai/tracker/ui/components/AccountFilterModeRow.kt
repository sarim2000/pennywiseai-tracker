package com.pennywiseai.tracker.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R

/** Above an account filter's choices: show only the picked account, or leave the picked ones out. */
@Composable
fun AccountFilterModeRow(leavingOut: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    ConnectedChoiceRow(
        options = listOf(false, true),
        selected = leavingOut,
        onSelect = { if (it != leavingOut) onChange(it) },
        label = { stringResource(if (it) R.string.filter_accounts_leave_out else R.string.filter_accounts_show_only) },
        modifier = modifier,
    )
}
