package com.pennywiseai.tracker.presentation.transactions

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.backup.beancount.BeancountExporter
import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient
import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.export.CsvExporter
import com.pennywiseai.tracker.data.export.ExportResult
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ExportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val csvExporter: CsvExporter,
    private val beancountExporter: BeancountExporter,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val googleDriveOAuthManager: GoogleDriveOAuthManager,
    private val googleDriveApiClient: GoogleDriveApiClient,
    entitlementGate: EntitlementGate,
) : ViewModel() {

    val isProEntitled: StateFlow<Boolean> = entitlementGate.isProEntitled
    val backupPassphrase: Flow<String?> = userPreferencesRepository.backupPassphrase
    val isGoogleDriveConnected: Flow<Boolean> = googleDriveOAuthManager.isConnectedFlow
    val googleDriveEmail: Flow<String?> = googleDriveOAuthManager.accountEmailFlow

    fun connectGoogleDrive(activityContext: Context) {
        viewModelScope.launch {
            try {
                val intent = googleDriveOAuthManager.createAuthorizationIntent()
                activityContext.startActivity(intent)
            } catch (e: Exception) {
                // Ignore or log
            }
        }
    }

    suspend fun uploadToGoogleDrive(file: File, fileName: String, folderName: String = com.pennywiseai.tracker.core.Constants.Brand.DRIVE_BACKUP_FOLDER): Result<Unit> {
        return try {
            val folderRes = googleDriveApiClient.getOrCreateFolder(folderName)
            val folderId = when (folderRes) {
                is GoogleDriveApiClient.Result.Success -> folderRes.data
                is GoogleDriveApiClient.Result.Failure -> return Result.failure(Exception(folderRes.message))
            }
            val uploadRes = googleDriveApiClient.uploadFile(file, fileName, folderId)
            when (uploadRes) {
                is GoogleDriveApiClient.Result.Success -> Result.success(Unit)
                is GoogleDriveApiClient.Result.Failure -> Result.failure(Exception(uploadRes.message))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun saveFileToUri(file: File, uri: Uri): Result<Unit> {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                file.inputStream().use { inputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun shareFile(file: File, activityContext: Context) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val mimeType = when {
            file.name.endsWith(".zip") -> "application/zip"
            file.name.endsWith(".gpg") -> "application/octet-stream"
            file.name.endsWith(".csv") -> "text/csv"
            else -> "text/plain"
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, activityContext.getString(R.string.txn_export_share_subject))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activityContext.startActivity(Intent.createChooser(shareIntent, activityContext.getString(R.string.txn_export_share_chooser_title)))
    }

    fun exportTransactions(
        transactions: List<TransactionEntity>,
        fileName: String? = null,
        passphrase: String? = null
    ): Flow<ExportResult> {
        return csvExporter.exportTransactions(transactions, fileName, passphrase)
    }

    fun exportBeancount(
        transactions: List<TransactionEntity>,
        passphrase: String? = null,
        includeReceipts: Boolean = false
    ): Flow<ExportResult> = flow {
        emit(ExportResult.Progress(0.2f, "Formatting Beancount ledger..."))
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        when (val res = beancountExporter.exportToFile(exportDir, passphrase, transactions, includeReceipts = includeReceipts)) {
            is BeancountExporter.Result.Success -> {
                emit(ExportResult.Progress(0.8f, "Finalizing file..."))
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    res.file
                )
                emit(
                    ExportResult.Success(
                        uri = uri,
                        fileName = res.file.name,
                        transactionCount = transactions.size,
                        fileSizeBytes = res.file.length()
                    )
                )
            }
            is BeancountExporter.Result.Error -> {
                emit(ExportResult.Error(res.message))
            }
        }
    }

    suspend fun claimSupportNudge(): Boolean = userPreferencesRepository.claimSupportNudge()
}
