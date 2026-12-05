// S1 spike code: a simplified copy of :app's HomeScreen skeleton (hero card,
// grouped transaction sections) and the screens it opens, on mock data.
// Replaced by feature/home and feature/transactions in M8.
package com.pennywiseai.ios.spike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.text.input.usingNativeTextInput
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeScreen(onOpenTransaction: (Long) -> Unit, onOpenSettings: () -> Unit) {
    val rows = MockData.transactions
    val byDay = rows.groupBy { it.day }
    val inset = LocalBottomBarInset.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = tabContentPadding(),
    ) {
        item { TabHeader(title = "Home", onOpenSettings = onOpenSettings) }
        item { BalanceCard(spending = spendingByCurrency(rows), currency = "INR") }
        byDay.forEach { (day, list) ->
            item(key = "h-$day") { SectionHeader(day) }
            item(key = "g-$day") {
                GroupedList {
                    list.forEachIndexed { i, tx ->
                        TransactionRow(tx, ListItemPosition.from(i, list.size), onClick = { onOpenTransaction(tx.id) })
                    }
                }
            }
        }
        item {
            Text(
                text = "Bottom padding from the native bar: ${inset.value} pt",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = SpikeSpacing.md),
            )
        }
    }
}

@Composable
internal fun TransactionsScreen(onOpenTransaction: (Long) -> Unit, onOpenSettings: () -> Unit) {
    val rows = MockData.longList
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = tabContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item { TabHeader(title = "Transactions", onOpenSettings = onOpenSettings) }
        items(rows, key = { it.id }) { tx ->
            TransactionRow(tx, ListItemPosition.Single, onClick = { onOpenTransaction(tx.id) })
        }
        item { SectionHeader("End of list: this line must sit above the tab bar") }
    }
}

@Composable
internal fun TransactionDetailScreen(id: Long, onBack: () -> Unit) {
    val tx = MockData.byId(id)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = SpikeSpacing.screenHorizontal),
    ) {
        SpikeTopBar(title = "Transaction", onBack = onBack)
        if (tx == null) {
            Text("Not found")
            return@Column
        }
        Text(tx.merchant, style = MaterialTheme.typography.headlineSmall)
        Text(isolateLtr(formatMoney(tx.amountMinor, tx.currency)), style = heroAmountStyle)
        GroupedList(Modifier.padding(top = SpikeSpacing.md)) {
            listOf("Category" to tx.category, "When" to "${tx.day}, ${tx.time}", "Currency" to tx.currency)
                .forEachIndexed { i, (label, value) ->
                    GroupedRow(position = ListItemPosition.from(i, 3)) {
                        Text(label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value)
                    }
                }
        }
        Text(
            text = "Swipe from the leading edge to go back. The tab bar is hidden on pushed screens.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = SpikeSpacing.md),
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ChatScreen() {
    var message by rememberSaveable { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(tabContentPadding())
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(SpikeSpacing.md),
    ) {
        Text("Ask", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Ask is open: no tab is selected and the Ask button is drawn prominent.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            label = { Text("Message") },
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(platformImeOptions = PlatformImeOptions { usingNativeTextInput(true) }),
        )
    }
}
