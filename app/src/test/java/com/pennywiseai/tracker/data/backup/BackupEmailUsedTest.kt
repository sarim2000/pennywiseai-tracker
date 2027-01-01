package com.pennywiseai.tracker.data.backup

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Balances email moved carry no mark of their own, so the backup says email was read (EmailDerivedData). */
class BackupEmailUsedTest {
    @Test
    fun `an older backup says nothing about email`() {
        assertFalse(backupJson.decodeFromString<PennyWiseBackup>("{}").emailUsed)
    }

    @Test
    fun `the mark travels under its own name`() {
        val json = backupJson.encodeToString(PennyWiseBackup(emailUsed = true))
        assertTrue(json, Regex(""""email_used":\s*true""").containsMatchIn(json))
        assertTrue(backupJson.decodeFromString<PennyWiseBackup>(json).emailUsed)
    }
}
