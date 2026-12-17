package com.pennywiseai.tracker.backup.folder

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.pennywiseai.tracker.data.backup.BackupCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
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
     * Copies the backup [file] into the folder, streamed rather than loaded into memory.
     * Success means the backup file now holds it under its own name. A delete the provider
     * refuses never stops the backup. A renamed copy whose name can't be confirmed is kept,
     * never deleted: it is the newest backup, and the old one may already be gone.
     *
     * The replaced backup is kept under a dated name, and only the newest
     * [ScheduledFolderBackupConstants.OLDER_BACKUPS_KEPT] of those stay, pruned once this one is
     * in the folder. An encrypted backup keeps no plain one beside it.
     */
    fun writeBackup(treeUri: String, file: File): Result {
        val folder = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
            ?: return Result.Failure("Backup folder is no longer accessible")

        if (!folder.isDirectory || !folder.canWrite()) {
            return Result.Failure("Cannot write to the selected backup folder")
        }

        val encrypted = header { file.inputStream() }?.let(BackupCrypto::isEncrypted) == true
        return place(folder, file, encrypted).also { result ->
            if (result !is Result.Failure) {
                // Never fails the backup: it's in the folder, and a leftover older copy is harmless.
                runCatching { pruneOlderBackups(folder, encrypted) }
            }
        }
    }

    private fun place(folder: DocumentFile, file: File, encrypted: Boolean): Result {
        // Write to a sibling temp file first, then swap it into place. SAF has no atomic
        // replace, so writing straight to the backup file would truncate the previous
        // (good) backup on open and leave nothing behind if the write is interrupted.
        // A temp left by an interrupted run is never put in place: this run writes its own,
        // under a suffixed name if the provider won't delete the stale one.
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
            !(encrypted && isPlain(oldFile.uri)) &&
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
            // A suffixed name ("name (1)") or none at all (a failed query) can't be confirmed.
            // Either way the copy stays: deleting it could leave the folder with no backup.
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
        // A suffixed or unreadable name is kept, as after a rename: a backup under a second
        // name beats none, and the old file may be the one the provider wouldn't replace.
        return if (finalFile.name == ScheduledFolderBackupConstants.BACKUP_FILE_NAME) {
            Result.Success
        } else {
            Result.NameUnconfirmed
        }
    }

    /** Deletes older backups past the newest few, and every plain one once backups are [encrypted]. */
    private fun pruneOlderBackups(folder: DocumentFile, encrypted: Boolean) {
        val olderBackups = folder.listFiles().filter { it.name?.let(ScheduledFolderBackupConstants::isOlderBackupName) == true }
        val surplus = ScheduledFolderBackupConstants.olderBackupsToDelete(olderBackups.mapNotNull { it.name }).toSet()
        olderBackups.forEach { if (it.name in surplus || (encrypted && isPlain(it.uri))) it.delete() }
    }

    /** True only for a file read and found not encrypted: an unreadable one is never taken for plain. */
    private fun isPlain(uri: Uri): Boolean =
        header { context.contentResolver.openInputStream(uri) }?.let { !BackupCrypto.isEncrypted(it) } == true

    private fun header(open: () -> InputStream?): ByteArray? = runCatching {
        open()?.use { stream -> ByteArray(BackupCrypto.MAGIC_SIZE).also { DataInputStream(stream).readFully(it) } }
    }.getOrNull()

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
