package com.pennywiseai.tracker.presentation.household

import android.content.ClipData
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.database.entity.HouseholdSharingMode
import com.pennywiseai.tracker.data.database.entity.HouseholdSyncStop
import com.pennywiseai.tracker.data.share.UpiQr
import com.pennywiseai.tracker.ui.components.ConnectedChoiceRow
import com.pennywiseai.tracker.ui.components.PennyWiseEmptyState
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.PreferenceSwitch
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.GroupedRow
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.cards.RowLabels
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * The Household screen: pair two phones in person; then the household month
 * (what's left per currency, the budget lines and the expenses behind them),
 * the shared bills, who owes whom, our goals, and, on this phone only, what of my spending the household sees.
 */
@Composable
fun HouseholdScreen(onNavigateBack: () -> Unit, viewModel: HouseholdViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val step by viewModel.step.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val prompt by viewModel.prompt.collectAsStateWithLifecycle()
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    val bills by viewModel.bills.collectAsStateWithLifecycle()
    val settle by viewModel.settle.collectAsStateWithLifecycle()
    val goals by viewModel.goals.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val back = if (step != PairingStep.None) viewModel::cancelPairing else onNavigateBack
    // Once the codes are confirmed the household is being registered and stored: going back can't undo that.
    val confirming = busy && (step is PairingStep.ShowReply || step is PairingStep.CompareCode)

    androidx.activity.compose.BackHandler(enabled = step != PairingStep.None) { if (!confirming) viewModel.cancelPairing() }

    // Errors show at the top, but a pasted code is sent from the bottom of a long page.
    val scroll = rememberScrollState()
    LaunchedEffect(error) { if (error != null) scroll.animateScrollTo(0) }

    PennyWiseScaffold(
        title = stringResource(R.string.household_title),
        revealAmountsAction = false,
        navigationIcon = {
            IconButton(onClick = back, enabled = !confirming, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.household_back))
            }
        }
    ) { padding ->
        val hh = state.household
        val active = state.loaded && step == PairingStep.None && hh != null && hh.syncStopped == null && state.me?.leftAt == null && !state.pairingPending
        // Pull to refresh only where there's something to fetch.
        PullToRefresh(enabled = active, refreshing = refreshing, onRefresh = viewModel::refresh, modifier = Modifier.padding(padding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(scroll)
                    .padding(horizontal = Spacing.Layout.screenHorizontal, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                when {
                    !state.loaded -> Unit
                    step != PairingStep.None -> Pairing(step, busy, viewModel)
                    hh == null -> Start(viewModel.available, viewModel)
                    hh.syncStopped != null -> Ended(hh.syncStopped, state.me?.leftAt != null, busy, viewModel::remove)
                    state.me?.leftAt != null -> Message(stringResource(R.string.household_leaving_title), stringResource(R.string.household_leaving_body))
                    state.pairingPending -> Waiting(busy, viewModel::remove)
                    else -> Active(state, overview, bills, settle, goals, viewModel)
                }
            }
        }
    }

    prompt?.let { p -> ConsentSheet(p, onDismiss = viewModel::dismissPrompt, onConfirm = { activity -> viewModel.confirmPrompt(activity, p) }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullToRefresh(enabled: Boolean, refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    if (enabled) {
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier.fillMaxSize()) { content() }
    } else {
        Box(modifier.fillMaxSize()) { content() }
    }
}

@Composable
private fun Start(available: Boolean, viewModel: HouseholdViewModel) {
    PennyWiseEmptyState(
        icon = Icons.Default.Groups,
        headline = stringResource(R.string.household_intro_title),
        description = stringResource(R.string.household_intro_body)
    )
    if (!available) {
        Text(stringResource(R.string.household_error_network), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Button(onClick = viewModel::startCreate, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.household_create))
    }
    FilledTonalButton(onClick = viewModel::startJoin, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.household_join))
    }
    Text(
        stringResource(R.string.household_in_person),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ColumnScope.Pairing(step: PairingStep, busy: Boolean, viewModel: HouseholdViewModel) {
    val defaultName = stringResource(R.string.household_name_default)
    val displayName = rememberTextFieldState()
    when (step) {
        PairingStep.None -> Unit
        PairingStep.CreateForm -> {
            val name = rememberTextFieldState()
            var zone by rememberSaveable { mutableStateOf<String?>(ZoneId.systemDefault().id) }
            Field(name, R.string.household_name_label, placeholder = defaultName)
            Field(displayName, R.string.household_display_name_label, supporting = R.string.household_display_name_hint)
            TimeZoneField(zone) { zone = it }
            Button(
                onClick = { zone?.let { viewModel.createInvite(name.text.toString().trim().ifEmpty { defaultName }, it, displayName.text.toString()) } },
                enabled = !busy && displayName.text.isNotBlank() && zone != null,
                modifier = Modifier.fillMaxWidth(),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.household_show_code)) }
        }
        PairingStep.JoinForm -> {
            Field(displayName, R.string.household_display_name_label, supporting = R.string.household_display_name_hint)
            CodeInput(enabled = !busy && displayName.text.isNotBlank()) { viewModel.join(it, displayName.text.toString()) }
        }
        is PairingStep.ShowInvite -> {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(step) { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
            val left = (step.expiresAt - now) / 1000
            Text(stringResource(R.string.household_invite_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.household_invite_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (left > 0) {
                Qr(step.qr)
                Text(
                    stringResource(R.string.household_expires_in, (left / 60).toInt(), (left % 60).toInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                CodeInput(enabled = !busy, onCode = viewModel::accept)
            } else {
                Text(stringResource(R.string.household_expired), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = viewModel::newInvite, enabled = !busy, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_new_code)) }
            }
        }
        is PairingStep.ShowReply -> {
            Text(stringResource(R.string.household_reply_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.household_reply_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Qr(step.qr)
            CompareCode(step.code, busy, viewModel)
        }
        is PairingStep.CompareCode -> CompareCode(step.code, busy, viewModel)
    }
    // The code check has its own way out ("They don't match").
    if (step is PairingStep.ShowReply || step is PairingStep.CompareCode) return
    TextButton(onClick = viewModel::cancelPairing, modifier = Modifier.align(Alignment.CenterHorizontally), shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.household_cancel))
    }
}

@Composable
private fun Field(state: androidx.compose.foundation.text.input.TextFieldState, label: Int, placeholder: String? = null, supporting: Int? = null) {
    OutlinedTextField(
        state = state,
        label = { Text(stringResource(label)) },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supporting?.let { { Text(stringResource(it)) } },
        lineLimits = TextFieldLineLimits.SingleLine,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedField.shape
    )
}

/** An editable field that suggests matching IANA zones; [onZone] gets null while the text isn't a real zone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeZoneField(zone: String?, onZone: (String?) -> Unit) {
    val zones = remember { ZoneId.getAvailableZoneIds().sorted() }
    val query = rememberTextFieldState(zone.orEmpty())
    var expanded by remember { mutableStateOf(false) }
    val text = query.text.toString()
    LaunchedEffect(text) { onZone(text.takeIf { it in zones }) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            state = query,
            label = { Text(stringResource(R.string.household_time_zone_label)) },
            supportingText = { Text(stringResource(R.string.household_time_zone_hint)) },
            isError = text !in zones,
            lineLimits = TextFieldLineLimits.SingleLine,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
            shape = RoundedField.shape
        )
        val matches = zones.filter { it.contains(text.replace(' ', '_'), ignoreCase = true) }.take(MAX_ZONES)
        ExposedDropdownMenu(expanded = expanded && matches.isNotEmpty(), onDismissRequest = { expanded = false }, shape = MaterialTheme.shapes.large) {
            matches.forEach { z ->
                DropdownMenuItem(text = { Text(z) }, onClick = {
                    query.setTextAndPlaceCursorAtEnd(z)
                    expanded = false
                })
            }
        }
    }
}

/** Scan the partner's QR, or paste their code: the only way on a phone without a camera. */
@Composable
private fun CodeInput(enabled: Boolean, onCode: (String) -> Unit) {
    val prompt = stringResource(R.string.household_scan_prompt)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let(onCode) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val code = rememberTextFieldState()
    Button(
        onClick = {
            scanner.launch(
                ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(prompt).setBeepEnabled(false).setOrientationLocked(false)
            )
        },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shapes = ButtonDefaults.shapes()
    ) {
        Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.padding(end = Spacing.sm))
        Text(stringResource(R.string.household_scan_partner))
    }
    if (!typing) {
        OutlinedButton(onClick = { typing = true }, enabled = enabled, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.household_enter_code))
        }
        return
    }
    OutlinedTextField(
        state = code,
        label = { Text(stringResource(R.string.household_paste_label)) },
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedField.shape
    )
    FilledTonalButton(
        onClick = { onCode(code.text.toString()) },
        enabled = enabled && code.text.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
        shapes = ButtonDefaults.shapes()
    ) { Text(stringResource(R.string.household_continue)) }
}

/** A QR (black on white whatever the theme, so scanners read it) and its text to copy. */
@Composable
private fun ColumnScope.Qr(text: String) {
    // The full 4-module quiet zone: around it is the theme's surface, dark at night.
    val bitmap = remember(text) { UpiQr.encode(text, margin = 4) }
    val clipboard = LocalClipboard.current
    val clipLabel = stringResource(R.string.household_title)
    val scope = rememberCoroutineScope()
    var copied by remember(text) { mutableStateOf(false) }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = stringResource(R.string.household_qr_description),
        modifier = Modifier.fillMaxWidth(QR_WIDTH).aspectRatio(1f).align(Alignment.CenterHorizontally)
    )
    OutlinedButton(
        onClick = {
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, text))) }
            copied = true
        },
        modifier = Modifier.align(Alignment.CenterHorizontally),
        shapes = ButtonDefaults.shapes()
    ) {
        Icon(if (copied) Icons.Default.Check else Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.padding(end = Spacing.sm))
        Text(stringResource(if (copied) R.string.household_code_copied else R.string.household_copy_code))
    }
}

@Composable
private fun CompareCode(code: String, busy: Boolean, viewModel: HouseholdViewModel) {
    PennyWiseCardV2(modifier = Modifier.fillMaxWidth(), contentPadding = Dimensions.Padding.card) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.household_compare_title), style = MaterialTheme.typography.titleMedium)
            // Digits read left to right in every locale.
            Text("${code.take(3)} ${code.drop(3)}", style = MaterialTheme.typography.displayMedium.copy(textDirection = TextDirection.Ltr))
            Text(stringResource(R.string.household_compare_body), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Button(onClick = viewModel::codesMatch, enabled = !busy, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.household_codes_match))
            }
            OutlinedButton(onClick = viewModel::cancelPairing, enabled = !busy, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.household_codes_differ))
            }
        }
    }
}

@Composable
private fun Message(title: String, body: String) {
    PennyWiseCardV2(modifier = Modifier.fillMaxWidth(), contentPadding = Dimensions.Padding.card) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ColumnScope.Waiting(busy: Boolean, onCancel: () -> Unit) {
    LoadingIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
    Message(stringResource(R.string.household_waiting_title), stringResource(R.string.household_waiting_body))
    TextButton(onClick = onCancel, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally), shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.household_cancel))
    }
}

@Composable
private fun Ended(reason: HouseholdSyncStop, iLeft: Boolean, busy: Boolean, onRemove: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val title = when (reason) {
        HouseholdSyncStop.RESTORE -> R.string.household_ended_restore
        HouseholdSyncStop.IDENTITY -> R.string.household_ended_identity
        HouseholdSyncStop.FORK -> R.string.household_ended_fork
        HouseholdSyncStop.ENDED -> if (iLeft) R.string.household_ended_left else R.string.household_ended_partner
    }
    Message(stringResource(title), stringResource(R.string.household_ended_body))
    OutlinedButton(onClick = { confirm = true }, enabled = !busy, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.household_remove))
    }
    if (confirm) {
        ConfirmDialog(R.string.household_remove_confirm_title, R.string.household_remove_confirm_body, R.string.household_remove, onDismiss = { confirm = false }) {
            confirm = false
            onRemove()
        }
    }
}

@Composable
private fun Active(
    state: HouseholdState,
    overview: HouseholdOverviewState,
    bills: HouseholdBillsState,
    settle: HouseholdSettleState,
    goals: HouseholdGoalsState,
    viewModel: HouseholdViewModel
) {
    val hh = state.household ?: return
    var confirmLeave by remember { mutableStateOf(false) }
    val partner = state.partner?.displayName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.household_partner_fallback)

    PennyWiseCardV2(modifier = Modifier.fillMaxWidth(), contentPadding = Dimensions.Padding.card) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(hh.name.ifEmpty { stringResource(R.string.household_title) }, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.household_with_partner, partner), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.household_time_zone_value, hh.timeZone), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                hh.lastReceivedAt?.let { stringResource(R.string.household_last_synced, DateUtils.getRelativeTimeSpanString(it).toString()) }
                    ?: stringResource(R.string.household_not_synced),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    HouseholdMonthSection(overview, state.paused, settle, viewModel)

    HouseholdBillsSection(bills, state.paused, overview.defaultCurrency, viewModel)

    HouseholdSettleSection(settle, state.paused, viewModel)

    HouseholdGoalsSection(goals, state.paused, overview.defaultCurrency, viewModel)

    SectionHeaderV2(title = stringResource(R.string.household_your_sharing), subtitle = stringResource(R.string.household_your_sharing_body))
    if (state.paused) {
        Text(stringResource(R.string.household_paused), style = MaterialTheme.typography.bodyLarge)
    } else {
        ConnectedChoiceRow(
            options = listOf(HouseholdSharingMode.SELECTED, HouseholdSharingMode.ONE_POT),
            selected = hh.sharingMode,
            onSelect = viewModel::setMode,
            label = { stringResource(if (it == HouseholdSharingMode.ONE_POT) R.string.household_mode_one_pot else R.string.household_mode_selected) }
        )
        Text(
            stringResource(if (hh.sharingMode == HouseholdSharingMode.ONE_POT) R.string.household_mode_one_pot_body else R.string.household_mode_selected_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.accounts.isEmpty()) {
            Text(stringResource(R.string.household_no_accounts), style = MaterialTheme.typography.bodyMedium)
        }
        GroupedList {
            state.accounts.forEachIndexed { i, share -> AccountRow(share, ListItemPosition.from(i, state.accounts.size), viewModel) }
        }
        Text(stringResource(R.string.household_delay_tip), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    GroupedList {
        PreferenceSwitch(
            title = stringResource(R.string.household_pause),
            subtitle = stringResource(R.string.household_pause_body),
            checked = state.paused,
            onCheckedChange = { if (it) viewModel.pause() else viewModel.resume() },
            position = ListItemPosition.Top
        )
        GroupedRow(position = ListItemPosition.Bottom, onClick = { confirmLeave = true }) {
            RowLabels(
                title = stringResource(R.string.household_leave),
                subtitle = stringResource(R.string.household_leave_body),
                titleColor = MaterialTheme.colorScheme.error
            )
        }
    }

    if (confirmLeave) {
        ConfirmDialog(R.string.household_leave_confirm_title, R.string.household_leave_confirm_body, R.string.household_leave, onDismiss = { confirmLeave = false }) {
            confirmLeave = false
            viewModel.leave()
        }
    }
}

@Composable
private fun AccountRow(share: AccountShare, position: ListItemPosition, viewModel: HouseholdViewModel) {
    val label = share.account.bankName.ifEmpty { stringResource(R.string.household_cash_account) }
    GroupedColumn(position = position) {
        // The whole row is the switch, so TalkBack reads the account with its state.
        Row(
            // Turned on, an account starts at "ask me" again, as it did the first time; the consent sheet says so.
            modifier = Modifier.toggleable(value = share.shared, role = Role.Switch) { viewModel.setShare(share, it, HouseholdShareDelay.ASK) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            RowLabels(title = AccountBalanceEntity.accountLabel(label, share.account.accountLast4))
            Switch(
                checked = share.shared,
                onCheckedChange = null,
                thumbContent = {
                    Icon(if (share.shared) Icons.Default.Check else Icons.Default.Close, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize))
                }
            )
        }
        if (share.shared) {
            ConnectedChoiceRow(
                options = DELAYS,
                selected = share.delay,
                onSelect = { viewModel.setShare(share, true, it) },
                label = { stringResource(it.label) }
            )
            Text(stringResource(share.delay.body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What a wider share sends, field by field, with a preview of my latest spending as the partner would see it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConsentSheet(prompt: BroadeningPrompt, onDismiss: () -> Unit, onConfirm: (FragmentActivity) -> Unit) {
    val activity = LocalActivity.current as? FragmentActivity
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimensions.Padding.dialog)
                .padding(bottom = Dimensions.Padding.dialog),
            verticalArrangement = Arrangement.spacedBy(Spacing.smd)
        ) {
            val title = when (val change = prompt.change) {
                is Broadening.Share -> stringResource(
                    R.string.household_consent_title_account,
                    AccountBalanceEntity.accountLabel(change.account.bankName.ifEmpty { stringResource(R.string.household_cash_account) }, change.account.accountLast4)
                )
                Broadening.OnePot -> stringResource(R.string.household_consent_title_all)
                Broadening.Resume -> stringResource(R.string.household_consent_title_resume)
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            (prompt.change as? Broadening.Share)?.let { Text(stringResource(it.delay.body), style = MaterialTheme.typography.bodyLarge) }
            Text(stringResource(R.string.household_consent_fields), style = MaterialTheme.typography.bodyLarge)
            listOf(
                R.string.household_consent_field_amount,
                R.string.household_consent_field_merchant,
                R.string.household_consent_field_category,
                R.string.household_consent_field_time
            ).forEach {
                Text("•  " + stringResource(it), style = MaterialTheme.typography.bodyLarge)
            }
            Text(stringResource(R.string.household_consent_never), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.household_consent_from_now), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.household_consent_recall), style = MaterialTheme.typography.bodyMedium)

            SectionHeaderV2(title = stringResource(R.string.household_preview_title))
            if (prompt.preview.isEmpty()) {
                Text(stringResource(R.string.household_preview_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            GroupedList {
                prompt.preview.forEachIndexed { i, row ->
                    GroupedRow(position = ListItemPosition.from(i, prompt.preview.size)) {
                        RowLabels(title = row.merchantName, subtitle = row.dateTime.format(AppDates.dateTimeFormatter()))
                        Text(CurrencyFormatter.formatCurrency(row.amount, row.currency), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_cancel)) }
                Button(onClick = { activity?.let(onConfirm) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_consent_confirm)) }
            }
        }
    }
}

@Composable
internal fun ConfirmDialog(title: Int, body: Int, confirm: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = { TextButton(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.household_cancel)) } }
    )
}

private val DELAYS = listOf(HouseholdShareDelay.NOW, HouseholdShareDelay.DELAY_15, HouseholdShareDelay.ASK)

private val HouseholdShareDelay.label get() = when (this) {
    HouseholdShareDelay.NOW -> R.string.household_delay_now
    HouseholdShareDelay.DELAY_15 -> R.string.household_delay_15
    HouseholdShareDelay.ASK -> R.string.household_delay_ask
}

private val HouseholdShareDelay.body get() = when (this) {
    HouseholdShareDelay.NOW -> R.string.household_delay_now_body
    HouseholdShareDelay.DELAY_15 -> R.string.household_delay_15_body
    HouseholdShareDelay.ASK -> R.string.household_delay_ask_body
}

private const val MAX_ZONES = 30

/** The QR takes most of the width; its own white margin keeps it scannable on a dark page. */
private const val QR_WIDTH = 0.8f
