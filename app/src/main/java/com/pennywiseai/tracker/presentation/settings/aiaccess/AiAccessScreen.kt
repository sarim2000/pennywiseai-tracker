package com.pennywiseai.tracker.presentation.settings.aiaccess

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.aiaccess.AiRelayClient
import com.pennywiseai.tracker.aiaccess.AiSessionService
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.components.BackButton
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

@Composable
fun AiAccessScreen(onNavigateBack: () -> Unit, viewModel: AiAccessViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val isPro by viewModel.isProEntitled.collectAsStateWithLifecycle()
    val relayUrl by viewModel.relayUrl.collectAsStateWithLifecycle()
    val allowChanges by viewModel.allowChanges.collectAsStateWithLifecycle()
    val shareNotes by viewModel.shareNotes.collectAsStateWithLifecycle()
    var showUpgrade by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmRevoke by remember { mutableStateOf<AiRelayClient.Connection?>(null) }
    var showRelay by rememberSaveable { mutableStateOf(relayUrl != AiRelayClient.DEFAULT_RELAY_URL) }
    var relayInput by rememberSaveable(relayUrl) { mutableStateOf(relayUrl) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
    // Confirmations are momentary; errors stay until the next action replaces them, so one
    // isn't gone before the user scrolls up to read it.
    LaunchedEffect(state.message) { if (state.message != null && !state.messageIsError) { delay(6_000); viewModel.clearMessage() } }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val connectorUrl = AiRelayClient.connectorUrl(relayUrl)
    val dashboardUrl = AiRelayClient.dashboardUrl(relayUrl)
    fun mmss(seconds: Long) = (seconds / 60).toInt() to (seconds % 60).toInt()

    PennyWiseScaffold(title = stringResource(R.string.ai_access_title), revealAmountsAction = false, navigationIcon = {
        BackButton(onNavigateBack)
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd),
            contentPadding = PaddingValues(vertical = Spacing.md)
        ) {
            item { Text(stringResource(R.string.ai_access_intro), style = MaterialTheme.typography.bodyMedium) }
            if (!isPro) {
                item { Text(stringResource(R.string.ai_access_pro_only), style = MaterialTheme.typography.titleMedium) }
                item { Button(onClick = { showUpgrade = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_unlock)) } }
                return@LazyColumn
            }
            // The relay-address error shows under its field instead.
            state.message?.takeIf { it != R.string.ai_access_relay_invalid }?.let { message ->
                item {
                    Text(
                        stringResource(message),
                        color = if (state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ── AI session ──
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.ai_access_session_title), style = MaterialTheme.typography.titleMedium)
                        val s = session
                        if (s == null) {
                            Text(stringResource(R.string.ai_access_session_off))
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                listOf(15, 30, 60).forEach { m ->
                                    val label = stringResource(R.string.ai_access_session_minutes, m)
                                    if (m == 30) Button(onClick = { viewModel.startSession(m) }, shapes = ButtonDefaults.shapes()) { Text(label) }
                                    else OutlinedButton(onClick = { viewModel.startSession(m) }, shapes = ButtonDefaults.shapes()) { Text(label) }
                                }
                            }
                            OutlinedButton(onClick = { viewModel.startSession(AiSessionService.UNTIL_STOPPED) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.ai_access_session_until_stopped))
                            }
                        } else {
                            val endsAt = s.endsAtMillis
                            Text(
                                if (endsAt == null) {
                                    stringResource(if (s.lineUp) R.string.ai_access_session_on_until_stopped else R.string.ai_session_notification_connecting)
                                } else {
                                    val (min, sec) = mmss(((endsAt - now) / 1000).coerceAtLeast(0))
                                    stringResource(if (s.lineUp) R.string.ai_access_session_on else R.string.ai_access_session_connecting, min, sec)
                                },
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                if (endsAt != null) {
                                    FilledTonalButton(onClick = viewModel::extendSession, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_extend)) }
                                }
                                OutlinedButton(onClick = viewModel::stopSession, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_stop)) }
                            }
                        }
                    }
                }
            }

            // ── What AI apps may do beyond reading ──
            item {
                PermissionCard(
                    stringResource(R.string.ai_access_allow_changes_title), stringResource(R.string.ai_access_allow_changes_body),
                    allowChanges, viewModel::setAllowChanges
                )
            }
            item {
                PermissionCard(
                    stringResource(R.string.ai_access_share_notes_title), stringResource(R.string.ai_access_share_notes_body),
                    shareNotes, viewModel::setShareNotes
                )
            }

            // ── Connect an AI app ──
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.ai_access_connect_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.ai_access_connect_step1))
                        CopyableAddress(connectorUrl, stringResource(R.string.ai_access_copy_url)) { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Connector URL", connectorUrl))) } }
                        Text(stringResource(R.string.ai_access_connect_step2))
                        val code = state.pairingCode
                        val codeLeft = ((state.pairingExpiresAtMillis - now) / 1000).coerceAtLeast(0)
                        if (code != null && codeLeft > 0) {
                            val a11y = stringResource(R.string.ai_access_code_a11y, code.toList().joinToString(" "))
                            Text(
                                code.chunked(3).joinToString(" "),
                                style = MaterialTheme.typography.displaySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.semantics { contentDescription = a11y }
                            )
                            val (min, sec) = mmss(codeLeft)
                            Text(stringResource(R.string.ai_access_code_left, min, sec), style = MaterialTheme.typography.bodySmall)
                        }
                        FilledTonalButton(onClick = viewModel::newPairingCode, enabled = !state.busy, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(if (code != null && codeLeft > 0) R.string.ai_access_new_code else R.string.ai_access_get_code))
                        }
                    }
                }
            }

            // ── Dashboard ──
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.ai_access_dashboard_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.ai_access_dashboard_body))
                        CopyableAddress(dashboardUrl, stringResource(R.string.ai_access_copy_dashboard)) { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Dashboard URL", dashboardUrl))) } }
                    }
                }
            }

            // ── Connected apps ──
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ai_access_connected_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.refreshConnections() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_refresh)) }
                }
            }
            if (state.connections.isEmpty()) {
                item { Text(stringResource(if (state.loadingConnections) R.string.ai_access_loading else R.string.ai_access_none_connected)) }
            }
            items(state.connections, key = { it.id }) { c ->
                Card(Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.clientName, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.ai_access_connected_on, AppDates.dateFormatter().format(Instant.ofEpochSecond(c.createdAt).atZone(ZoneId.systemDefault()))),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = { confirmRevoke = c }, enabled = !state.busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect)) }
                    }
                }
            }

            // ── Privacy ──
            item { Text(stringResource(R.string.ai_access_privacy), style = MaterialTheme.typography.bodySmall) }

            // ── Use your own relay ──
            item {
                TextButton(onClick = { showRelay = !showRelay }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.ai_access_relay_title))
                    Icon(if (showRelay) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
                }
            }
            if (showRelay) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.ai_access_relay_body), style = MaterialTheme.typography.bodySmall)
                        val locked = session != null
                        OutlinedTextField(
                            state = rememberSyncedTextFieldState(relayInput) { relayInput = it; viewModel.clearMessage() },
                            label = { Text(stringResource(R.string.ai_access_relay_label)) },
                            lineLimits = TextFieldLineLimits.SingleLine,
                            enabled = !locked,
                            isError = state.message == R.string.ai_access_relay_invalid,
                            supportingText = if (state.message == R.string.ai_access_relay_invalid) {
                                { Text(stringResource(R.string.ai_access_relay_invalid)) }
                            } else null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedField.shape
                        )
                        if (locked) Text(stringResource(R.string.ai_access_relay_busy), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            FilledTonalButton(onClick = withCommittedText { viewModel.setRelayUrl(relayInput) }, enabled = !locked && relayInput.trim() != relayUrl, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.ai_access_relay_save))
                            }
                            if (relayUrl != AiRelayClient.DEFAULT_RELAY_URL) {
                                TextButton(onClick = { viewModel.setRelayUrl(AiRelayClient.DEFAULT_RELAY_URL) }, enabled = !locked, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.ai_access_relay_reset))
                                }
                            }
                        }
                    }
                }
            }
            item {
                TextButton(onClick = { confirmReset = true }, enabled = !state.busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect_all)) }
            }
        }
    }

    if (showUpgrade) UpgradeSheet(onDismiss = { showUpgrade = false })
    confirmRevoke?.let { c ->
        AlertDialog(
            onDismissRequest = { confirmRevoke = null },
            title = { Text(stringResource(R.string.ai_access_disconnect_title, c.clientName)) },
            text = { Text(stringResource(R.string.ai_access_disconnect_body)) },
            confirmButton = { TextButton(onClick = { confirmRevoke = null; viewModel.revoke(c.id) }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect)) } },
            dismissButton = { TextButton(onClick = { confirmRevoke = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } }
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.ai_access_disconnect_all_title)) },
            text = { Text(stringResource(R.string.ai_access_disconnect_all_body)) },
            confirmButton = { TextButton(onClick = { confirmReset = false; viewModel.disconnectEverything() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect_all_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmReset = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } }
        )
    }
}

@Composable
private fun CopyableAddress(address: String, copyLabel: String, onCopy: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // URLs read left-to-right; under RTL a trailing "/" otherwise jumps to the front.
        Text(
            address,
            fontFamily = FontFamily.Monospace,
            style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onCopy, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.ContentCopy, copyLabel) }
    }
}

/** One thing the user can let AI apps do, as a switch. */
@Composable
private fun PermissionCard(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}
