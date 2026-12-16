package com.pennywiseai.tracker.backup.folder

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object ScheduledFolderBackupConstants {
    const val BACKUP_FILE_NAME = "Autocent_Backup.autocent"
    /** Sibling temp file written first, then swapped into [BACKUP_FILE_NAME]. */
    const val TEMP_BACKUP_FILE_NAME = "Autocent_Backup.autocent.tmp"
    const val BACKUP_HOUR_OF_DAY = 2

    /** Older backups kept beside [BACKUP_FILE_NAME], under [olderBackupName]s (3 total). */
    const val OLDER_BACKUPS_KEPT = 2

    // Latin digits whatever the locale, sortable, nothing a SAF provider rejects. Never
    // the manual export's "Autocent_Backup_yyyy_MM_dd_HHmmss": only these are ever pruned.
    private val OLDER_BACKUP_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
    private val OLDER_BACKUP_NAME = Regex("""(?:Autocent_Backup_auto_\d{8}-\d{6}\.autocent|PennyWise_Backup_auto_\d{8}-\d{6}\.pennywisebackup)""")

    /** The name a replaced backup, last written at [writtenAtMillis], is kept under. */
    fun olderBackupName(writtenAtMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "Autocent_Backup_auto_${OLDER_BACKUP_TIME.format(Instant.ofEpochMilli(writtenAtMillis).atZone(zone))}.autocent"

    fun isOlderBackupName(name: String): Boolean = OLDER_BACKUP_NAME.matches(name)

    /** Of the folder's file [names], the older backups beyond the newest [OLDER_BACKUPS_KEPT]. */
    fun olderBackupsToDelete(names: List<String>): List<String> =
        names.filter(::isOlderBackupName).sortedDescending().drop(OLDER_BACKUPS_KEPT)
}
