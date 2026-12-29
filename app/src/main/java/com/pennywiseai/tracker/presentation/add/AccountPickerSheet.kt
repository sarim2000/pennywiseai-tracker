package com.pennywiseai.tracker.presentation.add

import android.os.Build
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.presentation.accounts.AccountProfileTag
import com.pennywiseai.tracker.presentation.accounts.displayName
import com.pennywiseai.tracker.ui.components.ProfileChoiceRow
import com.pennywiseai.tracker.ui.components.SheetSearchField
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter

/** From this many accounts on, finding one takes a search. */
private const val SEARCH_FROM = 6

internal fun List<AccountBalanceEntity>.byName(): List<AccountBalanceEntity> =
    sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayLabel })

/** The accounts whose name, bank or number contains [query]; all of them for a blank one. */
internal fun List<AccountBalanceEntity>.matching(query: String): List<AccountBalanceEntity> {
    val q = query.trim()
    return filter { account ->
        listOf(account.displayLabel, account.bankName, account.accountLast4).any { it.contains(q, ignoreCase = true) }
    }
}

/**
 * The accounts to pick from, grouped by type, with an optional "none" first. [accounts] is
 * already narrowed by the caller (a transfer's legs share a currency and differ). The profile
 * picked here only narrows this list: a transfer's two sides can be in different profiles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountPickerSheet(
    expanded: Boolean,
    accounts: List<AccountBalanceEntity>,
    selected: AccountBalanceEntity?,
    onPick: (AccountBalanceEntity?) -> Unit,
    onDismiss: () -> Unit,
    noneLabel: String? = null,
    noneHint: String? = null,
    // An empty transfer leg is a dead end otherwise: say why and offer to add an account.
    emptyHint: String? = null,
    onAddAccount: (() -> Unit)? = null
) {
    if (!expanded) return
    var query by rememberSaveable { mutableStateOf("") }
    var profileId by rememberSaveable { mutableStateOf<Long?>(null) }
    val shown = accounts.filter { profileId == null || it.profileId == profileId }.matching(query)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ) {
        // Before Android 9 a new window focuses its first focusable view: the search would
        // take it and the keyboard cover the accounts (#1629).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) Spacer(Modifier.size(Dimensions.Component.dividerThickness).focusable())
        val inset = Modifier.padding(start = Dimensions.Padding.content, end = Dimensions.Padding.content, bottom = Spacing.sm)
        Text(
            text = stringResource(R.string.account_picker_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = inset.semantics { heading() }
        )
        if (accounts.size >= SEARCH_FROM) {
            SheetSearchField(query, { query = it }, stringResource(R.string.account_picker_search), inset)
        }
        ProfileChoiceRow(accounts.mapTo(HashSet()) { it.profileId }, profileId, { profileId = it }, inset)
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = Dimensions.Padding.content, end = Dimensions.Padding.content, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)
        ) {
            if (accounts.isEmpty() && onAddAccount != null) {
                item(key = "add") {
                    GroupedRow(position = ListItemPosition.Single, onClick = { onDismiss(); onAddAccount() }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        RowLabels(title = stringResource(R.string.add_account_title), subtitle = emptyHint)
                    }
                }
            }
            if (noneLabel != null && query.isBlank()) {
                item(key = "none") {
                    GroupedRow(
                        position = ListItemPosition.Single,
                        onClick = { onPick(null) },
                        modifier = Modifier.semantics { this.selected = selected == null }
                    ) {
                        Icon(Icons.Default.Block, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        RowLabels(title = noneLabel, subtitle = noneHint)
                        if (selected == null) SelectedCheck()
                    }
                }
            }
            if (shown.isEmpty() && accounts.isNotEmpty()) {
                item(key = "no-match") { PickerLabel(stringResource(R.string.account_picker_no_match)) }
            }
            shown.groupBy { it.getAccountType() }.forEach { (type, ofType) ->
                item(key = type.name) { PickerLabel(type.displayName()) }
                itemsIndexed(ofType, key = { _, a -> a.id }) { index, account ->
                    val isSelected = selected?.id == account.id
                    GroupedRow(
                        position = ListItemPosition.from(index, ofType.size),
                        onClick = { onPick(account) },
                        modifier = Modifier.animateItem().semantics { this.selected = isSelected }
                    ) {
                        AccountGlyph(account)
                        RowLabels(
                            title = account.displayLabel,
                            // The number that tells two accounts apart is at the end.
                            titleMaxLines = 2,
                            subtitle = CurrencyFormatter.formatCurrency(account.balance, account.currency)
                        )
                        AccountProfileTag(account.profileId)
                        if (isSelected) SelectedCheck()
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedCheck() {
    Icon(
        Icons.Default.Check,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(Dimensions.Icon.medium)
    )
}

@Composable
private fun PickerLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = Spacing.sm)
            .padding(top = Spacing.sm, bottom = Spacing.xs)
            .semantics { heading() }
    )
}
