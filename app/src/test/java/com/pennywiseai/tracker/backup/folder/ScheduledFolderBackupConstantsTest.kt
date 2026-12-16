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
        assertEquals("Autocent_Backup_auto_20261214-020005.autocent", generated)
        assertTrue(ScheduledFolderBackupConstants.isOlderBackupName(generated))
        assertTrue(ScheduledFolderBackupConstants.isOlderBackupName("PennyWise_Backup_auto_20261214-020005.pennywisebackup"))

        assertFalse(ScheduledFolderBackupConstants.isOlderBackupName(ScheduledFolderBackupConstants.BACKUP_FILE_NAME))
        assertFalse(ScheduledFolderBackupConstants.isOlderBackupName("Autocent_Backup_2026_12_14_020005.autocent"))
        assertFalse(ScheduledFolderBackupConstants.isOlderBackupName("PennyWise_Backup_2026_12_14_020005.pennywisebackup"))
    }

    @Test
    fun olderBackupsToDeleteKeepsNewestTwoOlderCopies() {
        val names = listOf(
            "Autocent_Backup.autocent",
            "Autocent_Backup_2026_12_01_000000.autocent",
            "Autocent_Backup_auto_20261210-020000.autocent",
            "Autocent_Backup_auto_20261212-020000.autocent",
            "Autocent_Backup_auto_20261211-020000.autocent",
            "Autocent_Backup_auto_20261213-020000.autocent"
        )

        val surplus = ScheduledFolderBackupConstants.olderBackupsToDelete(names)
        assertEquals(
            listOf(
                "Autocent_Backup_auto_20261211-020000.autocent",
                "Autocent_Backup_auto_20261210-020000.autocent"
            ),
            surplus
        )
    }
}
