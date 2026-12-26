package com.pennywiseai.tracker.presentation.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.backup.BackupCrypto
import com.pennywiseai.tracker.data.backup.FolderBackupPassphrase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.presentation.applock.AppLockViewModel
import com.pennywiseai.tracker.presentation.common.ExportTransactionsDialog
import com.pennywiseai.tracker.presentation.paywall.UpgradeSheet
import com.pennywiseai.tracker.ui.ShakeToHideViewModel
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.ui.animations.pwCollapse
import com.pennywiseai.tracker.ui.animations.pwExpand
import com.pennywiseai.tracker.ui.components.FormSheetButtons
import com.pennywiseai.tracker.ui.components.PennyWiseFormSheet
import com.pennywiseai.tracker.ui.components.RoundedField
import com.pennywiseai.tracker.ui.components.cards.ListItemPosition
import com.pennywiseai.tracker.ui.components.cards.SectionHeaderV2
import com.pennywiseai.tracker.ui.components.rememberSetAmountsHidden
import com.pennywiseai.tracker.ui.text.rememberSyncedTextFieldState
import com.pennywiseai.tracker.ui.text.withCommittedText
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.AppDates
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// ── Security ──

@Composable
internal fun SecurityPage(
    appLockViewModel: AppLockViewModel = hiltViewModel(),
    shakeToHideViewModel: ShakeToHideViewModel = hiltViewModel(),
) {
    val appLockUiState by appLockViewModel.uiState.collectAsStateWithLifecycle()
    val shakeToHideEnabled by shakeToHideViewModel.enabled.collectAsStateWithLifecycle()
    val hideWidgetAmounts by appLockViewModel.hideWidgetAmounts.collectAsStateWithLifecycle()
    var showTimeoutSheet by remember { mutableStateOf(false) }
    val setAmountsHidden = rememberSetAmountsHidden()

    SettingsGroup {
        SettingsSwitchRow(
            icon = Icons.Default.Lock,
            title = stringResource(R.string.settings_app_lock_title),
            subtitle = if (appLockUiState.canUseBiometric) {
                stringResource(R.string.settings_app_lock_subtitle)
            } else {
                appLockUiState.biometricCapability.errorMessageRes?.let { stringResource(it) }.orEmpty()
            },
            checked = appLockUiState.isLockEnabled,
            onCheckedChange = { appLockViewModel.setAppLockEnabled(it) },
            // Turning it off always works, even after the screen lock was removed.
            enabled = appLockUiState.canUseBiometric || appLockUiState.isLockEnabled,
            position = ListItemPosition.Top
        )
        AnimatedVisibility(visible = appLockUiState.isLockEnabled, enter = pwExpand(), exit = pwCollapse()) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.Layout.groupedListGap)) {
                SettingsNavItem(
                    icon = Icons.Default.Timer,
                    title = stringResource(R.string.settings_lock_timeout_title),
                    subtitle = when (appLockUiState.timeoutMinutes) {
                        0 -> stringResource(R.string.settings_lock_timeout_immediately_subtitle)
                        else -> pluralStringResource(
                            R.plurals.settings_lock_timeout_after_minutes,
                            appLockUiState.timeoutMinutes,
                            appLockUiState.timeoutMinutes
                        )
                    },
                    onClick = { showTimeoutSheet = true },
                    position = ListItemPosition.Middle
                )
                SettingsSwitchRow(
                    icon = Icons.Default.Widgets,
                    title = stringResource(R.string.settings_hide_widget_amounts_title),
                    subtitle = stringResource(R.string.settings_hide_widget_amounts_subtitle),
                    checked = hideWidgetAmounts,
                    onCheckedChange = { appLockViewModel.setHideWidgetAmounts(it) },
                    position = ListItemPosition.Middle
                )
            }
        }
        // The same saved choice as the eyes and the shake.
        SettingsSwitchRow(
            icon = Icons.Default.VisibilityOff,
            title = stringResource(R.string.amounts_hide),
            subtitle = stringResource(R.string.settings_hide_amounts_subtitle),
            checked = AmountPrivacy.hidden,
            onCheckedChange = setAmountsHidden,
            position = ListItemPosition.Middle
        )
        SettingsSwitchRow(
            icon = Icons.Default.Vibration,
            title = stringResource(R.string.settings_shake_to_hide_title),
            subtitle = stringResource(R.string.settings_shake_to_hide_subtitle),
            checked = shakeToHideEnabled,
            onCheckedChange = { shakeToHideViewModel.setEnabled(it) },
            position = ListItemPosition.Bottom
        )
    }

    if (showTimeoutSheet) {
        SettingsChoiceSheet(
            title = stringResource(R.string.settings_lock_timeout_title),
            body = stringResource(R.string.settings_lock_timeout_dialog_body),
            onDismiss = { showTimeoutSheet = false },
            choices = listOf(0, 1, 5, 15).map { minutes ->
                SettingsChoice(
                    label = if (minutes == 0) stringResource(R.string.settings_lock_timeout_option_immediately)
                    else pluralStringResource(R.plurals.settings_lock_timeout_option_minutes, minutes, minutes),
                    selected = appLockUiState.timeoutMinutes == minutes,
                ) { appLockViewModel.setTimeoutMinutes(minutes) }
            }
        )
    }
}

// ── Data Management ──

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DataPage(
    onNavigate: (NavKey) -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val csvScope = rememberCoroutineScope()
    var csvExportRows by remember { mutableStateOf<List<TransactionEntity>?>(null) }
    csvExportRows?.let { ExportTransactionsDialog(transactions = it, onDismiss = { csvExportRows = null }) }
    val isProEntitled by settingsViewModel.isProEntitled.collectAsStateWithLifecycle()
    val importExportMessage by settingsViewModel.importExportMessage.collectAsStateWithLifecycle()
    val exportedBackupFile by settingsViewModel.exportedBackupFile.collectAsStateWithLifecycle()
    val exportChoicePending by settingsViewModel.exportChoicePending.collectAsStateWithLifecycle()
    val exportSkippedReceipts by settingsViewModel.exportSkippedReceipts.collectAsStateWithLifecycle()
    val exportedBackupEncrypted by settingsViewModel.exportedBackupEncrypted.collectAsStateWithLifecycle()
    val isExportingBackup by settingsViewModel.isExportingBackup.collectAsStateWithLifecycle()
    val isRestoringBackup by settingsViewModel.isRestoringBackup.collectAsStateWithLifecycle()
    val deleteAllTransactionsCount by settingsViewModel.deleteAllTransactionsCount.collectAsStateWithLifecycle()
    val isDeletingAllTransactions by settingsViewModel.isDeletingAllTransactions.collectAsStateWithLifecycle()
    val deleteAllTransactionsResult by settingsViewModel.deleteAllTransactionsResult.collectAsStateWithLifecycle()
    val scheduledFolderBackupEnabled by settingsViewModel.scheduledFolderBackupEnabled.collectAsStateWithLifecycle(initialValue = false)
    val scheduledFolderBackupLastTimestamp by settingsViewModel.scheduledFolderBackupLastTimestamp.collectAsStateWithLifecycle(initialValue = null)
    val scheduledFolderBackupLastSkippedReceipts by settingsViewModel.scheduledFolderBackupLastSkippedReceipts.collectAsStateWithLifecycle(initialValue = 0)
    val exportIncludeReceipts by settingsViewModel.exportIncludeReceipts.collectAsStateWithLifecycle(initialValue = true)
    val folderBackupIncludeReceipts by settingsViewModel.folderBackupIncludeReceipts.collectAsStateWithLifecycle(initialValue = false)
    val requestFolderPicker by settingsViewModel.requestFolderPicker.collectAsStateWithLifecycle()
    var showUpgradeSheet by remember { mutableStateOf(false) }
    var showEncryptedExportDialog by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    val folderBackupEncryption by settingsViewModel.folderBackupEncryption.collectAsStateWithLifecycle()
    val savingFolderBackupPassphrase by settingsViewModel.savingFolderBackupPassphrase.collectAsStateWithLifecycle()
    var showFolderPassphraseDialog by remember { mutableStateOf(false) }
    var showFolderEncryptionOffDialog by remember { mutableStateOf(false) }
    val backupPassphrasePrompt by settingsViewModel.backupPassphrasePrompt.collectAsStateWithLifecycle()

    // File picker for import
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            uri?.let {
                settingsViewModel.importBackup(it)
            }
        }
    )

    // File picker for CSV transaction import
    val csvImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            uri?.let {
                settingsViewModel.importCsv(it)
            }
        }
    )

    // File saver for export. Saves the export whose dialog the user picked "Save" in.
    var saveExportPath by rememberSaveable { mutableStateOf<String?>(null) }
    val exportSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
        onResult = { uri ->
            uri?.let {
                settingsViewModel.saveBackupToFile(it, saveExportPath)
            }
            saveExportPath = null
        }
    )

    val backupFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
        onResult = { uri ->
            uri?.let { settingsViewModel.onBackupFolderSelected(it) }
        }
    )

    LaunchedEffect(requestFolderPicker) {
        if (requestFolderPicker) {
            backupFolderLauncher.launch(null)
            settingsViewModel.onFolderPickerLaunched()
        }
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_backup))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.Upload,
            title = stringResource(R.string.settings_export_data_title),
            subtitle = if (isExportingBackup) {
                stringResource(R.string.settings_export_running_subtitle)
            } else {
                stringResource(R.string.settings_export_data_subtitle)
            },
            onClick = { settingsViewModel.exportBackup() },
            position = ListItemPosition.Top,
            // One export at a time, plain or encrypted: a second would replace the file the first offers.
            enabled = !isExportingBackup
        )
        SettingsNavItem(
            icon = Icons.Default.Lock,
            title = stringResource(R.string.settings_export_encrypted_title),
            subtitle = if (isExportingBackup) {
                stringResource(R.string.settings_export_running_subtitle)
            } else {
                stringResource(R.string.settings_export_encrypted_subtitle)
            },
            onClick = { showEncryptedExportDialog = true },
            position = ListItemPosition.Middle,
            enabled = !isExportingBackup
        )
        SettingsSwitchRow(
            icon = Icons.Default.Receipt,
            title = stringResource(R.string.settings_export_include_receipts_title),
            subtitle = stringResource(R.string.settings_export_include_receipts_subtitle),
            checked = exportIncludeReceipts,
            onCheckedChange = { settingsViewModel.setExportIncludeReceipts(it) },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.TableChart,
            title = stringResource(R.string.settings_export_csv_title),
            subtitle = stringResource(R.string.settings_export_csv_subtitle),
            onClick = { csvScope.launch { csvExportRows = settingsViewModel.loadAllTransactionsForCsv() } },
            position = ListItemPosition.Middle
        )
        SettingsNavItem(
            icon = Icons.Default.Download,
            title = stringResource(R.string.settings_import_data_title),
            subtitle = if (isRestoringBackup) {
                stringResource(R.string.settings_import_running_subtitle)
            } else {
                stringResource(R.string.settings_import_data_subtitle)
            },
            onClick = { confirmRestore = true },
            position = ListItemPosition.Bottom,
            // One restore at a time: an older one finishing late would replace a newer pick's prompt.
            enabled = !isRestoringBackup
        )
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_auto_backup))
    // Encryption can be chosen before backups are turned on, so the first one isn't written plain.
    val showFolderEncryption = scheduledFolderBackupEnabled || isProEntitled
    val folderPassphraseLocked = showFolderEncryption && folderBackupEncryption == FolderBackupPassphrase.Status.LOCKED
    val autoBackupRows = 1 +
        (if (scheduledFolderBackupEnabled) 3 else 0) +
        (if (showFolderEncryption) 1 else 0) +
        (if (folderPassphraseLocked) 1 else 0)
    SettingsGroup {
        // Counted from zero each time the group composes: it can recompose without the page.
        var autoBackupRow = 0
        SettingsSwitchRow(
            icon = Icons.Default.Backup,
            title = stringResource(R.string.settings_folder_backup_title),
            subtitle = if (scheduledFolderBackupEnabled) {
                stringResource(R.string.settings_folder_backup_subtitle_enabled)
            } else if (!isProEntitled) {
                stringResource(R.string.settings_folder_backup_subtitle_pro)
            } else {
                stringResource(R.string.settings_folder_backup_subtitle_disabled)
            },
            checked = scheduledFolderBackupEnabled,
            // Scheduling daily backups is a Pro feature. Turning it ON while
            // free routes to the paywall; turning it OFF is always allowed so
            // a lapsed/downgraded user can still stop scheduled backups.
            onCheckedChange = { enabled ->
                if (enabled && !isProEntitled) {
                    showUpgradeSheet = true
                } else {
                    settingsViewModel.setScheduledFolderBackupEnabled(enabled)
                }
            },
            position = ListItemPosition.from(autoBackupRow++, autoBackupRows),
            // A passphrase being saved comes first, so the first backup isn't written plain.
            enabled = !savingFolderBackupPassphrase,
            disabledIsProblem = false
        )
        if (scheduledFolderBackupEnabled) {
            SettingsNavItem(
                icon = Icons.Default.SaveAlt,
                title = stringResource(R.string.settings_backup_now_title),
                subtitle = scheduledFolderBackupLastTimestamp?.let { timestamp ->
                    val formatted = java.time.Instant.ofEpochMilli(timestamp)
                        .atZone(java.time.ZoneId.systemDefault())
                        .format(AppDates.dateTimeFormatter())
                    if (scheduledFolderBackupLastSkippedReceipts > 0) {
                        pluralStringResource(
                            R.plurals.settings_backup_now_last_backup_skipped_receipts,
                            scheduledFolderBackupLastSkippedReceipts,
                            formatted,
                            scheduledFolderBackupLastSkippedReceipts
                        )
                    } else {
                        stringResource(R.string.settings_backup_now_last_backup, formatted)
                    }
                } ?: stringResource(R.string.settings_backup_now_subtitle),
                onClick = { settingsViewModel.backupToFolderNow() },
                position = ListItemPosition.from(autoBackupRow++, autoBackupRows),
                enabled = !savingFolderBackupPassphrase
            )
            SettingsSwitchRow(
                icon = Icons.Default.Receipt,
                title = stringResource(R.string.settings_folder_backup_include_receipts_title),
                subtitle = stringResource(R.string.settings_folder_backup_include_receipts_subtitle),
                checked = folderBackupIncludeReceipts,
                onCheckedChange = { settingsViewModel.setFolderBackupIncludeReceipts(it) },
                position = ListItemPosition.from(autoBackupRow++, autoBackupRows)
            )
        }
        if (showFolderEncryption) {
            SettingsSwitchRow(
                icon = Icons.Default.Lock,
                title = stringResource(R.string.settings_folder_backup_encrypt_title),
                subtitle = stringResource(
                    when {
                        savingFolderBackupPassphrase -> R.string.settings_folder_backup_encryption_saving
                        folderBackupEncryption == FolderBackupPassphrase.Status.ON -> R.string.settings_folder_backup_encrypt_subtitle_on
                        folderBackupEncryption == FolderBackupPassphrase.Status.LOCKED -> R.string.settings_folder_backup_encrypt_subtitle_locked
                        else -> R.string.settings_folder_backup_encrypt_subtitle_off
                    }
                ),
                checked = folderBackupEncryption.let { it != null && it != FolderBackupPassphrase.Status.OFF },
                onCheckedChange = { encrypt ->
                    if (encrypt) showFolderPassphraseDialog = true else showFolderEncryptionOffDialog = true
                },
                position = ListItemPosition.from(autoBackupRow++, autoBackupRows),
                // Not before the stored setting is read (the switch would show a guess), nor mid-save.
                enabled = folderBackupEncryption != null && !savingFolderBackupPassphrase,
                disabledIsProblem = false
            )
            // Backups stop rather than go out plain: say so until the passphrase is entered again.
            if (folderPassphraseLocked) {
                SettingsNavItem(
                    icon = Icons.Default.Warning,
                    title = stringResource(R.string.settings_folder_backup_passphrase_locked_title),
                    subtitle = stringResource(R.string.settings_folder_backup_passphrase_locked_subtitle),
                    onClick = { showFolderPassphraseDialog = true },
                    position = ListItemPosition.from(autoBackupRow++, autoBackupRows),
                    problem = true,
                    enabled = !savingFolderBackupPassphrase
                )
            }
        }
        if (scheduledFolderBackupEnabled) {
            SettingsNavItem(
                icon = Icons.Default.FolderOpen,
                title = stringResource(R.string.settings_change_backup_folder_title),
                subtitle = stringResource(R.string.settings_change_backup_folder_subtitle),
                onClick = { settingsViewModel.requestChangeBackupFolder() },
                position = ListItemPosition.from(autoBackupRow++, autoBackupRows),
                enabled = !savingFolderBackupPassphrase
            )
        }
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_import))
    SettingsGroup {
        // Statement import is a hub tile. CSV stays here with the other file imports.
        SettingsNavItem(
            icon = Icons.Default.Download,
            title = stringResource(R.string.settings_import_csv_title),
            subtitle = stringResource(R.string.settings_import_csv_subtitle),
            onClick = { csvImportLauncher.launch("*/*") },
            position = ListItemPosition.Single
        )
    }

    SectionHeaderV2(title = stringResource(R.string.settings_group_danger))
    SettingsGroup {
        SettingsNavItem(
            icon = Icons.Default.DeleteForever,
            title = stringResource(R.string.settings_delete_all_title),
            subtitle = stringResource(R.string.settings_delete_all_subtitle),
            onClick = { settingsViewModel.requestDeleteAllTransactions() },
            position = ListItemPosition.Single
        )
    }

    // Delete-all-transactions confirmation. Irreversible and unbatched, so it
    // asks for the word DELETE rather than a single tap, names the exact number
    // of rows, and points at Export Data first.
    deleteAllTransactionsCount?.let { count ->
        var confirmationText by rememberSaveable(count) { mutableStateOf("") }
        // The confirmation word is deliberately not translated.
        val confirmWord = "DELETE"
        val confirmed = confirmationText.trim().equals(confirmWord, ignoreCase = false)

        PennyWiseFormSheet(
            onDismissRequest = {
                if (!isDeletingAllTransactions) settingsViewModel.cancelDeleteAllTransactions()
            },
            title = stringResource(R.string.settings_delete_all_dialog_title),
            subtitle = pluralStringResource(R.plurals.settings_delete_all_dialog_body, count, count),
            // Deleting can't be interrupted, so the sheet holds still while it runs.
            dismissible = !isDeletingAllTransactions,
            actions = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    TextButton(
                        onClick = { dismiss() },
                        enabled = !isDeletingAllTransactions,
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.settings_action_cancel))
                    }
                    Button(
                        onClick = withCommittedText {
                            if (confirmationText.trim() == confirmWord) {
                                settingsViewModel.deleteAllTransactions(count)
                            }
                        },
                        enabled = confirmed && !isDeletingAllTransactions,
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text(if (isDeletingAllTransactions) stringResource(R.string.settings_delete_all_dialog_deleting) else stringResource(R.string.settings_delete_all_dialog_confirm))
                    }
                }
            }
        ) {
            Text(
                stringResource(R.string.settings_delete_all_dialog_kept),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                state = rememberSyncedTextFieldState(confirmationText) { confirmationText = it },
                lineLimits = TextFieldLineLimits.SingleLine,
                enabled = !isDeletingAllTransactions,
                label = { Text(stringResource(R.string.settings_delete_all_dialog_type_to_confirm, confirmWord)) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedField.shape
            )
        }
    }

    deleteAllTransactionsResult?.let { sentences ->
        AlertDialog(
            onDismissRequest = { settingsViewModel.clearDeleteAllTransactionsResult() },
            title = { Text(stringResource(R.string.settings_delete_all_result_title)) },
            text = { Text(sentences.map { it.asString() }.joinToString(" ")) },
            confirmButton = {
                TextButton(onClick = { settingsViewModel.clearDeleteAllTransactionsResult() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_ok))
                }
            }
        )
    }

    // A restore's progress stays up until it's done (decrypting can take a while), whatever
    // other status shows meanwhile. OK only hides it; the restore's result still shows.
    var restoreProgressHidden by remember(isRestoringBackup) { mutableStateOf(false) }
    if (isRestoringBackup && !restoreProgressHidden) {
        AlertDialog(
            onDismissRequest = { restoreProgressHidden = true },
            title = { Text(stringResource(R.string.settings_backup_status_title)) },
            text = { Text(stringResource(R.string.settings_importing_backup)) },
            confirmButton = {
                TextButton(onClick = { restoreProgressHidden = true }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_ok))
                }
            }
        )
    }

    // Show import/export message
    // Stays until dismissed: when it closed itself, a tap aimed at OK could land on the
    // backup switch behind it (#1596).
    importExportMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { settingsViewModel.clearImportExportMessage() },
            title = { Text(stringResource(R.string.settings_backup_status_title)) },
            text = { Text(message.asString()) },
            confirmButton = {
                TextButton(onClick = { settingsViewModel.clearImportExportMessage() }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_ok))
                }
            }
        )
    }

    // Export options dialog: stays pending until Save, Share or Cancel, whatever status shows meanwhile.
    if (exportChoicePending && exportedBackupFile != null) {
        val timestamp = java.time.LocalDateTime.now().format(
            java.time.format.DateTimeFormatter.ofPattern("yyyy_MM_dd_HHmmss")
        )
        val fileName = "PennyWise_Backup_$timestamp.pennywisebackup"

        PennyWiseFormSheet(
            onDismissRequest = {
                settingsViewModel.dismissExportChoice()
            },
            title = if (exportedBackupEncrypted) {
                stringResource(R.string.settings_save_backup_title_encrypted)
            } else {
                stringResource(R.string.settings_save_backup_title)
            },
            subtitle = if (exportSkippedReceipts > 0) {
                pluralStringResource(
                    R.plurals.settings_backup_created_skipped_receipts,
                    exportSkippedReceipts,
                    exportSkippedReceipts
                )
            } else {
                stringResource(R.string.settings_save_backup_created)
            },
            actions = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    OutlinedButton(
                        onClick = {
                            saveExportPath = exportedBackupFile?.path
                            exportSaveLauncher.launch(fileName)
                            settingsViewModel.dismissExportChoice()
                        },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.settings_save_backup_to_files))
                    }

                    Button(
                        onClick = {
                            settingsViewModel.shareBackup(exportedBackupFile?.path)
                            settingsViewModel.dismissExportChoice()
                        },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.settings_save_backup_share))
                    }
                }
                TextButton(
                    onClick = { dismiss() },
                    modifier = Modifier.fillMaxWidth(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        ) {
            Text(stringResource(R.string.settings_save_backup_choose), style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (showUpgradeSheet) {
        UpgradeSheet(onDismiss = { showUpgradeSheet = false })
    }

    // A restore adds the backup's data and replaces settings, the base currency included: say so first.
    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text(stringResource(R.string.settings_import_confirm_title)) },
            text = { Text(stringResource(R.string.settings_import_confirm_message)) },
            confirmButton = {
                TextButton(onClick = { confirmRestore = false; importLauncher.launch("*/*") }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_import_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestore = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        )
    }

    if (showEncryptedExportDialog) {
        NewPassphraseDialog(
            heading = stringResource(R.string.settings_backup_passphrase_export_title),
            body = stringResource(R.string.settings_backup_passphrase_export_body),
            action = stringResource(R.string.settings_backup_passphrase_export_action),
            onConfirm = { passphrase ->
                showEncryptedExportDialog = false
                settingsViewModel.exportBackup(passphrase)
            },
            onDismiss = { showEncryptedExportDialog = false }
        )
    }

    if (showFolderPassphraseDialog) {
        NewPassphraseDialog(
            heading = stringResource(R.string.settings_folder_backup_passphrase_title),
            body = stringResource(R.string.settings_folder_backup_passphrase_body),
            action = stringResource(R.string.settings_folder_backup_passphrase_action),
            onConfirm = { passphrase ->
                showFolderPassphraseDialog = false
                settingsViewModel.setFolderBackupPassphrase(passphrase)
            },
            onDismiss = { showFolderPassphraseDialog = false }
        )
    }

    // The next backup replaces the encrypted file, maybe in a synced folder: ask first.
    if (showFolderEncryptionOffDialog) {
        AlertDialog(
            onDismissRequest = { showFolderEncryptionOffDialog = false },
            icon = { Icon(Icons.Default.LockOpen, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_folder_backup_encryption_off_title)) },
            text = { Text(stringResource(R.string.settings_folder_backup_encryption_off_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showFolderEncryptionOffDialog = false
                        settingsViewModel.turnOffFolderBackupEncryption()
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.settings_folder_backup_encryption_off_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showFolderEncryptionOffDialog = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_action_cancel))
                }
            }
        )
    }

    backupPassphrasePrompt?.let { prompt ->
        // A fresh dialog per attempt: a second wrong passphrase shows its error again.
        key(prompt.attempt) {
            BackupPassphraseDialog(
                wrongPassphrase = prompt.wrongPassphrase,
                onRestore = { passphrase -> settingsViewModel.importBackup(prompt.uri, passphrase) },
                onDismiss = { settingsViewModel.cancelBackupPassphrase() }
            )
        }
    }
}

/** Picks a new backup passphrase, typed twice. */
@Composable
private fun NewPassphraseDialog(
    heading: String,
    body: String,
    action: String,
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit
) {
    // Plain remember, not saveable: the passphrase must not land in saved instance state.
    val passphraseState = remember { TextFieldState() }
    val confirmState = remember { TextFieldState() }
    ClearOnDispose(passphraseState, confirmState)
    // Compared and copied char by char: no String copies of the passphrase.
    val matches = confirmState.text.contentEquals(passphraseState.text)
    val mismatch = confirmState.text.isNotEmpty() && !matches
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = heading,
        subtitle = body,
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.settings_action_cancel),
                confirmText = action,
                onConfirm = {
                    val passphrase = passphraseState.toCharArray()
                    passphraseState.wipe()
                    confirmState.wipe()
                    onConfirm(passphrase)
                },
                confirmEnabled = canCreateEncryptedBackup(passphraseState.text, confirmState.text),
            )
        }
    ) {
        PassphraseField(
            passphraseState,
            stringResource(R.string.settings_backup_passphrase_label),
            supportingText = pluralStringResource(
                R.plurals.settings_backup_passphrase_min_length,
                BackupCrypto.MIN_NEW_PASSPHRASE_LENGTH,
                BackupCrypto.MIN_NEW_PASSPHRASE_LENGTH
            )
        )
        PassphraseField(
            confirmState,
            stringResource(R.string.settings_backup_passphrase_confirm_label),
            error = if (mismatch) stringResource(R.string.settings_backup_passphrase_mismatch) else null
        )
    }
}

/** Asks for an encrypted backup's passphrase before restoring it. Never stored. */
@Composable
internal fun BackupPassphraseDialog(wrongPassphrase: Boolean, onRestore: (CharArray) -> Unit, onDismiss: () -> Unit) {
    // Plain remember, not saveable: the passphrase must not land in saved instance state.
    val passphraseState = remember { TextFieldState() }
    ClearOnDispose(passphraseState)
    // A retry opens a new dialog; the error goes once the user starts typing again.
    var edited by remember { mutableStateOf(false) }
    LaunchedEffect(passphraseState) {
        snapshotFlow { passphraseState.text }.drop(1).first()
        edited = true
    }
    PennyWiseFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_backup_passphrase_restore_title),
        subtitle = stringResource(R.string.settings_backup_passphrase_restore_body),
        actions = {
            FormSheetButtons(
                dismissText = stringResource(R.string.settings_action_cancel),
                confirmText = stringResource(R.string.settings_backup_passphrase_restore_action),
                onConfirm = {
                    val passphrase = passphraseState.toCharArray()
                    passphraseState.wipe()
                    onRestore(passphrase)
                },
                confirmEnabled = passphraseState.text.isNotEmpty(),
            )
        }
    ) {
        PassphraseField(
            passphraseState,
            stringResource(R.string.settings_backup_passphrase_label),
            error = if (wrongPassphrase && !edited) stringResource(R.string.settings_backup_passphrase_wrong) else null
        )
    }
}

/** A new encrypted backup needs a long enough passphrase, typed the same twice. */
internal fun canCreateEncryptedBackup(passphrase: CharSequence, confirm: CharSequence): Boolean =
    passphrase.length >= BackupCrypto.MIN_NEW_PASSPHRASE_LENGTH && confirm.contentEquals(passphrase)

private fun TextFieldState.toCharArray(): CharArray = text.let { text -> CharArray(text.length) { text[it] } }

/** Empties the fields when the dialog closes, however it closes. */
@Composable
private fun ClearOnDispose(vararg states: TextFieldState) {
    DisposableEffect(Unit) {
        onDispose { states.forEach { it.wipe() } }
    }
}

/** Empties the field and its undo history, which would otherwise still hold the old text. */
@OptIn(ExperimentalFoundationApi::class)
internal fun TextFieldState.wipe() {
    clearText()
    undoState.clearHistory()
}

@Composable
private fun PassphraseField(state: TextFieldState, label: String, error: String? = null, supportingText: String? = null) {
    OutlinedSecureTextField(
        state = state,
        textObfuscationMode = TextObfuscationMode.Hidden,
        label = { Text(label) },
        isError = error != null,
        supportingText = (error ?: supportingText)?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedField.shape
    )
}
