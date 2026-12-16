@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.pennywiseai.tracker.presentation.settings.backup

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pennywiseai.tracker.backup.model.*
import com.pennywiseai.tracker.backup.scheduler.BackupScheduleManager
import com.pennywiseai.tracker.backup.scheduler.CronParser
import com.pennywiseai.tracker.ui.components.PennyWiseScaffold
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.findFragmentActivity
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun BackupProfilesScreen(
    onNavigateBack: () -> Unit,
    viewModel: BackupProfilesViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val activity = remember(context) { (context as? androidx.fragment.app.FragmentActivity) ?: context.findFragmentActivity() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isPro by viewModel.isProEntitled.collectAsStateWithLifecycle()
    val isIncomeHiddenByDefault by viewModel.isIncomeHiddenByDefault.collectAsStateWithLifecycle(false)
    val isLocked = AmountPrivacy.isDataProtectedAndLocked(isIncomeHiddenByDefault)
    var showUpgradeSheet by remember { mutableStateOf(false) }
    var profileToDelete by remember { mutableStateOf<BackupProfile?>(null) }

    LaunchedEffect(Unit) {
        if (AmountPrivacy.isDataProtectedAndLocked(isIncomeHiddenByDefault)) {
            activity?.let { act ->
                val authCall = if (!isIncomeHiddenByDefault) {
                    viewModel.appAuthManager::authenticateDeviceCredential
                } else {
                    viewModel.appAuthManager::authenticate
                }
                authCall(
                    act,
                    "Unlock Backup Profiles",
                    "Authenticate to view and manage backup profiles",
                    "",
                    {
                        AmountPrivacy.unlockAll()
                    },
                    {}, {}, {},
                    {
                        AmountPrivacy.unlockAll()
                    }
                )
            }
        }
    }

    val back: () -> Unit = {
        if (state.editingProfile != null) {
            viewModel.closeEditor()
        } else {
            onNavigateBack()
        }
    }

    BackHandler(state.editingProfile != null, onBack = back)

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }

    profileToDelete?.let { profile ->
        AlertDialog(
            onDismissRequest = { profileToDelete = null },
            title = { Text("Delete Backup Profile") },
            text = { Text("Are you sure you want to delete \"${profile.name}\"? Scheduled backups for this profile will be cancelled.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteProfile(profile.id)
                        profileToDelete = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { profileToDelete = null }) {
                    Text("Cancel", maxLines = 1, softWrap = false)
                }
            }
        )
    }

    PennyWiseScaffold(
        title = "",
        navigationIcon = {
            IconButton(onClick = back) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        }
    ) { padding ->
        if (isLocked) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f), androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(36.dp)
                    )
                }
                Spacer(modifier = Modifier.height(Spacing.md))
                Text(
                    text = "Backup Profiles Locked",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(Spacing.xs))
                Text(
                    text = "Authentication is required to view, edit, or create automated backup profiles.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(Spacing.lg))
                Button(
                    onClick = {
                        activity?.let { act ->
                            val authCall = if (!isIncomeHiddenByDefault) {
                                viewModel.appAuthManager::authenticateDeviceCredential
                            } else {
                                viewModel.appAuthManager::authenticate
                            }
                            authCall(
                                act,
                                "Unlock Backup Profiles",
                                "Authenticate to view and manage backup profiles",
                                "",
                                {
                                    AmountPrivacy.unlockAll()
                                },
                                {}, {}, {},
                                {
                                    AmountPrivacy.unlockAll()
                                }
                            )
                        }
                    }
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null)
                    Spacer(modifier = Modifier.width(Spacing.xs))
                    Text("Unlock Backup Profiles", maxLines = 1, softWrap = false)
                }
            }
        } else if (state.editingProfile != null) {
            BackupProfileEditor(
                profile = state.editingProfile!!,
                isNew = state.isEditingNew,
                isGoogleDriveConnected = state.isGoogleDriveConnected,
                isImapModeActive = state.isImapModeActive,
                googleDriveEmail = state.googleDriveEmail,
                onSave = { updated -> viewModel.saveProfile(updated) },
                onCancel = { viewModel.closeEditor() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
                contentPadding = PaddingValues(vertical = Spacing.md)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(
                            text = "Backup Profiles",
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Configure automated schedules, destinations (local storage or Google Drive), formats, and encryption.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (!isPro) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(Spacing.md),
                                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Text(
                                    "Unlock Pro for Automated Backups",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    "Automated scheduled backups to Google Drive and local storage are part of Autocent Pro.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Button(onClick = { showUpgradeSheet = true }) {
                                    Text("Upgrade to Pro")
                                }
                            }
                        }
                    }
                }

                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Active Profiles (${state.profiles.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            FilledTonalButton(
                                onClick = {
                                    if (isPro) {
                                        viewModel.openEditor(null)
                                    } else {
                                        showUpgradeSheet = true
                                    }
                                }
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.xs))
                                Text("New Profile", maxLines = 1, softWrap = false)
                            }
                        }

                        if (state.profiles.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { viewModel.runAllProfilesNow() },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.xs))
                                Text("Run All", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                if (state.profiles.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(Spacing.lg),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Icon(
                                    Icons.Default.Backup,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(48.dp)
                                )
                                Text(
                                    "No backup profiles yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Create a profile to schedule regular backups to Google Drive or your chosen local folder.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(state.profiles, key = { it.id }) { profile ->
                        BackupProfileCard(
                            profile = profile,
                            googleDriveEmail = state.googleDriveEmail,
                            onToggleEnabled = { enabled -> viewModel.toggleProfile(profile, enabled) },
                            onEdit = { viewModel.openEditor(profile) },
                            onDelete = { profileToDelete = profile },
                            onRunNow = { viewModel.runProfileNow(profile.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BackupProfileCard(
    profile: BackupProfile,
    googleDriveEmail: String?,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRunNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onEdit() },
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // Header Row: Name + Enable Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = describeFormat(profile),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Switch(
                    checked = profile.isEnabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            HorizontalDivider()

            // Details: Schedule, Destination, Retention
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Schedule,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(Spacing.xs))
                Text(
                    text = describeSchedule(profile.scheduleConfig),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(
                verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val destIcon = when (profile.destination) {
                        is BackupDestination.LocalFolder -> Icons.Default.Folder
                        is BackupDestination.GoogleDrive -> Icons.Default.Cloud
                    }
                    Icon(
                        destIcon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = describeDestination(profile.destination, googleDriveEmail),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = "• Keep last ${profile.retentionCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Next run
            if (profile.isEnabled) {
                val nextTrigger = BackupScheduleManager.computeNextTrigger(profile.scheduleConfig)
                val formattedNext = nextTrigger.format(DateTimeFormatter.ofPattern("MMM dd, yyyy HH:mm"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Update,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = "Next run: $formattedNext",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Status Badge
            StatusBadge(
                status = profile.lastRunStatus,
                timestamp = profile.lastRunTimestamp,
                errorMessage = profile.lastErrorMessage
            )

            // Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRunNow,
                    enabled = profile.lastRunStatus != RunStatus.RUNNING,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("Run Now", maxLines = 1, softWrap = false)
                }

                Row {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit Profile", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete Profile", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
fun StatusBadge(
    status: RunStatus,
    timestamp: Long?,
    errorMessage: String?,
    modifier: Modifier = Modifier
) {
    val bg: Color
    val contentColor: Color
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    val text: String

    when (status) {
        RunStatus.IDLE -> {
            bg = MaterialTheme.colorScheme.surfaceVariant
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            icon = Icons.Default.Info
            text = "Status: Idle (Not run yet)"
        }
        RunStatus.RUNNING -> {
            bg = MaterialTheme.colorScheme.primaryContainer
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            icon = Icons.Default.Sync
            text = "Backup in progress..."
        }
        RunStatus.SUCCESS -> {
            bg = Color(0xFFE8F5E9)
            contentColor = Color(0xFF2E7D32)
            icon = Icons.Default.CheckCircle
            val timeStr = timestamp?.let {
                Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM dd, yyyy HH:mm"))
            } ?: "Recently"
            text = "Last backup successful: $timeStr"
        }
        RunStatus.RETRYING -> {
            bg = Color(0xFFFFF3E0)
            contentColor = Color(0xFFE65100)
            icon = Icons.Default.Warning
            text = "Retrying after error: ${errorMessage ?: "Unknown error"}"
        }
        RunStatus.FAILED -> {
            bg = MaterialTheme.colorScheme.errorContainer
            contentColor = MaterialTheme.colorScheme.onErrorContainer
            icon = Icons.Default.Error
            text = "Failed: ${errorMessage ?: "Unknown error"}"
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = Spacing.sm, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = contentColor)
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = contentColor,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun BackupProfileEditor(
    profile: BackupProfile,
    isNew: Boolean,
    isGoogleDriveConnected: Boolean,
    isImapModeActive: Boolean = false,
    googleDriveEmail: String?,
    onSave: (BackupProfile) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(if (isNew) "" else profile.name) }
    var scheduleType by remember {
        mutableStateOf(
            when (profile.scheduleConfig) {
                is ScheduleConfig.Daily -> "Daily"
                is ScheduleConfig.Weekly -> "Weekly"
                is ScheduleConfig.Monthly -> "Monthly"
                is ScheduleConfig.Quarterly -> "Quarterly"
                is ScheduleConfig.Cron -> "Cron"
            }
        )
    }

    val initialHour = (profile.scheduleConfig as? ScheduleConfig.Daily)?.hour
        ?: (profile.scheduleConfig as? ScheduleConfig.Weekly)?.hour
        ?: (profile.scheduleConfig as? ScheduleConfig.Monthly)?.hour
        ?: (profile.scheduleConfig as? ScheduleConfig.Quarterly)?.hour
        ?: 2
    val initialMinute = (profile.scheduleConfig as? ScheduleConfig.Daily)?.minute
        ?: (profile.scheduleConfig as? ScheduleConfig.Weekly)?.minute
        ?: (profile.scheduleConfig as? ScheduleConfig.Monthly)?.minute
        ?: (profile.scheduleConfig as? ScheduleConfig.Quarterly)?.minute
        ?: 0

    var hourText by remember { mutableStateOf(if (isNew) "" else "%02d".format(initialHour)) }
    var minuteText by remember { mutableStateOf(if (isNew) "" else "%02d".format(initialMinute)) }

    var weeklyDayOfWeek by remember {
        mutableStateOf(
            (profile.scheduleConfig as? ScheduleConfig.Weekly)?.dayOfWeek ?: 7
        )
    }
    var monthlyDayOfMonthText by remember {
        mutableStateOf(
            if (isNew) "" else ((profile.scheduleConfig as? ScheduleConfig.Monthly)?.dayOfMonth?.toString() ?: "1")
        )
    }
    var monthlyIsLastDay by remember {
        mutableStateOf(
            (profile.scheduleConfig as? ScheduleConfig.Monthly)?.isLastDay ?: false
        )
    }
    var quarterlyMonthOfQuarter by remember {
        mutableStateOf(
            (profile.scheduleConfig as? ScheduleConfig.Quarterly)?.monthOfQuarter ?: 1
        )
    }
    var cronExpression by remember {
        mutableStateOf(
            if (isNew) "" else ((profile.scheduleConfig as? ScheduleConfig.Cron)?.expression ?: "0 2 * * 0")
        )
    }

    var destinationType by remember {
        mutableStateOf(
            if (profile.destination is BackupDestination.GoogleDrive) "GoogleDrive" else "LocalFolder"
        )
    }
    var localTreeUri by remember {
        mutableStateOf(
            (profile.destination as? BackupDestination.LocalFolder)?.treeUri ?: ""
        )
    }
    var driveFolderName by remember {
        mutableStateOf(
            (profile.destination as? BackupDestination.GoogleDrive)?.folderName ?: com.pennywiseai.tracker.core.Constants.Brand.DRIVE_BACKUP_FOLDER
        )
    }

    var format by remember { mutableStateOf(profile.format) }
    var encryptionType by remember {
        mutableStateOf(
            when (profile.encryption) {
                is BackupEncryptionConfig.None -> "None"
                is BackupEncryptionConfig.PennyWisePassphrase -> "PennyWisePassphrase"
                is BackupEncryptionConfig.GpgPassphrase -> "GpgPassphrase"
            }
        )
    }
    var customPassphrase by remember {
        mutableStateOf(
            when (val enc = profile.encryption) {
                is BackupEncryptionConfig.PennyWisePassphrase -> enc.customPassphrase ?: ""
                is BackupEncryptionConfig.GpgPassphrase -> enc.passphrase
                else -> ""
            }
        )
    }

    var retentionCountText by remember {
        mutableStateOf(
            if (isNew) "" else profile.retentionCount.toString()
        )
    }
    var includeReceipts by remember { mutableStateOf(profile.includeReceipts) }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {
                // Ignore permission caching error
            }
            localTreeUri = uri.toString()
        }
    }

    val cronValidation = remember(cronExpression) { CronParser.validate(cronExpression) }

    LazyColumn(
        modifier = modifier
            .imePadding()
            .padding(horizontal = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
        contentPadding = PaddingValues(vertical = Spacing.md)
    ) {
        item {
            Text(
                text = if (isNew) "New Backup Profile" else "Edit Backup Profile",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
        }

        // Section: Basic Info
        item {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Profile Name") },
                placeholder = { Text("e.g. Daily Google Drive") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }

        // Section: Schedule
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text("Schedule Type", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        listOf("Daily", "Weekly", "Monthly", "Quarterly", "Cron").forEach { type ->
                            FilterChip(
                                selected = scheduleType == type,
                                onClick = { scheduleType = type },
                                label = { Text(type, maxLines = 1, softWrap = false) }
                            )
                        }
                    }

                    when (scheduleType) {
                        "Weekly" -> {
                            Text("Day of Week", style = MaterialTheme.typography.bodyMedium)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                listOf("Mon" to 1, "Tue" to 2, "Wed" to 3, "Thu" to 4, "Fri" to 5, "Sat" to 6, "Sun" to 7).forEach { (label, dow) ->
                                    FilterChip(
                                        selected = weeklyDayOfWeek == dow,
                                        onClick = { weeklyDayOfWeek = dow },
                                        label = { Text(label, maxLines = 1, softWrap = false) }
                                    )
                                }
                            }
                        }
                        "Monthly" -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = monthlyIsLastDay,
                                    onCheckedChange = { monthlyIsLastDay = it }
                                )
                                Text("Run on the last day of each month")
                            }
                            if (!monthlyIsLastDay) {
                                OutlinedTextField(
                                    value = monthlyDayOfMonthText,
                                    onValueChange = { input ->
                                        if (input.isEmpty()) {
                                            monthlyDayOfMonthText = ""
                                        } else if (input.all { it.isDigit() }) {
                                            val digits = input.take(2)
                                            val num = digits.toIntOrNull()
                                            monthlyDayOfMonthText = when {
                                                num == null -> ""
                                                num > 28 -> "28"
                                                num == 0 && digits.length > 1 -> "1"
                                                else -> digits
                                            }
                                        }
                                    },
                                    label = { Text("Day of Month (1-28)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        "Quarterly" -> {
                            Text("Month of Quarter", style = MaterialTheme.typography.bodyMedium)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                listOf("1st (Jan/Apr/Jul/Oct)" to 1, "2nd (Feb/May/Aug/Nov)" to 2, "3rd (Mar/Jun/Sep/Dec)" to 3).forEach { (label, moq) ->
                                    FilterChip(
                                        selected = quarterlyMonthOfQuarter == moq,
                                        onClick = { quarterlyMonthOfQuarter = moq },
                                        label = { Text(label, maxLines = 1, softWrap = false) }
                                    )
                                }
                            }
                        }
                        "Cron" -> {
                            OutlinedTextField(
                                value = cronExpression,
                                onValueChange = { cronExpression = it },
                                label = { Text("5-part Cron Expression") },
                                placeholder = { Text("minute hour day-of-month month day-of-week") },
                                isError = cronValidation != null,
                                minLines = 2,
                                maxLines = 3,
                                singleLine = false,
                                supportingText = {
                                    val err = cronValidation
                                    if (err != null) {
                                        Text(text = err, color = MaterialTheme.colorScheme.error)
                                    } else {
                                        Text(text = "Valid cron: minute hour day-of-month month day-of-week")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (scheduleType != "Cron") {
                        Text("Execution Time", style = MaterialTheme.typography.bodyMedium)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = hourText,
                                onValueChange = { input ->
                                    if (input.isEmpty()) {
                                        hourText = ""
                                    } else if (input.all { it.isDigit() }) {
                                        val digits = input.take(2)
                                        val num = digits.toIntOrNull()
                                        hourText = when {
                                            num == null -> ""
                                            num > 23 -> "23"
                                            else -> digits
                                        }
                                    }
                                },
                                label = { Text("Hour (0-23)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            Text(":")
                            OutlinedTextField(
                                value = minuteText,
                                onValueChange = { input ->
                                    if (input.isEmpty()) {
                                        minuteText = ""
                                    } else if (input.all { it.isDigit() }) {
                                        val digits = input.take(2)
                                        val num = digits.toIntOrNull()
                                        minuteText = when {
                                            num == null -> ""
                                            num > 59 -> "59"
                                            else -> digits
                                        }
                                    }
                                },
                                label = { Text("Minute (0-59)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Section: Destination
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text("Destination", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        FilterChip(
                            selected = destinationType == "LocalFolder",
                            onClick = { destinationType = "LocalFolder" },
                            label = { Text("Local Folder", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                        FilterChip(
                            selected = destinationType == "GoogleDrive",
                            onClick = { destinationType = "GoogleDrive" },
                            label = { Text("Google Drive", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }

                    if (destinationType == "LocalFolder") {
                        if (localTreeUri.isNotBlank()) {
                            Text("Folder selected", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        } else {
                            Text("No folder selected", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Button(onClick = { folderPicker.launch(null) }) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(Spacing.xs))
                            Text(if (localTreeUri.isNotBlank()) "Change Folder" else "Select Folder")
                        }
                    } else {
                        if (isGoogleDriveConnected) {
                            Text(
                                "Connected to Google Drive (${googleDriveEmail ?: "Account linked"})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Text(
                                "Google Drive is not connected. Connect your Google account under 'Automatic Backup' on the Data & Backup screen.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        OutlinedTextField(
                            value = driveFolderName,
                            onValueChange = { driveFolderName = it },
                            label = { Text("Drive Folder Name") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Section: Format & Encryption
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text("Backup Format", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        FilterChip(
                            selected = format == BackupFormat.PENNYWISE_JSON,
                            onClick = {
                                format = BackupFormat.PENNYWISE_JSON
                                if (encryptionType == "GpgPassphrase") encryptionType = "None"
                            },
                            label = { Text("Autocent (.autocent)", maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = format == BackupFormat.BEANCOUNT,
                            onClick = {
                                format = BackupFormat.BEANCOUNT
                                if (encryptionType == "PennyWisePassphrase") encryptionType = "None"
                            },
                            label = { Text("Beancount (.bean)", maxLines = 1, softWrap = false) }
                        )
                    }

                    HorizontalDivider()

                    Text("Encryption", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (format == BackupFormat.PENNYWISE_JSON) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            FilterChip(
                                selected = encryptionType == "None",
                                onClick = { encryptionType = "None" },
                                label = { Text("Unencrypted", maxLines = 1, softWrap = false) }
                            )
                            FilterChip(
                                selected = encryptionType == "PennyWisePassphrase",
                                onClick = { encryptionType = "PennyWisePassphrase" },
                                label = { Text("Passphrase Protected (AES-256)", maxLines = 1, softWrap = false) }
                            )
                        }
                        if (encryptionType == "PennyWisePassphrase") {
                            OutlinedTextField(
                                value = customPassphrase,
                                onValueChange = { customPassphrase = it },
                                label = { Text("Passphrase (leave blank to use app default)") },
                                placeholder = { Text("Custom passphrase") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = includeReceipts,
                                onCheckedChange = { includeReceipts = it }
                            )
                            Text("Include receipt photos in backup")
                        }
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            FilterChip(
                                selected = encryptionType == "None",
                                onClick = { encryptionType = "None" },
                                label = { Text("Plain (.bean)", maxLines = 1, softWrap = false) }
                            )
                            FilterChip(
                                selected = encryptionType == "GpgPassphrase",
                                onClick = { encryptionType = "GpgPassphrase" },
                                label = { Text("OpenPGP Encrypted (.bean.gpg)", maxLines = 1, softWrap = false) }
                            )
                        }
                        if (encryptionType == "GpgPassphrase") {
                            OutlinedTextField(
                                value = customPassphrase,
                                onValueChange = { customPassphrase = it },
                                label = { Text("GPG Symmetric Passphrase") },
                                placeholder = { Text("Passphrase (decryptable via gpg -d)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        // Section: Retention
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text("Retention Policy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Automatically keep the most recent N backups and prune older ones.")
                    OutlinedTextField(
                        value = retentionCountText,
                        onValueChange = { input ->
                            if (input.isEmpty()) {
                                retentionCountText = ""
                            } else if (input.all { it.isDigit() }) {
                                val digits = input.take(2)
                                val num = digits.toIntOrNull()
                                retentionCountText = when {
                                    num == null -> ""
                                    num > 50 -> "50"
                                    num == 0 && digits.length > 1 -> "1"
                                    else -> digits
                                }
                            }
                        },
                        label = { Text("Backups to keep (1 - 50)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Action Buttons
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Cancel", maxLines = 1, softWrap = false)
                }

                Button(
                    onClick = {
                        val parsedHour = hourText.toIntOrNull()?.coerceIn(0, 23) ?: 2
                        val parsedMinute = minuteText.toIntOrNull()?.coerceIn(0, 59) ?: 0
                        val parsedRetention = retentionCountText.toIntOrNull()?.coerceIn(1, 50) ?: 5
                        val parsedDom = monthlyDayOfMonthText.toIntOrNull()?.coerceIn(1, 28) ?: 1

                        val scheduleConfig = when (scheduleType) {
                            "Weekly" -> ScheduleConfig.Weekly(dayOfWeek = weeklyDayOfWeek, hour = parsedHour, minute = parsedMinute)
                            "Monthly" -> ScheduleConfig.Monthly(dayOfMonth = parsedDom, isLastDay = monthlyIsLastDay, hour = parsedHour, minute = parsedMinute)
                            "Quarterly" -> ScheduleConfig.Quarterly(monthOfQuarter = quarterlyMonthOfQuarter, dayOfMonth = 1, hour = parsedHour, minute = parsedMinute)
                            "Cron" -> ScheduleConfig.Cron(expression = cronExpression.ifBlank { "0 2 * * 0" })
                            else -> ScheduleConfig.Daily(hour = parsedHour, minute = parsedMinute)
                        }

                        val destination = when (destinationType) {
                            "GoogleDrive" -> BackupDestination.GoogleDrive(
                                accountEmail = googleDriveEmail,
                                folderName = driveFolderName.ifBlank { com.pennywiseai.tracker.core.Constants.Brand.DRIVE_BACKUP_FOLDER }
                            )
                            else -> BackupDestination.LocalFolder(treeUri = localTreeUri)
                        }

                        val encryption = when (encryptionType) {
                            "PennyWisePassphrase" -> BackupEncryptionConfig.PennyWisePassphrase(
                                customPassphrase = customPassphrase.ifBlank { null }
                            )
                            "GpgPassphrase" -> BackupEncryptionConfig.GpgPassphrase(
                                passphrase = customPassphrase
                            )
                            else -> BackupEncryptionConfig.None
                        }

                        val updated = profile.copy(
                            name = name.ifBlank { "Backup Profile" },
                            scheduleConfig = scheduleConfig,
                            destination = destination,
                            format = format,
                            encryption = encryption,
                            retentionCount = parsedRetention,
                            includeReceipts = if (format == BackupFormat.PENNYWISE_JSON) includeReceipts else false
                        )

                        onSave(updated)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save Profile", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

private fun describeSchedule(config: ScheduleConfig): String {
    return when (config) {
        is ScheduleConfig.Daily -> "Daily at %02d:%02d".format(config.hour, config.minute)
        is ScheduleConfig.Weekly -> {
            val dayName = when (config.dayOfWeek) {
                1 -> "Monday"
                2 -> "Tuesday"
                3 -> "Wednesday"
                4 -> "Thursday"
                5 -> "Friday"
                6 -> "Saturday"
                else -> "Sunday"
            }
            "Weekly on $dayName at %02d:%02d".format(config.hour, config.minute)
        }
        is ScheduleConfig.Monthly -> {
            if (config.isLastDay) {
                "Monthly on the last day at %02d:%02d".format(config.hour, config.minute)
            } else {
                "Monthly on day ${config.dayOfMonth} at %02d:%02d".format(config.hour, config.minute)
            }
        }
        is ScheduleConfig.Quarterly -> {
            val monthOrd = when (config.monthOfQuarter) {
                1 -> "1st"
                2 -> "2nd"
                else -> "3rd"
            }
            "Quarterly ($monthOrd mo, day ${config.dayOfMonth}) at %02d:%02d".format(config.hour, config.minute)
        }
        is ScheduleConfig.Cron -> "Cron: ${config.expression}"
    }
}

private fun describeDestination(dest: BackupDestination, googleDriveEmail: String?): String {
    return when (dest) {
        is BackupDestination.LocalFolder -> if (dest.treeUri.isNotBlank()) "Local Storage" else "Local Storage (No folder set)"
        is BackupDestination.GoogleDrive -> if (!dest.accountEmail.isNullOrBlank() || !googleDriveEmail.isNullOrBlank()) {
            "Google Drive (${dest.accountEmail ?: googleDriveEmail})"
        } else {
            "Google Drive (Not connected)"
        }
    }
}

private fun describeFormat(profile: BackupProfile): String {
    return when (profile.format) {
        BackupFormat.PENNYWISE_JSON -> {
            when (profile.encryption) {
                is BackupEncryptionConfig.PennyWisePassphrase -> "Autocent (.autocent) • Encrypted"
                else -> "Autocent (.autocent) • Plain"
            }
        }
        BackupFormat.BEANCOUNT -> {
            when (profile.encryption) {
                is BackupEncryptionConfig.GpgPassphrase -> "Beancount (.bean.gpg) • OpenPGP"
                else -> "Beancount (.bean) • Plain"
            }
        }
    }
}
