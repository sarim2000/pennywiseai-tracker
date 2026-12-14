package com.pennywiseai.tracker.presentation.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.smsimport.LastScanStatus
import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import com.pennywiseai.tracker.domain.smsimport.SmsScanRecord
import com.pennywiseai.tracker.presentation.permission.PermissionViewModel
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.ui.components.cards.GroupedColumn
import com.pennywiseai.tracker.ui.components.cards.GroupedList
import com.pennywiseai.tracker.ui.components.cards.IconTile
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.ui.theme.success
import com.pennywiseai.tracker.ui.theme.warning
import com.pennywiseai.tracker.utils.findFragmentActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.text.NumberFormat

/** One place that answers "why didn't my transaction show up?" across SMS and Email. */
@Composable
fun SmsCheckupScreen(
    onNavigateBack: () -> Unit,
    onOpenUnrecognized: () -> Unit,
    onOpenEmailSync: () -> Unit = {},
    viewModel: SmsCheckupViewModel = hiltViewModel(),
    permissionViewModel: PermissionViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val permissions by permissionViewModel.uiState.collectAsStateWithLifecycle()

    var hasReadSms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasReceiveSms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDeniedOnce by rememberSaveable { mutableStateOf(false) }

    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val hadSms = hasReadSms && hasReceiveSms
        hasReadSms = result[Manifest.permission.READ_SMS] ?: hasReadSms
        hasReceiveSms = result[Manifest.permission.RECEIVE_SMS] ?: hasReceiveSms
        if (hasReadSms && hasReceiveSms) {
            permissionDeniedOnce = false
            if (!hadSms) viewModel.onSmsAccessGranted()
        } else {
            permissionDeniedOnce = true
        }
    }

    val notificationAccessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        permissionViewModel.refreshNotificationAccess()
    }

    LifecycleResumeEffect(Unit) {
        val hadSms = hasReadSms && hasReceiveSms
        hasReadSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        hasReceiveSms = ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        if (hasReadSms && hasReceiveSms) {
            permissionDeniedOnce = false
            if (!hadSms) viewModel.onSmsAccessGranted()
        }
        permissionViewModel.refreshNotificationAccess()
        onPauseOrDispose { }
    }

    val now by remember { minuteTicks() }.collectAsStateWithLifecycle(System.currentTimeMillis())

    PennyWiseScaffold(
        title = stringResource(R.string.sms_checkup_title),
        navigationIcon = {
            IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
            }
        }
    ) { innerPadding ->
        val scan = state ?: return@PennyWiseScaffold
        val smsOk = hasReadSms && hasReceiveSms
        val emailAccessOk = scan.emailTrackingEnabled && scan.emailConnected
        val emailNeedsAttention = scan.emailTrackingEnabled && (!scan.emailConnected || scan.emailStatus.needsAttention)
        val issues = listOf(!smsOk, scan.status.needsAttention, emailNeedsAttention).count { it }

        val requestSmsAccess: () -> Unit = {
            if (permissionDeniedOnce) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                )
            } else {
                smsPermissionLauncher.launch(
                    arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                text = if (issues == 0) {
                    stringResource(R.string.sms_checkup_all_good)
                } else {
                    pluralStringResource(R.plurals.sms_checkup_needs_attention, issues, issues)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SectionHeaderV2(title = stringResource(R.string.sms_checkup_section_access))
            val accessSteps = listOf(
                CheckupStep(
                    title = stringResource(R.string.sms_checkup_sms_title),
                    done = smsOk,
                    why = stringResource(R.string.sms_checkup_sms_why),
                    actionLabel = stringResource(
                        if (permissionDeniedOnce) R.string.sms_checkup_open_settings else R.string.sms_checkup_allow
                    ),
                    onAction = requestSmsAccess
                ),
                CheckupStep(
                    title = stringResource(R.string.sms_checkup_notifications_title),
                    done = permissions.hasNotificationAccess,
                    why = stringResource(R.string.sms_checkup_notifications_why),
                    actionLabel = stringResource(R.string.sms_checkup_turn_on),
                    onAction = {
                        notificationAccessLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    optional = true
                ),
                CheckupStep(
                    title = stringResource(R.string.sms_checkup_email_title),
                    done = emailAccessOk,
                    why = stringResource(
                        if (scan.emailTrackingEnabled) R.string.sms_checkup_email_why_connect
                        else R.string.sms_checkup_email_why_optional
                    ),
                    actionLabel = stringResource(R.string.sms_checkup_email_action),
                    onAction = onOpenEmailSync,
                    optional = !scan.emailTrackingEnabled
                )
            )
            GroupedList {
                accessSteps.forEachIndexed { index, step ->
                    CheckupRow(step, ListItemPosition.from(index, accessSteps.size))
                }
            }

            SectionHeaderV2(title = stringResource(R.string.sms_checkup_section_scan))
            LastScanCard(
                channelLabel = stringResource(R.string.sms_checkup_channel_sms),
                channelIcon = Icons.Default.Sms,
                status = scan.status,
                record = scan.record,
                lastLiveAt = scan.lastLiveSmsAt,
                liveAtRes = R.string.sms_checkup_live_sms,
                neverBody = stringResource(R.string.sms_checkup_scan_never_body),
                needsAccessBody = if (permissionDeniedOnce) {
                    stringResource(
                        R.string.sms_checkup_scan_needs_access_settings,
                        stringResource(R.string.sms_checkup_open_settings)
                    )
                } else {
                    stringResource(R.string.sms_checkup_scan_needs_access)
                },
                now = now,
                canScan = hasReadSms,
                isEmail = false,
                onRescan = {
                    val act = context.findFragmentActivity()
                    viewModel.rescanWithAuth(act)
                }
            )
            LastScanCard(
                channelLabel = stringResource(R.string.sms_checkup_channel_email),
                channelIcon = Icons.Default.Email,
                status = scan.emailStatus,
                record = scan.emailRecord,
                lastLiveAt = scan.lastLiveEmailAt,
                liveAtRes = R.string.sms_checkup_live_email,
                neverBody = stringResource(R.string.sms_checkup_email_scan_never_body),
                needsAccessBody = stringResource(
                    R.string.sms_checkup_email_needs_access,
                    stringResource(R.string.sms_checkup_email_action)
                ),
                now = now,
                canScan = emailAccessOk,
                isEmail = true,
                onRescan = viewModel::scanEmailIncremental
            )

            SectionHeaderV2(title = stringResource(R.string.sms_checkup_section_not_imported))
            NotImportedCard(scan.notImported, onOpenUnrecognized)
        }
    }
}

private data class CheckupStep(
    val title: String,
    val done: Boolean,
    val why: String,
    val actionLabel: String,
    val onAction: () -> Unit,
    val optional: Boolean = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckupRow(step: CheckupStep, position: ListItemPosition) {
    val statusColor = when {
        step.done -> MaterialTheme.colorScheme.success
        step.optional -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.warning
    }
    GroupedColumn(position = position) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.smd),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconTile(
                icon = when {
                    step.done -> Icons.Default.Check
                    step.optional -> Icons.Default.MoreHoriz
                    else -> Icons.Default.PriorityHigh
                },
                containerColor = statusColor.copy(alpha = 0.15f),
                contentColor = statusColor,
                contentDescription = stringResource(
                    when {
                        step.done -> R.string.sms_checkup_status_done
                        step.optional -> R.string.sms_checkup_status_optional
                        else -> R.string.sms_checkup_status_needed
                    }
                )
            )
            Text(
                text = step.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }
        if (!step.done) {
            Text(
                text = step.why,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = step.onAction, shapes = ButtonDefaults.shapes()) {
                    Text(step.actionLabel)
                }
            }
        }
    }
}

@Composable
private fun LastScanCard(
    channelLabel: String,
    channelIcon: ImageVector,
    status: LastScanStatus,
    record: SmsScanRecord?,
    lastLiveAt: Long?,
    liveAtRes: Int,
    neverBody: String,
    needsAccessBody: String,
    now: Long,
    canScan: Boolean,
    isEmail: Boolean,
    onRescan: () -> Unit
) {
    val ended = record?.finishedAt?.let { relativeTime(it, now) }.orEmpty()
    val (icon, color) = when {
        status == LastScanStatus.SUCCEEDED -> Icons.Default.Check to MaterialTheme.colorScheme.success
        status == LastScanStatus.RUNNING -> Icons.Default.Sync to MaterialTheme.colorScheme.primary
        status.needsAttention -> Icons.Default.PriorityHigh to MaterialTheme.colorScheme.warning
        else -> Icons.Default.Sync to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val title = when (status) {
        LastScanStatus.NEVER -> stringResource(R.string.sms_checkup_scan_never)
        LastScanStatus.RUNNING -> stringResource(R.string.sms_checkup_scan_running)
        LastScanStatus.SUCCEEDED -> stringResource(R.string.sms_checkup_scan_succeeded, ended)
        LastScanStatus.SAVE_FAILED -> stringResource(R.string.sms_checkup_scan_save_failed, ended)
        LastScanStatus.FAILED -> stringResource(R.string.sms_checkup_scan_failed, ended)
        LastScanStatus.CANCELLED -> stringResource(R.string.sms_checkup_scan_cancelled, ended)
        LastScanStatus.INTERRUPTED -> stringResource(R.string.sms_checkup_scan_interrupted)
    }
    val counts = record?.counts?.takeIf { it.examined > 0 && status != LastScanStatus.RUNNING }
    val lines = buildList {
        when {
            status == LastScanStatus.NEVER -> add(neverBody)
            status.endedEarly -> add(stringResource(R.string.sms_checkup_scan_ended_early_body))
            status == LastScanStatus.SAVE_FAILED -> record?.counts?.failed?.let { failed ->
                add(pluralStringResource(R.plurals.sms_checkup_scan_save_failed_body, failed, formatCount(failed)))
            }
        }
        if (status.needsAttention || status == LastScanStatus.RUNNING) {
            record?.lastSucceededAt?.let { add(stringResource(R.string.sms_checkup_last_success, relativeTime(it, now))) }
        }
        if (counts != null) add(scanSummary(counts, stoppedEarly = status.endedEarly))
        lastLiveAt?.let { add(stringResource(liveAtRes, relativeTime(it, now))) }
        if (!canScan) {
            add(needsAccessBody)
        }
    }
    var showDetails by rememberSaveable(channelLabel) { mutableStateOf(false) }

    GroupedColumn(position = ListItemPosition.Single) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = channelIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(Dimensions.Icon.small)
            )
            Text(
                text = channelLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        StatusHeader(icon, color, title)
        lines.forEach { line ->
            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (counts != null && showDetails) CountDetails(counts, hideSpecialWhenZero = isEmail)
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onRescan,
                enabled = canScan && status != LastScanStatus.RUNNING,
                shapes = ButtonDefaults.shapes()
            ) {
                Text(
                    stringResource(
                        if (status == LastScanStatus.NEVER) R.string.sms_checkup_scan_now else R.string.sms_checkup_scan_again
                    )
                )
            }
            if (counts != null) {
                TextButton(onClick = { showDetails = !showDetails }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(if (showDetails) R.string.sms_checkup_hide_details else R.string.sms_checkup_show_details))
                }
            }
        }
    }
}

@Composable
private fun scanSummary(counts: SmsScanCounts, stoppedEarly: Boolean): String {
    val res = when {
        stoppedEarly && counts.duplicates > 0 -> R.plurals.sms_checkup_scan_summary_stopped_existing
        stoppedEarly -> R.plurals.sms_checkup_scan_summary_stopped
        counts.duplicates > 0 -> R.plurals.sms_checkup_scan_summary_existing
        else -> R.plurals.sms_checkup_scan_summary
    }
    return pluralStringResource(
        res,
        counts.examined,
        formatCount(counts.examined),
        formatCount(counts.saved),
        formatCount(counts.duplicates)
    )
}

@Composable
private fun CountDetails(counts: SmsScanCounts, hideSpecialWhenZero: Boolean = false) {
    val rows = listOfNotNull(
        R.string.sms_checkup_count_saved to counts.saved,
        R.string.sms_checkup_count_duplicates to counts.duplicates,
        R.string.sms_checkup_count_excluded to counts.excluded,
        R.string.sms_checkup_count_unrecognised to counts.unrecognised,
        (R.string.sms_checkup_count_special to counts.special).takeIf { !hideSpecialWhenZero || counts.special > 0 },
        R.string.sms_checkup_count_discarded to counts.discarded,
        (R.string.sms_checkup_count_failed to counts.failed).takeIf { counts.failed > 0 },
        (R.string.sms_checkup_count_not_read to counts.notRead).takeIf { counts.notRead > 0 },
    )
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        rows.forEach { (label, value) ->
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    formatCount(value),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun NotImportedCard(notImported: NotImported, onReview: () -> Unit) {
    GroupedColumn(position = ListItemPosition.Single) {
        when (notImported) {
            is NotImported.Waiting -> {
                StatusHeader(
                    Icons.Default.Inbox,
                    MaterialTheme.colorScheme.warning,
                    pluralStringResource(R.plurals.sms_checkup_not_imported_title, notImported.count, notImported.count)
                )
                Text(
                    stringResource(R.string.sms_checkup_not_imported_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = onReview, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.sms_checkup_review))
                }
            }
            NotImported.NoneWaiting -> {
                StatusHeader(
                    Icons.Default.Check,
                    MaterialTheme.colorScheme.success,
                    stringResource(R.string.sms_checkup_not_imported_none)
                )
                Text(
                    stringResource(R.string.sms_checkup_not_imported_none_waiting_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            NotImported.AllRead -> StatusHeader(
                Icons.Default.Check,
                MaterialTheme.colorScheme.success,
                stringResource(R.string.sms_checkup_not_imported_none)
            )
        }
    }
}

@Composable
private fun StatusHeader(icon: ImageVector, color: Color, title: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Spacing.smd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(icon = icon, containerColor = color.copy(alpha = 0.15f), contentColor = color)
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun minuteTicks(): Flow<Long> = flow {
    while (true) {
        emit(System.currentTimeMillis())
        delay(DateUtils.MINUTE_IN_MILLIS)
    }
}

@Composable
private fun relativeTime(millis: Long, now: Long): String {
    return if (now - millis < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.sms_checkup_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(millis, now, DateUtils.MINUTE_IN_MILLIS).toString()
    }
}

private fun formatCount(value: Int): String = NumberFormat.getIntegerInstance().format(value)
