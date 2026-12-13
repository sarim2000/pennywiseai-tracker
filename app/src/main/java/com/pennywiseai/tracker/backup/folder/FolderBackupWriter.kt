package com.pennywiseai.tracker.backup.folder

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.pennywiseai.tracker.domain.security.BackupEncryption
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FolderBackupWriter @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun canWriteToFolder(treeUri: String): Boolean {
        val folder = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return false
        if (!folder.isDirectory || !folder.canWrite()) return false

        val existing = folder.findFile(ScheduledFolderBackupConstants.BACKUP_FILE_NAME)
        return existing == null || existing.canWrite()
    }

    /**
     * Copies [file] into [treeUri] as [ScheduledFolderBackupConstants.BACKUP_FILE_NAME],
     * keeping up to [ScheduledFolderBackupConstants.OLDER_BACKUPS_KEPT] dated prior copies
     * (3 backups total). Plain prior copies are deleted when the new backup is encrypted.
     */
    fun writeBackup(treeUri: String, file: File): Result {
        val folder = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
            ?: return Result.Failure("Backup folder is no longer accessible")

        if (!folder.isDirectory || !folder.canWrite()) {
            return Result.Failure("Cannot write to the selected backup folder")
        }

        val encrypted = BackupEncryption.isEncryptedFile(file)
        val result = writePrimaryBackup(folder, file, encrypted)
        if (result !is Result.Failure) {
            pruneOlderBackups(folder, encrypted)
        }
        return result
    }

    private fun writePrimaryBackup(folder: DocumentFile, file: File, encrypted: Boolean): Result {
        // Write to a sibling temp file first, then swap it into place. SAF has no atomic
        // replace, so writing straight to the backup file would truncate the previous
        // (good) backup on open and leave nothing behind if the write is interrupted.
        folder.findFile(ScheduledFolderBackupConstants.TEMP_BACKUP_FILE_NAME)?.delete()
        val tempFile = folder.createFile(
            "application/octet-stream",
            ScheduledFolderBackupConstants.TEMP_BACKUP_FILE_NAME
        ) ?: return Result.Failure("Could not create backup file in the selected folder")

        val writeError = copyFile(file, tempFile.uri)
        if (writeError != null) {
            tempFile.delete()
            return Result.Failure(writeError)
        }

        // Temp now holds a complete backup. Move the old file aside under a dated name (or remove
        // it), then rename temp -> final. If interrupted between the two, the fresh data stays
        // under the temp name until the next run. A provider that won't rename keeps no older copy.
        val oldFile = folder.findFile(ScheduledFolderBackupConstants.BACKUP_FILE_NAME)
        val keptAside = oldFile != null &&
            !(encrypted && isPlainBackup(oldFile.uri)) &&
            oldFile.renameTo(
                ScheduledFolderBackupConstants.olderBackupName(
                    oldFile.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
                )
            )
        if (oldFile != null && !keptAside && !oldFile.delete()) {
            // The provider won't delete it: write over it instead, so the name stays the
            // backup file's. The temp is kept until that write is done, as a complete copy;
            // if it fails, the rename below still puts this backup in the folder.
            if (copyFile(file, oldFile.uri) == null) {
                tempFile.delete()
                return Result.Success
            }
        }
        if (tempFile.renameTo(ScheduledFolderBackupConstants.BACKUP_FILE_NAME)) {
            return if (tempFile.name == ScheduledFolderBackupConstants.BACKUP_FILE_NAME) {
                Result.Success
            } else {
                Result.NameUnconfirmed
            }
        }

        // Some SAF providers don't support rename. Fall back to a direct write of the
        // final file; the temp is left in place as a recoverable copy on failure.
        val finalFile = folder.createFile(
            "application/octet-stream",
            ScheduledFolderBackupConstants.BACKUP_FILE_NAME
        ) ?: return Result.Failure("Could not finalize backup file")

        val finalError = copyFile(file, finalFile.uri)
        if (finalError != null) {
            return Result.Failure(finalError)
        }
        tempFile.delete()
        return if (finalFile.name == ScheduledFolderBackupConstants.BACKUP_FILE_NAME) {
            Result.Success
        } else {
            Result.NameUnconfirmed
        }
    }

    /** Deletes older backups past the newest few, and every plain one once backups are [encrypted]. */
    private fun pruneOlderBackups(folder: DocumentFile, encrypted: Boolean) {
        val olderBackups = folder.listFiles()
            .filter { it.name?.let(ScheduledFolderBackupConstants::isOlderBackupName) == true }
        val surplus = ScheduledFolderBackupConstants
            .olderBackupsToDelete(olderBackups.mapNotNull { it.name })
            .toSet()
        olderBackups.forEach { doc ->
            if (doc.name in surplus || (encrypted && isPlainBackup(doc.uri))) {
                doc.delete()
            }
        }
    }

    /** True only for a file read and found not encrypted: an unreadable one is never taken for plain. */
    private fun isPlainBackup(uri: Uri): Boolean =
        readPrefix { context.contentResolver.openInputStream(uri) }
            ?.let { !BackupEncryption.isEncryptedHeader(it) } == true

    private fun readPrefix(open: () -> InputStream?): ByteArray? = runCatching {
        open()?.use { stream ->
            val buf = ByteArray(256)
            val read = stream.read(buf)
            if (read <= 0) null else buf.copyOf(read)
        }
    }.getOrNull()

    /** Copies the backup [file] into the folder with [finalFileName], streamed atomically via temp file. */
    fun writeTimestampedBackup(treeUri: String, file: File, finalFileName: String): Result {
        val folder = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
            ?: return Result.Failure("Backup folder is no longer accessible")

        if (!folder.isDirectory || !folder.canWrite()) {
            return Result.Failure("Cannot write to the selected backup folder")
        }

        val tempName = "$finalFileName.tmp"
        folder.findFile(tempName)?.delete()
        val tempFile = folder.createFile("application/octet-stream", tempName)
            ?: return Result.Failure("Could not create temp backup file in folder")

        val writeError = copyFile(file, tempFile.uri)
        if (writeError != null) {
            tempFile.delete()
            return Result.Failure(writeError)
        }

        if (tempFile.renameTo(finalFileName)) {
            return Result.Success
        }

        // Direct write fallback
        val finalFile = folder.createFile("application/octet-stream", finalFileName)
            ?: return Result.Failure("Could not finalize backup file")
        val finalError = copyFile(file, finalFile.uri)
        if (finalError != null) return Result.Failure(finalError)
        tempFile.delete()
        return Result.Success
    }

    fun pruneOldBackups(treeUri: String, prefix: String, keepCount: Int) {
        val folder = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return
        if (!folder.isDirectory || !folder.canWrite()) return

        val matchingFiles = folder.listFiles()
            .filter { it.isFile && (it.name?.startsWith(prefix) == true) && (it.name?.endsWith(".tmp") != true) }
            .sortedByDescending { it.lastModified() }

        if (matchingFiles.size > keepCount) {
            for (i in keepCount until matchingFiles.size) {
                matchingFiles[i].delete()
            }
        }
    }

    /** Copies [file] to [uri], truncating. Returns null on success or an error message. */
    private fun copyFile(file: File, uri: Uri): String? {
        return try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                file.inputStream().use { it.copyTo(stream) }
            } ?: return "Could not open backup file for writing"
            null
        } catch (e: Exception) {
            "Failed to write backup: ${e.message ?: "unknown error"}"
        }
    }

    sealed class Result {
        data object Success : Result()

        /** Written and kept, but under a name that couldn't be confirmed as the backup file's. */
        data object NameUnconfirmed : Result()
        data class Failure(val message: String) : Result()
    }
}
