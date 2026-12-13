package com.pennywiseai.tracker.backup.folder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class ScheduledFolderBackupConstantsTest {

    @Test
    fun olderBackupNameMatchesAndManualNamesAreIgnored() {
        val millis = Instant.parse("2026-12-14T02:00:05Z").toEpochMilli()
        val generated = ScheduledFolderBackupConstants.olderBackupName(millis, ZoneOffset.UTC)
        assertEquals("PennyWise_Backup_auto_20261214-020005.pennywisebackup", generated)
        assertTrue(ScheduledFolderBackupConstants.isOlderBackupName(generated))

        assertFalse(ScheduledFolderBackupConstants.isOlderBackupName(ScheduledFolderBackupConstants.BACKUP_FILE_NAME))
        assertFalse(ScheduledFolderBackupConstants.isOlderBackupName("PennyWise_Backup_2026_12_14_020005.pennywisebackup"))
    }

    @Test
    fun olderBackupsToDeleteKeepsNewestTwoOlderCopies() {
        val names = listOf(
            "PennyWise_Backup.pennywisebackup",
            "PennyWise_Backup_2026_12_01_000000.pennywisebackup",
            "PennyWise_Backup_auto_20261210-020000.pennywisebackup",
            "PennyWise_Backup_auto_20261212-020000.pennywisebackup",
            "PennyWise_Backup_auto_20261211-020000.pennywisebackup",
            "PennyWise_Backup_auto_20261213-020000.pennywisebackup"
        )

        val surplus = ScheduledFolderBackupConstants.olderBackupsToDelete(names)
        assertEquals(
            listOf(
                "PennyWise_Backup_auto_20261211-020000.pennywisebackup",
                "PennyWise_Backup_auto_20261210-020000.pennywisebackup"
            ),
            surplus
        )
    }
}
