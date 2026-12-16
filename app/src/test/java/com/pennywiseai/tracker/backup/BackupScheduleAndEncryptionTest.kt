package com.pennywiseai.tracker.backup

import com.pennywiseai.tracker.backup.beancount.BeancountExporter
import com.pennywiseai.tracker.backup.model.*
import com.pennywiseai.tracker.backup.scheduler.BackupScheduleManager
import com.pennywiseai.tracker.backup.scheduler.CronParser
import com.pennywiseai.tracker.domain.security.GpgEncryption
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class BackupScheduleAndEncryptionTest {

    @Test
    fun testCronParserValidationAndNextRun() {
        // Every Sunday at 2:00 AM
        assertTrue(CronParser.isValid("0 2 * * 0"))
        assertTrue(CronParser.isValid("*/15 * * * *"))

        val from = LocalDateTime.of(2026, 11, 18, 10, 0) // Wednesday
        val next = CronParser.findNext("0 2 * * 0", from)
        assertNotNull(next)
        assertEquals(2, next?.hour)
        assertEquals(0, next?.minute)
        // Next Sunday from Wednesday Nov 18, 2026 is Nov 22, 2026
        assertEquals(22, next?.dayOfMonth)
        assertEquals(11, next?.monthValue)
    }

    @Test
    fun testScheduleManagerWeeklyTrigger() {
        val from = LocalDateTime.of(2026, 11, 18, 10, 0) // Wednesday
        val weekly = ScheduleConfig.Weekly(dayOfWeek = 7, hour = 2, minute = 0) // Sunday 2 AM
        val next = BackupScheduleManager.computeNextTrigger(weekly, from)
        assertEquals(22, next.dayOfMonth)
        assertEquals(2, next.hour)
        assertEquals(0, next.minute)
    }

    @Test
    fun testScheduleManagerMonthlyTrigger() {
        val from = LocalDateTime.of(2026, 11, 18, 10, 0)
        val monthly = ScheduleConfig.Monthly(dayOfMonth = 1, isLastDay = false, hour = 3, minute = 0)
        val next = BackupScheduleManager.computeNextTrigger(monthly, from)
        // Next 1st of month is Dec 1, 2026 at 3:00 AM
        assertEquals(1, next.dayOfMonth)
        assertEquals(12, next.monthValue)
        assertEquals(3, next.hour)
    }

    @Test
    fun testScheduleManagerQuarterlyTrigger() {
        // Nov 18, 2026. Quarter month 1 (Jan/Apr/Jul/Oct). Next should be Jan 1, 2027.
        val from = LocalDateTime.of(2026, 11, 18, 10, 0)
        val quarterly = ScheduleConfig.Quarterly(monthOfQuarter = 1, dayOfMonth = 1, hour = 2, minute = 0)
        val next = BackupScheduleManager.computeNextTrigger(quarterly, from)
        assertEquals(2027, next.year)
        assertEquals(1, next.monthValue)
        assertEquals(1, next.dayOfMonth)
        assertEquals(2, next.hour)
    }

    @Test
    fun testScheduleManagerMonthlyLastDayTrigger() {
        val from = LocalDateTime.of(2026, 11, 18, 10, 0) // Nov has 30 days
        val monthlyLastDay = ScheduleConfig.Monthly(dayOfMonth = 1, isLastDay = true, hour = 23, minute = 30)
        val next = BackupScheduleManager.computeNextTrigger(monthlyLastDay, from)
        assertEquals(30, next.dayOfMonth)
        assertEquals(11, next.monthValue)
        assertEquals(23, next.hour)
        assertEquals(30, next.minute)
    }

    @Test
    fun testGpgEncryptionProducesValidBytes() {
        val sample = "test beancount plaintext".toByteArray(Charsets.UTF_8)
        val password = "secret_passphrase".toCharArray()
        val encrypted = GpgEncryption.encryptSymmetric(sample, password, "test.bean")
        assertTrue(encrypted.isNotEmpty())
        // OpenPGP packet starts with bit 7 set (byte value >= 128 / 0x80)
        assertTrue((encrypted[0].toInt() and 0x80) != 0)
    }

    @Test
    fun testBeancountExporterOutputs() {
        val exporter = BeancountExporter()
        val tempDir = File(System.getProperty("java.io.tmpdir") ?: ".")

        // Plaintext
        val plainRes = exporter.exportPlaceholder(tempDir, null)
        assertTrue(plainRes is BeancountExporter.Result.Success)
        val plainFile = (plainRes as BeancountExporter.Result.Success).file
        assertTrue(plainFile.exists())
        assertTrue(plainFile.name.endsWith(".bean"))
        assertTrue(plainFile.readText().contains("${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} - Beancount Export Placeholder"))
        plainFile.delete()

        // Encrypted
        val encRes = exporter.exportPlaceholder(tempDir, "testpass")
        assertTrue(encRes is BeancountExporter.Result.Success)
        val encFile = (encRes as BeancountExporter.Result.Success).file
        assertTrue(encFile.exists())
        assertTrue(encFile.name.endsWith(".bean.gpg"))
        assertTrue(encFile.length() > 0)
        encFile.delete()
    }

    @Test
    fun testBackupProfileSerializationRoundtrip() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val profile = BackupProfile(
            name = "Drive Weekly",
            isEnabled = true,
            scheduleConfig = ScheduleConfig.Weekly(dayOfWeek = 1, hour = 3, minute = 30),
            destination = BackupDestination.GoogleDrive(accountEmail = "user@example.com"),
            format = BackupFormat.BEANCOUNT,
            encryption = BackupEncryptionConfig.GpgPassphrase(passphrase = "mysecret"),
            retentionCount = 10
        )
        val encoded = json.encodeToString(profile)
        val decoded = json.decodeFromString<BackupProfile>(encoded)

        assertEquals(profile.name, decoded.name)
        assertEquals(profile.isEnabled, decoded.isEnabled)
        assertEquals(profile.format, decoded.format)
        assertEquals(profile.retentionCount, decoded.retentionCount)
        assertTrue(decoded.scheduleConfig is ScheduleConfig.Weekly)
        assertTrue(decoded.destination is BackupDestination.GoogleDrive)
        assertTrue(decoded.encryption is BackupEncryptionConfig.GpgPassphrase)
    }
}
