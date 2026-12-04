package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharedRecurringTemplateStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val templates = db.recurringTemplateDao()
    private val ledger = db.ledgerDao()
    private val backup = db.backupDao()

    @AfterTest
    fun close() = db.close()

    @Test
    fun catchUpAndRestoreEachKeepOneOccurrenceAndItsFutureCursor() = runTest {
        val template = SharedRecurringTemplateEntity(
            uid = "fixture-monthly", merchantName = "Recurring Test Shop", amountMinor = 12_305,
            currency = "JOD", dayOfMonth = 31, nextDueDate = "2026-01-31", isActive = true
        )
        assertTrue(templates.save(template, expectedRevision = null, now = 20))
        val date = LocalDate(2026, 3, 10)
        val zone = TimeZone.of("Asia/Amman")
        assertTrue(ledger.materializeRecurring(template.uid, date, zone, now = 30))
        assertFalse(ledger.materializeRecurring(template.uid, date, zone, now = 31))
        assertEquals("2026-03-31", templates.list().single().nextDueDate)

        val snapshot = backup.read().toSnapshot()
        assertEquals("recurring:fixture-monthly:2026-02-28", snapshot.transactions.single().transactionHash)
        assertEquals(12_305L, snapshot.transactions.single().amountMinor)
        assertEquals("JOD", snapshot.transactions.single().currency)

        backup.replace(snapshot.toTables(nowEpochMillis = 40))
        assertFalse(ledger.materializeRecurring(template.uid, date, zone, now = 50))
        assertEquals("2026-03-31", templates.list().single().nextDueDate)
        assertEquals(snapshot.transactions.single().transactionHash, backup.read().toSnapshot().transactions.single().transactionHash)
    }

    @Test
    fun aDeletedOccurrenceAndAStaleEditorCannotRecreateRows() = runTest {
        val template = SharedRecurringTemplateEntity(
            uid = "fixture-daily", merchantName = "Recurring Test Fare", amountMinor = 500,
            currency = "USD", cadence = "DAILY", nextDueDate = "2026-06-01", isActive = true
        )
        assertTrue(templates.save(template, expectedRevision = null, now = 20))
        val date = LocalDate(2026, 6, 1)
        assertTrue(ledger.materializeRecurring(template.uid, date, TimeZone.UTC, now = 30))

        val new = templates.list().single()
        assertFalse(templates.save(template, expectedRevision = 20, now = 40))
        val transaction = backup.read().transactions.single()
        ledger.softDelete(transaction.id, now = 45)
        assertTrue(templates.save(template, expectedRevision = new.updatedAtEpochMillis, now = 50))
        assertFalse(ledger.materializeRecurring(template.uid, date, TimeZone.UTC, now = 60))
        assertTrue(backup.read().transactions.isEmpty())
        assertEquals("2026-06-02", templates.list().single().nextDueDate)
    }
}
