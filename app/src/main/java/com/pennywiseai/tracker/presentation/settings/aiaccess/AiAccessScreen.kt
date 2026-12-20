package com.pennywiseai.tracker.presentation.settings.aiaccess

import com.pennywiseai.tracker.utils.AppDates

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.aiaccess.AiProposalStore
import com.pennywiseai.tracker.aiaccess.AiRelayClient
import com.pennywiseai.tracker.aiaccess.AiStagedProposal
import com.pennywiseai.tracker.aiaccess.AiWriteMode
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

@Composable
fun AiAccessScreen(onNavigateBack: () -> Unit, viewModel: AiAccessViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val relayUrl by viewModel.relayUrl.collectAsStateWithLifecycle()
    val writeMode by viewModel.writeMode.collectAsStateWithLifecycle()
    val proposals by viewModel.proposals.collectAsStateWithLifecycle()
    var confirmReset by remember { mutableStateOf(false) }
    var cautionAccepted by rememberSaveable { mutableStateOf(false) }
    var showRelay by rememberSaveable { mutableStateOf(relayUrl != AiRelayClient.DEFAULT_RELAY_URL) }
    var relayInput by rememberSaveable(relayUrl) { mutableStateOf(relayUrl) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
    // Messages are momentary: clear them so a passing network blip doesn't stay on screen.
    LaunchedEffect(state.message) { if (state.message != null) { delay(6_000); viewModel.clearMessage() } }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val connectorUrl = AiRelayClient.connectorUrl(relayUrl)
    val dashboardUrl = AiRelayClient.dashboardUrl(relayUrl)
    fun mmss(seconds: Long) = (seconds / 60).toInt() to (seconds % 60).toInt()

    PennyWiseScaffold(title = "", navigationIcon = {
        IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.ai_access_back)) }
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd),
            contentPadding = PaddingValues(vertical = Spacing.md)
        ) {
            item {
                Text(
                    stringResource(R.string.ai_access_title),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            item { Text(stringResource(R.string.ai_access_intro), style = MaterialTheme.typography.bodyMedium) }
            // The relay-address error shows under its field instead.
            state.message?.takeIf { it != R.string.ai_access_relay_invalid }?.let { message ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(
                            stringResource(message),
                            color = if (state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        state.messageDetail?.let { detail ->
                            Text(
                                detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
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
                                listOf(5, 15, 30).forEach { m ->
                                    val label = stringResource(R.string.ai_access_session_minutes, m)
                                    if (m == 15) Button(onClick = { viewModel.startSession(m) }, shapes = ButtonDefaults.shapes()) { Text(label) }
                                    else OutlinedButton(onClick = { viewModel.startSession(m) }, shapes = ButtonDefaults.shapes()) { Text(label) }
                                }
                            }
                        } else {
                            val (min, sec) = mmss(((s.endsAtMillis - now) / 1000).coerceAtLeast(0))
                            Text(
                                stringResource(if (s.lineUp) R.string.ai_access_session_on else R.string.ai_access_session_connecting, min, sec),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                FilledTonalButton(onClick = viewModel::extendSession, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_extend)) }
                                OutlinedButton(onClick = viewModel::stopSession, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_stop)) }
                            }
                        }
                    }
                }
            }

            // ── Proposed changes queue (#1655) ──
            if (proposals.isNotEmpty() || writeMode == AiWriteMode.REVIEW_PROPOSALS) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.ai_proposals_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (proposals.any { it.status != AiProposalStore.STATUS_PENDING }) {
                            TextButton(
                                onClick = viewModel::clearResolvedProposals,
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.ai_proposals_clear_resolved))
                            }
                        }
                    }
                }
                if (proposals.isEmpty()) {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.ai_proposals_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(Spacing.md)
                            )
                        }
                    }
                } else {
                    items(proposals, key = { it.operationId }) { proposal ->
                        ProposalCard(
                            proposal = proposal,
                            onApprove = { viewModel.approveProposal(proposal.operationId) },
                            onReject = { viewModel.rejectProposal(proposal.operationId) },
                        )
                    }
                }
            }

            // ── AI write mode selector ──
            item {
                AiWriteModeCard(
                    selected = writeMode,
                    onSelect = viewModel::setWriteMode,
                )
            }

            // ── Connect an AI app ──
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text(stringResource(R.string.ai_access_connect_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.ai_access_connect_step1))
                        CopyableAddress(connectorUrl, stringResource(R.string.ai_access_copy_url)) { clipboard.setText(AnnotatedString(connectorUrl)) }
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
                        CopyableAddress(dashboardUrl, stringResource(R.string.ai_access_copy_dashboard)) { clipboard.setText(AnnotatedString(dashboardUrl)) }
                    }
                }
            }

            // ── Connected apps ──
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ai_access_connected_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.refreshConnections(showDialogOnError = true) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_refresh)) }
                }
            }
            if (state.connections.isEmpty()) {
                item { Text(stringResource(if (state.loadingConnections) R.string.ai_access_loading else R.string.ai_access_none_connected)) }
            }
            items(state.connections, key = { it.id }) { c ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(c.clientName, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.ai_access_connected_on, AppDates.dateFormatter().format(Instant.ofEpochSecond(c.createdAt).atZone(ZoneId.systemDefault()))),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        TextButton(onClick = { viewModel.revoke(c.id) }, enabled = !state.busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect)) }
                    }
                }
            }

            // ── Privacy ──
            item { Text(stringResource(R.string.ai_access_privacy), style = MaterialTheme.typography.bodySmall) }

            // ── Custom relay (Advanced · Experts Only) ──
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                Text(
                                    stringResource(R.string.ai_access_relay_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                                Text(
                                    stringResource(R.string.ai_access_relay_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.ai_access_relay_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { showRelay = !showRelay }) {
                                Icon(if (showRelay) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
                            }
                        }
                        if (showRelay) {
                            Text(stringResource(R.string.ai_access_relay_body), style = MaterialTheme.typography.bodySmall)
                            val locked = session != null
                            OutlinedTextField(
                                value = relayInput,
                                onValueChange = { relayInput = it },
                                label = { Text(stringResource(R.string.ai_access_relay_label)) },
                                singleLine = true,
                                enabled = !locked,
                                isError = state.message == R.string.ai_access_relay_invalid || (state.messageIsError && state.messageDetail != null),
                                supportingText = when {
                                    state.message == R.string.ai_access_relay_invalid -> {
                                        { Text(stringResource(R.string.ai_access_relay_invalid)) }
                                    }
                                    state.messageIsError && state.messageDetail != null -> {
                                        { Text(state.messageDetail!!) }
                                    }
                                    else -> null
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (locked) Text(stringResource(R.string.ai_access_relay_busy), style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                                FilledTonalButton(onClick = { viewModel.setRelayUrl(relayInput) }, enabled = !locked && relayInput.trim() != relayUrl, shapes = ButtonDefaults.shapes()) {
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
            }
            item {
                TextButton(onClick = { confirmReset = true }, enabled = !state.busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect_all)) }
            }
        }
    }

    if (!cautionAccepted) {
        AlertDialog(
            onDismissRequest = onNavigateBack,
            properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.ai_access_caution_title)) },
            text = { Text(stringResource(R.string.ai_access_caution_body)) },
            confirmButton = {
                Button(onClick = { cautionAccepted = true }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.ai_access_caution_accept))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = onNavigateBack, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.ai_access_caution_decline))
                }
            }
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.ai_access_disconnect_all_title)) },
            text = { Text(stringResource(R.string.ai_access_disconnect_all_body)) },
            confirmButton = { TextButton(onClick = { confirmReset = false; viewModel.disconnectEverything() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.ai_access_disconnect_all_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmReset = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } }
        )
    }
    state.errorDialog?.let { dialog ->
        AlertDialog(
            onDismissRequest = viewModel::dismissErrorDialog,
            title = { Text(stringResource(R.string.ai_access_error_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text(stringResource(dialog.messageRes))
                    dialog.detail?.let { detail ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(Spacing.sm)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::dismissErrorDialog, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.ai_access_error_dialog_dismiss))
                }
            },
            dismissButton = dialog.detail?.let { detail ->
                {
                    TextButton(
                        onClick = { clipboard.setText(AnnotatedString(detail)) },
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.ai_access_error_dialog_copy))
                    }
                }
            }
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

@Composable
private fun AiWriteModeCard(
    selected: AiWriteMode,
    onSelect: (AiWriteMode) -> Unit,
) {
    val options = listOf(
        Triple(AiWriteMode.REVIEW_PROPOSALS, R.string.ai_access_mode_review, R.string.ai_access_mode_review_desc),
        Triple(AiWriteMode.DIRECT_AUTO_APPLY, R.string.ai_access_mode_direct, R.string.ai_access_mode_direct_desc),
        Triple(AiWriteMode.READ_ONLY, R.string.ai_access_mode_readonly, R.string.ai_access_mode_readonly_desc),
    )
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(Spacing.md).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(stringResource(R.string.ai_access_write_mode_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.ai_access_write_mode_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            options.forEach { (mode, titleRes, descRes) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(mode) }
                        .semantics { role = Role.RadioButton }
                        .padding(vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    RadioButton(selected = selected == mode, onClick = null)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(titleRes), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(descRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProposalCard(
    proposal: AiStagedProposal,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    val isPending = proposal.status == AiProposalStore.STATUS_PENDING
    val statusRes = when (proposal.status) {
        AiProposalStore.STATUS_PENDING -> R.string.ai_proposal_status_pending
        AiProposalStore.STATUS_APPLIED -> R.string.ai_proposal_status_applied
        AiProposalStore.STATUS_UNCHANGED -> R.string.ai_proposal_status_unchanged
        AiProposalStore.STATUS_REFUSED -> R.string.ai_proposal_status_refused
        else -> R.string.ai_proposal_status_cancelled
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    proposal.summaryTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = if (isPending) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        stringResource(statusRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isPending) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                    )
                }
            }
            proposal.summaryDetails.forEach { detail ->
                Text("• $detail", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            proposal.detailMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
            if (isPending) {
                Row(
                    modifier = Modifier.padding(top = Spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Button(onClick = onApprove, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.ai_proposals_approve))
                    }
                    OutlinedButton(onClick = onReject, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.ai_proposals_reject))
                    }
                }
            }
        }
    }
}
