package com.pennywiseai.tracker.presentation.settings.webhooks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.*
import com.pennywiseai.tracker.data.webhook.WebhookHeader
import com.pennywiseai.tracker.data.webhook.WebhookSyncReason
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.discardChangesGuard
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Spacing

@Composable
fun WebhooksScreen(onNavigateBack: () -> Unit, viewModel: WebhooksViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isPro by viewModel.isProEntitled.collectAsStateWithLifecycle()
    var showUpgrade by remember { mutableStateOf(false) }
    val listState = remember(state.editor != null, state.editor?.id, state.historyId) { LazyListState() }
    var deleteProfile by remember { mutableStateOf<WebhookProfileEntity?>(null) }
    val closeEditor = discardChangesGuard(state.hasUnsavedChanges, viewModel::closeEditor)
    val back: () -> Unit = {
        when {
            state.editor != null -> closeEditor()
            state.historyId != null -> viewModel.closeHistory()
            else -> onNavigateBack()
        }
    }
    BackHandler(state.editor != null || state.historyId != null, onBack = back)
    val title = when {
        state.editor != null -> stringResource(if (state.editor?.id == null) R.string.webhooks_title_add else R.string.webhooks_title_edit)
        state.historyId != null -> stringResource(R.string.webhooks_title_history)
        else -> stringResource(R.string.webhooks_title)
    }
    PennyWiseScaffold(title = title, revealAmountsAction = false, navigationIcon = {
        IconButton(onClick = back, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.webhooks_back)) }
    }) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd),
            contentPadding = PaddingValues(vertical = Spacing.md)
        ) {
            if (state.editor == null) {
                state.message?.let { message -> item { Text(message.asString(), style = MaterialTheme.typography.bodyMedium) } }
            }
            when {
                !isPro -> {
                    item { Text(stringResource(R.string.webhooks_pro_body)) }
                    item { Button(onClick = { showUpgrade = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_unlock_pro)) } }
                }
                state.editor != null -> {
                    item { WebhookEditor(state.editor!!, state.intervalHours, viewModel::updateEditor) }
                    state.message?.let { message -> item { Text(message.asString(), color = MaterialTheme.colorScheme.error) } }
                    item {
                        Button(onClick = withCommittedText(viewModel::save), enabled = !state.busy, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.webhooks_editor_save))
                        }
                    }
                }
                state.historyId != null -> {
                    item {
                        Text(state.profiles.firstOrNull { it.id == state.historyId }?.name.orEmpty(),
                            style = MaterialTheme.typography.titleMedium)
                    }
                    if (state.logs.isEmpty()) item { Text(stringResource(R.string.webhooks_history_empty)) }
                    items(state.logs, key = { it.id }) { log ->
                        Card(Modifier.fillMaxWidth().animateItem()) {
                            Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                Text(stringResource(if (log.status == WebhookLogStatus.SUCCESS) R.string.webhooks_history_delivered else R.string.webhooks_history_failed),
                                    color = if (log.status == WebhookLogStatus.SUCCESS) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.titleSmall)
                                Text(log.message)
                                Text(stringResource(R.string.webhooks_history_meta, log.syncReason.label(), log.createdAt.format(com.pennywiseai.tracker.utils.AppDates.dateTimeFormatter())),
                                    style = MaterialTheme.typography.bodySmall)
                                if (log.batchCount > 1) Text(pluralStringResource(R.plurals.webhooks_history_batches, log.batchCount, log.batchCount), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                else -> {
                    item {
                        Text(stringResource(R.string.webhooks_intro))
                    }
                    item { Button(onClick = viewModel::newProfile, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_add)) } }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            OutlinedTextField(rememberSyncedTextFieldState(state.interval, viewModel::setInterval), Modifier.weight(1f),
                                label = { Text(stringResource(R.string.webhooks_interval_label)) }, lineLimits = TextFieldLineLimits.SingleLine,
                                supportingText = { Text(stringResource(R.string.webhooks_interval_hint)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedField.shape)
                            TextButton(onClick = withCommittedText(viewModel::saveInterval), enabled = !state.busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_interval_apply)) }
                        }
                    }
                    item {
                        OutlinedButton(onClick = { viewModel.syncNow() }, enabled = !state.busy && state.profiles.any { it.enabled },
                            modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_sync_all_now)) }
                    }
                    if (state.profiles.isEmpty()) item { Text(stringResource(R.string.webhooks_empty)) }
                    items(state.profiles, key = { it.id }) { profile ->
                        WebhookProfileCard(profile, !state.busy, Modifier.animateItem(),
                            onEdit = { viewModel.edit(profile) },
                            onEnabled = { viewModel.setEnabled(profile.id, it) },
                            onTest = { viewModel.sendTest(profile.id) },
                            onSync = { viewModel.syncNow(profile.id) },
                            onHistory = { viewModel.showHistory(profile.id) },
                            onDelete = { deleteProfile = profile })
                    }
                }
            }
        }
    }
    if (showUpgrade) com.pennywiseai.tracker.presentation.paywall.UpgradeSheet(onDismiss = { showUpgrade = false })
    deleteProfile?.let { profile ->
        AlertDialog(onDismissRequest = { deleteProfile = null }, title = { Text(stringResource(R.string.webhooks_delete_title)) },
            text = { Text(stringResource(R.string.webhooks_delete_body, profile.name)) },
            confirmButton = { TextButton(onClick = { viewModel.delete(profile.id); deleteProfile = null }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { deleteProfile = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_delete_cancel)) } })
    }
}

@Composable
private fun WebhookProfileCard(
    profile: WebhookProfileEntity, enabled: Boolean, modifier: Modifier, onEdit: () -> Unit,
    onEnabled: (Boolean) -> Unit, onTest: () -> Unit, onSync: () -> Unit,
    onHistory: () -> Unit, onDelete: () -> Unit
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.titleMedium)
                    Text(runCatching { java.net.URI(profile.url).host }.getOrNull().orEmpty(),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${profile.currency} · ${profile.rangePreset.label()}", style = MaterialTheme.typography.bodySmall)
                }
                Switch(profile.enabled, onEnabled, enabled = enabled)
            }
            Text(stringResource(if (profile.enabled) R.string.webhooks_auto_sync_on else R.string.webhooks_auto_sync_off), style = MaterialTheme.typography.bodySmall)
            profile.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            profile.lastSyncedAt?.let { Text(stringResource(R.string.webhooks_last_sync, it.format(com.pennywiseai.tracker.utils.AppDates.dateTimeFormatter())), style = MaterialTheme.typography.bodySmall) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                TextButton(onClick = onEdit, enabled = enabled, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_action_edit)) }
                TextButton(onClick = onTest, enabled = enabled, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_action_test)) }
                TextButton(onClick = onSync, enabled = enabled && profile.enabled, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_action_sync)) }
                TextButton(onClick = onHistory, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_action_history)) }
                IconButton(onClick = onDelete, enabled = enabled, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Delete, stringResource(R.string.webhooks_action_delete_cd, profile.name)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebhookEditor(editor: WebhookEditorState, interval: Int, update: ((WebhookEditorState) -> WebhookEditorState) -> Unit) {
    var rangeMenu by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.smd)) {
        OutlinedTextField(rememberSyncedTextFieldState(editor.name) { value -> update { it.copy(name = value) } }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.webhooks_editor_name)) }, lineLimits = TextFieldLineLimits.SingleLine,
            shape = RoundedField.shape)
        OutlinedTextField(rememberSyncedTextFieldState(editor.url) { value -> update { it.copy(url = value) } }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.webhooks_editor_url)) }, lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            shape = RoundedField.shape)
        Text(if (editor.enabled) pluralStringResource(R.plurals.webhooks_editor_auto_on_warning, interval, interval)
        else stringResource(R.string.webhooks_editor_auto_off_warning),
            style = MaterialTheme.typography.bodyMedium)
        if (editor.url.trim().startsWith("http://", true)) {
            Text(stringResource(R.string.webhooks_editor_http_warning), color = MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(rememberSyncedTextFieldState(editor.currency) { value -> update { it.copy(currency = value) } }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.webhooks_editor_currency)) }, lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = UppercaseInput,
            shape = RoundedField.shape)
        Row(
            Modifier.toggleable(value = editor.enabled, role = Role.Switch, onValueChange = { value -> update { it.copy(enabled = value) } }),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.webhooks_editor_enable_auto), Modifier.weight(1f))
            Switch(editor.enabled, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
        }
        Text(stringResource(R.string.webhooks_editor_data_section), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            WebhookDataType.entries.forEach { type ->
                FilterChip(type in editor.types, onClick = { update {
                    it.copy(types = if (type in it.types) it.types - type else it.types + type)
                } }, label = { Text(type.label()) }, shapes = FilterChipDefaults.shapes(),
                    colors = FilterChipDefaults.filterChipColors())
            }
        }
        Box {
            OutlinedButton(onClick = { rangeMenu = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_editor_range, editor.range.label())) }
            DropdownMenu(rangeMenu, onDismissRequest = { rangeMenu = false }, shape = MaterialTheme.shapes.large) {
                WebhookRangePreset.entries.forEach { range ->
                    DropdownMenuItem(text = { Text(range.label()) }, onClick = {
                        update { it.copy(range = range) }; rangeMenu = false
                    })
                }
            }
        }
        Text(stringResource(R.string.webhooks_editor_range_hint),
            style = MaterialTheme.typography.bodySmall)
        if (editor.range == WebhookRangePreset.CUSTOM) {
            OutlinedTextField(rememberSyncedTextFieldState(editor.start) { value -> update { it.copy(start = value) } }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.webhooks_editor_start_date)) }, lineLimits = TextFieldLineLimits.SingleLine,
                shape = RoundedField.shape)
            OutlinedTextField(rememberSyncedTextFieldState(editor.end) { value -> update { it.copy(end = value) } }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.webhooks_editor_end_date)) }, lineLimits = TextFieldLineLimits.SingleLine,
                shape = RoundedField.shape)
        }
        Text(stringResource(R.string.webhooks_editor_headers_section), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.webhooks_editor_headers_hint),
            style = MaterialTheme.typography.bodySmall)
        editor.headers.forEachIndexed { index, header ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                OutlinedTextField(rememberSyncedTextFieldState(header.key) { value -> update { it.copy(headers = it.headers.toMutableList().apply {
                    this[index] = this[index].copy(key = value)
                }) } }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.webhooks_editor_header_name)) }, lineLimits = TextFieldLineLimits.SingleLine,
                    shape = RoundedField.shape)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedSecureTextField(rememberSyncedTextFieldState(header.value) { value -> update { it.copy(headers = it.headers.toMutableList().apply {
                        this[index] = this[index].copy(value = value)
                    }) } }, Modifier.weight(1f), label = { Text(stringResource(R.string.webhooks_editor_header_value)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        textObfuscationMode = TextObfuscationMode.Hidden,
                        shape = RoundedField.shape)
                    IconButton(onClick = { update { it.copy(headers = it.headers.filterIndexed { i, _ -> i != index }) } }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Delete, stringResource(R.string.webhooks_editor_remove_header))
                    }
                }
            }
        }
        OutlinedButton(onClick = { update { it.copy(headers = it.headers + WebhookHeader("", "")) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.webhooks_editor_add_header)) }
    }
}

private val UppercaseInput = InputTransformation {
    val text = toString()
    val upper = text.uppercase()
    if (upper != text) replace(0, length, upper)
}

@Composable
private fun WebhookRangePreset.label(): String = stringResource(when (this) {
    WebhookRangePreset.SINCE_LAST_SUCCESS -> R.string.webhooks_range_since_last_success
    WebhookRangePreset.TODAY -> R.string.webhooks_range_today
    WebhookRangePreset.CURRENT_WEEK -> R.string.webhooks_range_current_week
    WebhookRangePreset.CURRENT_MONTH -> R.string.webhooks_range_current_month
    WebhookRangePreset.PREVIOUS_MONTH -> R.string.webhooks_range_previous_month
    WebhookRangePreset.LAST_30_DAYS -> R.string.webhooks_range_last_30_days
    WebhookRangePreset.CUSTOM -> R.string.webhooks_range_custom
})

@Composable
private fun WebhookDataType.label(): String = stringResource(when (this) {
    WebhookDataType.SUMMARY -> R.string.webhooks_data_summary
    WebhookDataType.TRANSACTIONS -> R.string.webhooks_data_transactions
    WebhookDataType.BUDGETS -> R.string.webhooks_data_budgets
    WebhookDataType.ACCOUNTS -> R.string.webhooks_data_accounts
    WebhookDataType.SUBSCRIPTIONS -> R.string.webhooks_data_subscriptions
})

@Composable
private fun WebhookSyncReason.label(): String = stringResource(when (this) {
    WebhookSyncReason.MANUAL -> R.string.webhooks_reason_manual
    WebhookSyncReason.INTERVAL -> R.string.webhooks_reason_interval
    WebhookSyncReason.SCHEDULED -> R.string.webhooks_reason_scheduled
    WebhookSyncReason.TEST -> R.string.webhooks_reason_test
})
