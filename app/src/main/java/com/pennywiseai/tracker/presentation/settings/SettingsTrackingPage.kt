package com.pennywiseai.tracker.presentation.settings

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.email.GmailSync
import com.pennywiseai.tracker.navigation.BackgroundAccess
import com.pennywiseai.tracker.navigation.SmsCheckup
import com.pennywiseai.tracker.navigation.UnrecognizedSms
import com.pennywiseai.tracker.presentation.permission.PermissionViewModel
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.FormSheetLabel
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AppDates
import com.pennywiseai.tracker.utils.toUtcMillis
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// ── Automatic tracking ──

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrackingPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    permissionViewModel: PermissionViewModel = hiltViewModel(),
    trackedAppsViewModel: TrackedAppsViewModel = hiltViewModel(),
    backgroundAccessViewModel: BackgroundAccessViewModel = hiltViewModel(),
    gmailViewModel: GmailViewModel = hiltViewModel(),
    smsCheckupViewModel: SmsCheckupViewModel = hiltViewModel(),
) {
    val smsScanMonths by settingsViewModel.smsScanMonths.collectAsStateWithLifecycle(initialValue = 3)
    val smsScanAllTime by settingsViewModel.smsScanAllTime.collectAsStateWithLifecycle(initialValue = false)
    val smsScanUseCustomDate by settingsViewModel.smsScanUseCustomDate.collectAsStateWithLifecycle(initialValue = false)
    val smsScanCustomDate by settingsViewModel.smsScanCustomDate.collectAsStateWithLifecycle(initialValue = null)
    val hideBankSmsAlerts by settingsViewModel.hideBankSmsAlerts.collectAsStateWithLifecycle(initialValue = false)
    val trackedApps by trackedAppsViewModel.tracked.collectAsStateWithLifecycle()
    val permissionUiState by permissionViewModel.uiState.collectAsStateWithLifecycle()
    val hasNotificationAccess = permissionUiState.hasNotificationAccess
    var showSmsScanSheet by remember { mutableStateOf(false) }
    var showSmsScanDatePicker by remember { mutableStateOf(false) }
    var customDatePicked by remember { mutableStateOf(false) }
    var showTrackedAppsDialog by remember { mutableStateOf(false) }
    val notificationAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        permissionViewModel.refreshNotificationAccess()
    }
    val backgroundAccess by backgroundAccessViewModel.state.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        backgroundAccessViewModel.refresh()
        onPauseOrDispose {}
    }
    // Without SMS access there's no tracking to protect, so nothing to nag about.
    val backgroundStepsLeft = backgroundAccess?.stepsLeft?.takeIf { it > 0 && permissionUiState.hasPermission }

    // A fix that is still open leads the page. Once it is done, the row stays
    // at the bottom so the SMS and bank groups stay in reading order.
    if (backgroundStepsLeft != null) {
        BackgroundAccessRow(backgroundStepsLeft) { onNavigate(BackgroundAccess) }
    }

    // Without SMS access nothing on this page works, so say so first and offer the fix.
    val smsAccess = com.pennywiseai.tracker.ui.components.rememberSmsAccess(onGranted = {
        smsCheckupViewModel.onSmsAccessGranted()
        permissionViewModel.refreshNotificationAccess()
    })
    if (!smsAccess.granted) {
        SettingsGroup {
            SettingsNavItem(
                icon = Icons.Default.Sms,
                title = stringResource(R.string.sms_checkup_sms_title),
                subtitle = stringResource(R.string.sms_checkup_sms_why),
                onClick = smsAccess.request,
                position = ListItemPosition.Single,
                trailingText = stringResource(
                    if (smsAccess.blocked) R.string.background_access_open_settings else R.string.background_access_allow
                ),
                problem = true,
            )
        }
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_sms))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Troubleshoot,
            title = stringResource(R.string.sms_checkup_title),
            subtitle = stringResource(R.string.sms_checkup_settings_subtitle),
            onClick = { onNavigate(SmsCheckup) },
            position = ListItemPosition.Top
        )
        SettingsNavItem(
            icon = Icons.Default.CalendarMonth,
            title = stringResource(R.string.settings_sms_scan_title),
            subtitle = when {
                smsScanAllTime -> stringResource(R.string.settings_sms_scan_subtitle_all_time)
                smsScanUseCustomDate -> {
                    val formattedDate = smsScanCustomDate?.let { formatSmsScanCustomDate(it) }
                    if (formattedDate != null) {
                        stringResource(R.string.settings_sms_scan_subtitle_from_date, formattedDate)
                    } else {
                        stringResource(R.string.settings_sms_scan_subtitle_custom)
                    }
                }
                else -> pluralStringResource(R.plurals.settings_sms_scan_subtitle_months, smsScanMonths, smsScanMonths)
            },
            onClick = { showSmsScanSheet = true },
            position = ListItemPosition.Middle,
            trailingText = when {
                smsScanAllTime -> stringResource(R.string.settings_sms_scan_all_time)
                smsScanUseCustomDate -> smsScanCustomDate?.let { formatSmsScanCustomDateShort(it) }
                    ?: stringResource(R.string.settings_sms_scan_custom_short)
                else -> pluralStringResource(R.plurals.settings_sms_scan_months_short, smsScanMonths, smsScanMonths)
            }
        )
        SettingsNavItem(
            icon = Icons.Default.Sms,
            title = stringResource(R.string.settings_unrecognized_sms_title),
            subtitle = stringResource(R.string.settings_unrecognized_sms_subtitle),
            onClick = { onNavigate(UnrecognizedSms) },
            position = ListItemPosition.Bottom
        )
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_app_notifications))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Notifications,
            title = stringResource(R.string.settings_notification_access_title),
            subtitle = if (hasNotificationAccess) stringResource(R.string.settings_notification_access_enabled) else stringResource(R.string.settings_notification_access_disabled),
            onClick = { notificationAccessLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            position = ListItemPosition.Top,
            trailingText = if (hasNotificationAccess) stringResource(R.string.settings_notification_access_on) else stringResource(R.string.settings_notification_access_off)
        )
        SettingsSwitchRow(
            icon = Icons.Default.NotificationsOff,
            title = stringResource(R.string.settings_hide_sms_alerts_title),
            subtitle = stringResource(
                if (hasNotificationAccess) R.string.settings_hide_sms_alerts_subtitle else R.string.settings_tracked_apps_enable_access
            ),
            checked = hideBankSmsAlerts && hasNotificationAccess,
            onCheckedChange = settingsViewModel::setHideBankSmsAlerts,
            position = ListItemPosition.Middle,
            enabled = hasNotificationAccess
        )
        SettingsNavItem(
            icon = Icons.Default.Apps,
            title = stringResource(R.string.settings_tracked_apps_title),
            subtitle = if (trackedApps.isEmpty()) stringResource(R.string.settings_tracked_apps_subtitle_none)
            else pluralStringResource(R.plurals.settings_tracked_apps_subtitle_count, trackedApps.size, trackedApps.size),
            onClick = { showTrackedAppsDialog = true },
            position = ListItemPosition.Bottom
        )
    }

    if (backgroundStepsLeft == null) {
        BackgroundAccessRow(stepsLeft = null) { onNavigate(BackgroundAccess) }
    }

    if (gmailViewModel.isAvailable) GmailSection(gmailViewModel)

    if (showTrackedAppsDialog) {
        TrackedAppsDialog(
            viewModel = trackedAppsViewModel,
            hasNotificationAccess = hasNotificationAccess,
            onEnableAccess = {
                notificationAccessLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            onDismiss = { showTrackedAppsDialog = false }
        )
    }

    if (showSmsScanSheet) {
        val customDate = smsScanCustomDate?.let { formatSmsScanCustomDate(it) }
        val monthly = !smsScanAllTime && !smsScanUseCustomDate
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_sms_scan_title),
            body = stringResource(R.string.settings_sms_scan_dialog_body),
            onDismiss = {
                showSmsScanSheet = false
                // Opened only once the sheet is gone: cancelling the picker reopens the sheet,
                // and a hide still running would close it again.
                if (customDatePicked) {
                    customDatePicked = false
                    showSmsScanDatePicker = true
                }
            },
            choices = buildList {
                add(
                    SettingsChoice(stringResource(R.string.settings_sms_scan_all_time), smsScanAllTime) {
                        settingsViewModel.updateSmsScanAllTime(true)
                    }
                )
                add(
                    SettingsChoice(
                        label = if (customDate != null) stringResource(R.string.settings_sms_scan_option_custom_with_date, customDate)
                        else stringResource(R.string.settings_sms_scan_option_custom),
                        selected = smsScanUseCustomDate && !smsScanAllTime,
                    ) { customDatePicked = true }
                )
                listOf(1, 2, 3, 6, 12, 24).forEach { months ->
                    add(
                        SettingsChoice(
                            label = if (months == 24) pluralStringResource(R.plurals.settings_sms_scan_option_years, 2, 2)
                            else pluralStringResource(R.plurals.settings_sms_scan_option_months, months, months),
                            selected = monthly && smsScanMonths == months,
                        ) {
                            settingsViewModel.updateSmsScanMonths(months)
                            settingsViewModel.updateSmsScanAllTime(false)
                        }
                    )
                }
            }
        )
    }

    if (showSmsScanDatePicker) {
        val todayMillis = LocalDate.now()
            .atStartOfDay(java.time.ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
        // The stored date is local midnight; the picker wants UTC midnight of that day.
        val initialSelectedDateMillis = smsScanCustomDate
            ?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toUtcMillis() }
            ?: LocalDate.now()
                .minusMonths(3)
                .atStartOfDay(java.time.ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialSelectedDateMillis,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    return utcTimeMillis <= todayMillis
                }
            }
        )

        // Cancelling/dismissing the picker returns to the scan-period choices rather than
        // silently dropping the user back to the page (they came here to change the period).
        fun reopenScanSheet() {
            showSmsScanDatePicker = false
            showSmsScanSheet = true
        }

        DatePickerDialog(
            onDismissRequest = { reopenScanSheet() },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            settingsViewModel.updateSmsScanCustomDate(millis)
                        }
                        showSmsScanDatePicker = false
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { reopenScanSheet() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@Composable
private fun BackgroundAccessRow(stepsLeft: Int?, onClick: () -> Unit) {
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.BatteryChargingFull,
            title = stringResource(R.string.background_access_title),
            subtitle = stringResource(R.string.background_access_settings_subtitle),
            onClick = onClick,
            position = ListItemPosition.Single,
            trailingText = stepsLeft?.let {
                pluralStringResource(R.plurals.background_access_settings_left, it, it)
            },
        )
    }
}

private fun formatSmsScanCustomDate(dateMillis: Long): String {
    return java.time.Instant.ofEpochMilli(dateMillis)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
        .format(AppDates.dateFormatter())
}

private fun formatSmsScanCustomDateShort(dateMillis: Long): String {
    return java.time.Instant.ofEpochMilli(dateMillis)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
        .format(AppDates.dayMonthFormatter())
}

@Composable
private fun GmailSection(viewModel: GmailViewModel) {
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val customSenders by viewModel.customSenders.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val fromEmail by viewModel.emailTransactions.collectAsStateWithLifecycle()
    var explain by remember { mutableStateOf(false) }
    var showSenders by remember { mutableStateOf(false) }
    var askRange by remember { mutableStateOf(false) }
    var enterPassword by rememberSaveable { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { if (it.resultCode == android.app.Activity.RESULT_OK) viewModel.connect() }
    LaunchedEffect(viewModel) { viewModel.rangeRequests.collect { askRange = true } }
    LaunchedEffect(viewModel) {
        viewModel.consentRequests.collect {
            consentLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(it).build())
        }
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_email))
    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.Email,
            title = stringResource(R.string.settings_gmail_alerts_title),
            subtitle = if (enabled) gmailStatusText(progress, status, fromEmail) else stringResource(R.string.settings_gmail_alerts_subtitle),
            checked = enabled,
            onCheckedChange = { on ->
                when {
                    on -> explain = true
                    viewModel.usesAppPassword -> confirmOff = true
                    else -> viewModel.disconnect()
                }
            },
            position = ListItemPosition.Top
        )
        if (enabled && status?.needsReconnect == true) {
            SettingsNavItem(
                icon = Icons.Default.Refresh,
                title = stringResource(R.string.gmail_reconnect),
                subtitle = stringResource(R.string.gmail_reconnect_subtitle),
                onClick = { enterPassword = true },
                position = ListItemPosition.Middle
            )
        } else if (enabled) {
            SettingsNavItem(
                icon = Icons.Default.Refresh,
                title = stringResource(R.string.gmail_check_now),
                subtitle = stringResource(R.string.gmail_check_now_subtitle),
                onClick = { viewModel.checkNow() },
                position = ListItemPosition.Middle
            )
        }
        SettingsNavItem(
            icon = Icons.Default.AlternateEmail,
            title = stringResource(R.string.gmail_senders_title),
            subtitle = stringResource(R.string.gmail_senders_subtitle),
            onClick = { showSenders = true },
            position = ListItemPosition.Bottom,
            trailingText = (viewModel.builtInSenders.size + customSenders.size).toString()
        )
    }
    if (enterPassword) AppPasswordSheet(viewModel, status?.account.orEmpty()) { enterPassword = false }
    if (confirmOff) GmailOffSheet(onDismiss = { confirmOff = false }) { confirmOff = false; viewModel.disconnect() }
    // Backing out here drops an app password that was just saved: it isn't kept for a mailbox nobody reads.
    if (askRange) GmailRangeSheet(onDismiss = { askRange = false; if (viewModel.usesAppPassword) viewModel.disconnect() }) { days -> askRange = false; viewModel.start(days) }
    if (showSenders) GmailSendersSheet(viewModel, customSenders) { showSenders = false }

    if (explain) {
        PennyWiseFormSheet(
            onDismissRequest = { explain = false },
            title = stringResource(R.string.gmail_connect_title),
            actions = {
                FormSheetButtons(
                    dismissText = stringResource(android.R.string.cancel),
                    confirmText = stringResource(R.string.gmail_connect_confirm),
                    onConfirm = { explain = false; if (viewModel.usesAppPassword) enterPassword = true else viewModel.connect() }
                )
            }
        ) {
            Text(stringResource(if (viewModel.usesAppPassword) R.string.gmail_app_password_body else R.string.gmail_connect_body))
        }
    }
}

/** After access is granted: how far back the first check reads. Nothing is read until the user picks. */
@Composable
private fun GmailRangeSheet(onDismiss: () -> Unit, onStart: (Int) -> Unit) {
    val options = listOf(
        0 to R.string.gmail_range_new,
        30 to R.string.gmail_range_month,
        90 to R.string.gmail_range_quarter,
        365 to R.string.gmail_range_year,
    )
    var days by remember { mutableStateOf(90) }
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.gmail_range_title),
        subtitle = stringResource(R.string.gmail_range_body),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(android.R.string.cancel),
                confirmText = stringResource(R.string.gmail_range_start),
                onConfirm = { onStart(days) }
            )
        }
    ) {
        Column(Modifier.selectableGroup()) {
            options.forEach { (value, label) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    modifier = Modifier.fillMaxWidth()
                        .selectable(selected = days == value, role = Role.RadioButton) { days = value }
                        .padding(vertical = Spacing.sm)
                ) {
                    RadioButton(selected = days == value, onClick = null)
                    Text(stringResource(label))
                }
            }
        }
    }
}

/** What the email reader is doing: reading now, how the last check went, or that the first one is coming. */
@Composable
private fun gmailStatusText(progress: GmailSync.Progress?, status: GmailSync.Status?, fromEmail: Int): String {
    progress?.let { return stringResource(R.string.gmail_status_reading, it.done, it.total) }
    val checkedAt = status?.checkedAt ?: return stringResource(R.string.gmail_status_waiting)
    val time = java.time.Instant.ofEpochMilli(checkedAt).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.SHORT))
    val line = status.error?.let { stringResource(R.string.gmail_status_failed, time, it) }
        ?: pluralStringResource(R.plurals.gmail_status_done, fromEmail, time, fromEmail)
    val skipped = if (status.unverified > 0) pluralStringResource(R.plurals.gmail_status_unverified, status.unverified, status.unverified) else null
    return listOfNotNull(status.account?.takeIf { it.isNotEmpty() }, line, skipped).joinToString("\n")
}

/** Every address PennyWise reads mail from: the banks it knows, then the user's own, which they can add and remove. */
@Composable
private fun GmailSendersSheet(viewModel: GmailViewModel, custom: List<String>, onDismiss: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val add: () -> Unit = { scope.launch { if (viewModel.addSender(input)) input = "" else invalid = true } }
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.gmail_senders_title),
        subtitle = stringResource(R.string.gmail_senders_body),
        actions = {
            Button(onClick = { dismiss() }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.gmail_senders_done))
            }
        }
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; invalid = false },
            label = { Text(stringResource(R.string.gmail_senders_add_hint)) },
            singleLine = true,
            isError = invalid,
            supportingText = if (invalid) { { Text(stringResource(R.string.gmail_senders_invalid)) } } else null,
            shape = RoundedField.shape,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Email,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (input.isNotBlank()) add() }),
            trailingIcon = {
                IconButton(enabled = input.isNotBlank(), onClick = add, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.gmail_senders_add))
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (custom.isNotEmpty()) {
            FormSheetLabel(stringResource(R.string.gmail_senders_yours))
            custom.forEach { sender ->
                key(sender) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(sender, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        IconButton(onClick = { viewModel.removeSender(sender) }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.gmail_senders_remove, sender))
                        }
                    }
                }
            }
        }
        FormSheetLabel(stringResource(R.string.gmail_senders_builtin))
        viewModel.builtInSenders.forEach { (bank, bankDomains) ->
            Column {
                Text(bank, style = MaterialTheme.typography.bodyLarge)
                Text(
                    bankDomains.joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
