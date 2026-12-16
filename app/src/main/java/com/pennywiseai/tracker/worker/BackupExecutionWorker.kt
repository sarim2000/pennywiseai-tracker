package com.pennywiseai.tracker.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.pennywiseai.tracker.MainActivity
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.backup.beancount.BeancountExporter
import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveApiClient
import com.pennywiseai.tracker.backup.folder.FolderBackupWriter
import com.pennywiseai.tracker.backup.model.BackupDestination
import com.pennywiseai.tracker.backup.model.BackupEncryptionConfig
import com.pennywiseai.tracker.backup.model.BackupFormat
import com.pennywiseai.tracker.backup.model.RunStatus
import com.pennywiseai.tracker.backup.repository.BackupProfileRepository
import com.pennywiseai.tracker.backup.scheduler.BackupScheduleManager
import com.pennywiseai.tracker.data.backup.BackupExporter
import com.pennywiseai.tracker.data.backup.ExportPrivacy
import com.pennywiseai.tracker.data.backup.ExportResult
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@HiltWorker
class BackupExecutionWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val backupProfileRepository: BackupProfileRepository,
    private val backupScheduleManager: BackupScheduleManager,
    private val backupExporter: BackupExporter,
    private val beancountExporter: BeancountExporter,
    private val folderBackupWriter: FolderBackupWriter,
    private val googleDriveApiClient: GoogleDriveApiClient,
    private val userPreferencesRepository: UserPreferencesRepository
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val profileId = inputData.getString(BackupScheduleManager.KEY_PROFILE_ID)
        if (profileId.isNullOrBlank()) {
            Log.e(TAG, "No profile ID passed to BackupExecutionWorker")
            return Result.failure()
        }

        val profile = backupProfileRepository.getProfileById(profileId)
        if (profile == null) {
            Log.w(TAG, "Profile $profileId not found, skipping backup")
            return Result.success()
        }

        val isForceRun = inputData.getBoolean(BackupScheduleManager.KEY_FORCE_RUN, false)
        if (!profile.isEnabled && !isForceRun) {
            Log.i(TAG, "Profile ${profile.name} is disabled, skipping")
            return Result.success()
        }

        backupProfileRepository.updateRunStatus(profileId, RunStatus.RUNNING)

        val cleanName = profile.name.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "autocent_backup" }
        val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").format(LocalDateTime.now())
        val extension = when (profile.format) {
            BackupFormat.PENNYWISE_JSON -> com.pennywiseai.tracker.core.Constants.Brand.BACKUP_EXTENSION
            BackupFormat.BEANCOUNT -> {
                if (profile.encryption is BackupEncryptionConfig.GpgPassphrase) "bean.gpg" else "bean"
            }
        }
        val finalFileName = "${cleanName}_$timestamp.$extension"
        val filePrefix = "${cleanName}_"

        var generatedFile: File? = null
        try {
            generatedFile = when (profile.format) {
                BackupFormat.PENNYWISE_JSON -> {
                    val passphrase = when (val enc = profile.encryption) {
                        is BackupEncryptionConfig.PennyWisePassphrase -> enc.customPassphrase ?: userPreferencesRepository.backupPassphrase.first()
                        else -> null
                    }
                    when (val res = backupExporter.exportBackup(
                        privacy = ExportPrivacy.FULL,
                        includeReceipts = profile.includeReceipts,
                        passphrase = passphrase
                    )) {
                        is ExportResult.Success -> res.file
                        is ExportResult.Error -> throw IllegalStateException(res.message)
                    }
                }
                BackupFormat.BEANCOUNT -> {
                    val passphrase = when (val enc = profile.encryption) {
                        is BackupEncryptionConfig.GpgPassphrase -> enc.passphrase.ifBlank { null }
                        else -> null
                    }
                    when (val res = beancountExporter.exportToFile(appContext.cacheDir, passphrase)) {
                        is BeancountExporter.Result.Success -> res.file
                        is BeancountExporter.Result.Error -> throw IllegalStateException(res.message)
                    }
                }
            }

            when (val dest = profile.destination) {
                is BackupDestination.LocalFolder -> {
                    if (dest.treeUri.isBlank()) {
                        throw IllegalStateException("No backup folder selected")
                    }
                    if (!folderBackupWriter.canWriteToFolder(dest.treeUri)) {
                        throw IllegalStateException("Cannot write to destination folder")
                    }
                    val writeRes = folderBackupWriter.writeTimestampedBackup(dest.treeUri, generatedFile, finalFileName)
                    if (writeRes is FolderBackupWriter.Result.Failure) {
                        throw IllegalStateException(writeRes.message)
                    }
                    folderBackupWriter.pruneOldBackups(dest.treeUri, filePrefix, profile.retentionCount)
                }
                is BackupDestination.GoogleDrive -> {
                    val folderRes = googleDriveApiClient.getOrCreateFolder(dest.folderName.ifBlank { com.pennywiseai.tracker.core.Constants.Brand.DRIVE_BACKUP_FOLDER })
                    val folderId = when (folderRes) {
                        is GoogleDriveApiClient.Result.Success -> folderRes.data
                        is GoogleDriveApiClient.Result.Failure -> throw IllegalStateException(folderRes.message)
                    }
                    val uploadRes = googleDriveApiClient.uploadFile(generatedFile, finalFileName, folderId)
                    if (uploadRes is GoogleDriveApiClient.Result.Failure) {
                        throw IllegalStateException(uploadRes.message)
                    }
                    googleDriveApiClient.pruneOldBackups(folderId, filePrefix, profile.retentionCount)
                }
            }

            backupProfileRepository.updateRunStatus(profileId, RunStatus.SUCCESS, timestamp = System.currentTimeMillis())
            if (profile.isEnabled) {
                backupScheduleManager.scheduleProfile(profile)
            }
            Log.i(TAG, "Backup succeeded for profile ${profile.name}")
            return Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Backup failed for profile ${profile.name} (attempt $runAttemptCount): ${e.message}", e)
            if (runAttemptCount < 2) {
                backupProfileRepository.updateRunStatus(profileId, RunStatus.RETRYING, errorMessage = e.message)
                return Result.retry()
            } else {
                backupProfileRepository.updateRunStatus(profileId, RunStatus.FAILED, errorMessage = e.message)
                postFailureNotification(profile.name, e.message ?: "Unknown error occurred")
                if (profile.isEnabled) {
                    backupScheduleManager.scheduleProfile(profile)
                }
                return Result.failure()
            }
        } finally {
            generatedFile?.delete()
        }
    }

    private fun postFailureNotification(profileName: String, error: String) {
        val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_BACKUP_ALERTS,
            "Backup Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when scheduled backups fail"
        }
        notificationManager.createNotificationChannel(channel)

        val contentIntent = PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_BACKUP_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Backup Failed: $profileName")
            .setContentText(error)
            .setStyle(NotificationCompat.BigTextStyle().bigText("Backup for \"$profileName\" failed: $error"))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(NOTIFICATION_ID_OFFSET + profileName.hashCode(), notification)
    }

    companion object {
        private const val TAG = "BackupExecutionWorker"
        const val CHANNEL_BACKUP_ALERTS = "backup_alerts"
        private const val NOTIFICATION_ID_OFFSET = 7000
    }
}
