package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.utils.AppDates

import com.pennywiseai.tracker.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.launch
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.export.ExportResult
import com.pennywiseai.tracker.ui.components.SupportDevelopmentDialog
import com.pennywiseai.tracker.ui.components.SupportNudgeCard
import com.pennywiseai.tracker.ui.components.cards.PennyWiseCardV2
import com.pennywiseai.tracker.ui.components.dialogs.BackupExportFormat
import com.pennywiseai.tracker.ui.components.dialogs.ProtectBackupDialog
import com.pennywiseai.tracker.ui.components.dialogs.SaveBackupDialog
import com.pennywiseai.tracker.ui.theme.Dimensions
import com.pennywiseai.tracker.ui.theme.Spacing
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.io.File
import java.text.DecimalFormat
import java.time.format.DateTimeFormatter

@Composable
fun ExportTransactionsDialog(
    transactions: List<TransactionEntity>,
    onDismiss: () -> Unit,
    viewModel: ExportViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportState by remember { mutableStateOf<ExportState>(ExportState.Ready) }
    var selectedFormat by remember { mutableStateOf("CSV") }
    val isProEntitled by viewModel.isProEntitled.collectAsState()
    val savedPassphrase by viewModel.backupPassphrase.collectAsState(initial = null)
    val isGoogleDriveConnected by viewModel.isGoogleDriveConnected.collectAsState(initial = false)
    val googleDriveEmail by viewModel.googleDriveEmail.collectAsState(initial = null)
    var showProtectBackupDialog by remember { mutableStateOf(false) }
    var showSaveBackupDialog by remember { mutableStateOf(false) }
    var exportedFile by remember { mutableStateOf<File?>(null) }
    var pendingGoogleDriveUploadAfterConnect by remember { mutableStateOf(false) }
    var showUpgradeSheet by remember { mutableStateOf(false) }
    // F-Droid support nudge: on the open build there's no Pro to sell, so a
    // successful export (a Pro-equivalent power feature) is a natural, capped
    // moment to invite a tip. Never shown on Play builds.
    var showSupportNudge by remember { mutableStateOf(false) }
    var showSupportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(isGoogleDriveConnected) {
        if (isGoogleDriveConnected && pendingGoogleDriveUploadAfterConnect) {
            pendingGoogleDriveUploadAfterConnect = false
            val file = exportedFile
            if (file != null) {
                scope.launch {
                    val res = viewModel.uploadToGoogleDrive(file, file.name)
                    if (res.isSuccess) {
                        Toast.makeText(context, "Backup successfully uploaded to Google Drive", Toast.LENGTH_SHORT).show()
                        onDismiss()
                    } else {
                        Toast.makeText(context, "Google Drive upload failed: ${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val exportSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
        onResult = { uri ->
            uri?.let { destUri ->
                exportedFile?.let { file ->
                    val res = viewModel.saveFileToUri(file, destUri)
                    if (res.isSuccess) {
                        Toast.makeText(context, "File saved successfully", Toast.LENGTH_SHORT).show()
                    }
                    onDismiss()
                }
            }
        }
    )

    LaunchedEffect(showSaveBackupDialog) {
        if (showSaveBackupDialog &&
            BuildConfig.IS_FDROID_BUILD &&
            viewModel.claimSupportNudge()
        ) {
            showSupportNudge = true
        }
    }
    val csvLimit = com.pennywiseai.tracker.billing.FreeTierLimits.MAX_CSV_EXPORT_ROWS_PER_MONTH
    // Free users get the FIRST `csvLimit` rows on every export — never a
    // hard block. The advertised free tier is "first 100 rows," so we
    // actually deliver them when the selection exceeds the limit. Pro is
    // unlimited. Truncation is surfaced in the summary card + CTA label so
    // it's never a silent surprise.
    val willTruncate = !isProEntitled && transactions.size > csvLimit
    val transactionsToExport = if (willTruncate) transactions.take(csvLimit) else transactions

    if (showSaveBackupDialog) {
        SaveBackupDialog(
            onDismissRequest = onDismiss,
            isGoogleDriveConnected = isGoogleDriveConnected,
            googleDriveEmail = googleDriveEmail,
            onGoogleDriveClick = {
                val file = exportedFile ?: return@SaveBackupDialog
                if (isGoogleDriveConnected) {
                    scope.launch {
                        val res = viewModel.uploadToGoogleDrive(file, file.name)
                        if (res.isSuccess) {
                            Toast.makeText(context, "Backup successfully uploaded to Google Drive", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        } else {
                            Toast.makeText(context, "Google Drive upload failed: ${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    pendingGoogleDriveUploadAfterConnect = true
                    viewModel.connectGoogleDrive(context)
                }
            },
            onSaveToFilesClick = {
                exportedFile?.let { file ->
                    exportSaveLauncher.launch(file.name)
                }
            },
            onShareClick = {
                exportedFile?.let { file ->
                    viewModel.shareFile(file, context)
                    onDismiss()
                }
            }
        )
    } else {
        Dialog(onDismissRequest = {
            if (exportState !is ExportState.Exporting) {
                onDismiss()
            }
        }) {
        PennyWiseCardV2(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            contentPadding = 24.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Icon
                val icon = when (exportState) {
                    is ExportState.Ready -> Icons.Default.FileDownload
                    is ExportState.Exporting -> Icons.Default.HourglassTop
                    is ExportState.Success -> Icons.Default.CheckCircle
                    is ExportState.Error -> Icons.Default.Error
                }
                
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = when (exportState) {
                        is ExportState.Success -> MaterialTheme.colorScheme.primary
                        is ExportState.Error -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                // Title
                Text(
                    text = when (exportState) {
                        is ExportState.Ready -> stringResource(R.string.txn_export_title_ready)
                        is ExportState.Exporting -> stringResource(R.string.txn_export_title_exporting)
                        is ExportState.Success -> stringResource(R.string.txn_export_title_success)
                        is ExportState.Error -> stringResource(R.string.txn_export_title_error)
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                // Content based on state
                when (val state = exportState) {
                    is ExportState.Ready -> {
                        Text(
                            text = pluralStringResource(R.plurals.txn_export_ready_message, transactions.size, transactions.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        
                        Spacer(modifier = Modifier.height(16.dp))
                        
                        // Summary info
                        PennyWiseCardV2(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = 12.dp
                        ) {
                                // Total transactions row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.txn_export_total_transactions),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = transactions.size.toString(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                
                                // Date range in column layout to prevent wrapping
                                if (transactions.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))

                                    val dateFormatter = AppDates.dateFormatter()
                                    val startDate = transactions.last().dateTime.format(dateFormatter)
                                    val endDate = transactions.first().dateTime.format(dateFormatter)

                                    Column(
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = stringResource(R.string.txn_export_date_range),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = stringResource(R.string.txn_export_date_range_value, startDate, endDate),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "Format",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = selectedFormat == "CSV",
                                        onClick = { selectedFormat = "CSV" },
                                        label = { Text("CSV") }
                                    )
                                    FilterChip(
                                        selected = selectedFormat == "Beancount",
                                        onClick = { selectedFormat = "Beancount" },
                                        label = { Text("Beancount") }
                                    )
                                }
                        }

                        // Free-tier truncation notice. Shown ONLY when we're
                        // about to truncate; surfaces what the user will
                        // actually receive and offers a one-tap upgrade.
                        if (willTruncate) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.txn_export_free_limit_notice, csvLimit, transactions.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { showUpgradeSheet = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(
                                        text = stringResource(R.string.txn_export_unlock_all),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    is ExportState.Exporting -> {
                        LinearWavyProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    
                    is ExportState.Success -> {
                        Text(
                            text = pluralStringResource(R.plurals.txn_export_success_message, state.transactionCount, state.transactionCount),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        // File info
                        PennyWiseCardV2(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = 12.dp
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(Dimensions.Icon.small),
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = state.fileName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.txn_export_file_size, formatFileSize(state.fileSizeBytes)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                )
                            }
                        }

                        // F-Droid-only, frequency-capped tip-jar nudge.
                        if (showSupportNudge) {
                            Spacer(modifier = Modifier.height(12.dp))
                            SupportNudgeCard(onClick = { showSupportDialog = true })
                        }
                    }

                    is ExportState.Error -> {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                
                Spacer(modifier = Modifier.height(24.dp))
                
                // Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (exportState) {
                        is ExportState.Ready -> {
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.txn_export_action_cancel))
                            }
                            
                            Button(
                                onClick = {
                                    showProtectBackupDialog = true
                                },
                                modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(
                                    if (willTruncate) stringResource(R.string.txn_export_action_export_first, csvLimit) else stringResource(R.string.txn_export_action_export)
                                )
                            }
                        }
                        
                        is ExportState.Exporting -> {
                            // No buttons during export
                        }
                        
                        is ExportState.Success -> {
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.txn_export_action_done))
                            }
                            
                            Button(
                                onClick = {
                                    // Share the exported file
                                    val successState = exportState as ExportState.Success
                                    val mimeType = when {
                                        successState.fileName.endsWith(".zip") -> "application/zip"
                                        successState.fileName.endsWith(".gpg") -> "application/octet-stream"
                                        successState.fileName.endsWith(".csv") -> "text/csv"
                                        else -> "text/plain"
                                    }
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = mimeType
                                        putExtra(Intent.EXTRA_STREAM, successState.uri)
                                        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.txn_export_share_subject))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.txn_export_share_chooser_title)))
                                },
                                modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(Dimensions.Icon.small)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.txn_export_action_share))
                            }
                        }
                        
                        is ExportState.Error -> {
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.txn_export_action_close))
                            }
                            
                            Button(
                                onClick = {
                                    exportState = ExportState.Ready
                                },
                                modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.txn_export_action_retry))
                            }
                        }
                    }
                }
            }
        }
    }
    }

    if (showUpgradeSheet) {
        com.pennywiseai.tracker.presentation.paywall.UpgradeSheet(
            onDismiss = { showUpgradeSheet = false },
        )
    }

    if (showSupportDialog) {
        SupportDevelopmentDialog(onDismiss = { showSupportDialog = false })
    }

    if (showProtectBackupDialog) {
        ProtectBackupDialog(
            title = "Protect Export",
            format = if (selectedFormat == "Beancount") BackupExportFormat.BEANCOUNT else BackupExportFormat.CSV,
            onDismissRequest = { showProtectBackupDialog = false },
            savedAppPassphrase = savedPassphrase,
            onConfirm = { pass, _, includeReceipts ->
                showProtectBackupDialog = false
                scope.launch {
                    val exportFlow = if (selectedFormat == "Beancount") {
                        viewModel.exportBeancount(transactionsToExport, passphrase = pass, includeReceipts = includeReceipts)
                    } else {
                        viewModel.exportTransactions(transactionsToExport, passphrase = pass)
                    }
                    exportFlow.collect { result ->
                        when (result) {
                            is ExportResult.Progress -> {
                                exportState = ExportState.Exporting(
                                    progress = result.progress,
                                    message = result.message
                                )
                            }
                            is ExportResult.Success -> {
                                val file = File(context.cacheDir, "exports/${result.fileName}")
                                exportedFile = file
                                showSaveBackupDialog = true
                            }
                            is ExportResult.Error -> {
                                exportState = ExportState.Error(
                                    message = result.message
                                )
                            }
                        }
                    }
                }
            }
        )
    }
}

private sealed class ExportState {
    object Ready : ExportState()
    data class Exporting(val progress: Float, val message: String) : ExportState()
    data class Success(
        val uri: android.net.Uri,
        val fileName: String,
        val transactionCount: Int,
        val fileSizeBytes: Long
    ) : ExportState()
    data class Error(val message: String) : ExportState()
}

private fun formatFileSize(bytes: Long): String {
    val df = DecimalFormat("#.##")
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${df.format(bytes / 1024.0)} KB"
        else -> "${df.format(bytes / (1024.0 * 1024.0))} MB"
    }
}