package com.pennywiseai.tracker.data.backup

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import org.junit.Test

/** #1395: the account order travels with the backup; older backups leave it alone. */
class BackupAccountOrderTest {
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true) {
        every { putStringSet(any(), any()) } returns this
        every { putString(any(), any()) } returns this
        every { commit() } returns true
    }
    private val context = mockk<Context>(relaxed = true) {
        every { getSharedPreferences(any(), any()).edit() } returns editor
    }
    private val importer = BackupImporter(context, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))

    @Test
    fun restoringAnOlderBackupLeavesTheOrderAlone() = runBlocking {
        val older = """{ "preferences": { "app": { "ignored_accounts": [] } } }"""
        importer.importPreferences(backupJson.decodeFromString<PennyWiseBackup>(older).preferences)
        verify(exactly = 0) { editor.putString("account_order", any()) }
    }

    @Test
    fun restoringABackupWritesItsOrder() = runBlocking {
        val backup = """{ "preferences": { "app": { "account_order": ["Qrx Bank_3333", "Zqt Bank_1111"] } } }"""
        importer.importPreferences(backupJson.decodeFromString<PennyWiseBackup>(backup).preferences)
        verify(exactly = 1) { editor.putString("account_order", """["Qrx Bank_3333","Zqt Bank_1111"]""") }
    }
}
