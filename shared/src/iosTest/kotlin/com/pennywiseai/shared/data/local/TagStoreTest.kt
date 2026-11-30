package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Tags on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class TagStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val transactions = RoomSharedTransactionRepository(db.transactionDao(), db.ledgerDao())
    private val tags = db.tagDao()

    @AfterTest
    fun close() = db.close()

    private suspend fun row(merchant: String, amountMinor: Long, currency: String): Long = transactions.insert(
        SharedTransaction(
            amountMinor = amountMinor, merchantName = merchant, category = "Shopping",
            transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = 1_000L, currency = currency
        )
    )

    private suspend fun names(id: Long) = tags.tagsOf(id).map { it.name }

    private suspend fun inUse() = tags.tagsInUse().associate { it.name to it.transactionCount }

    @Test
    fun twoTagsOnOneRowAndOneOnAnotherFilterToTheRightRows() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val taxi = row("Test Taxi", 1_250, "USD")
        row("Test Market", 500, "JOD")

        tags.setTags(hotel, listOf("Trip", "Work"), 1L)
        tags.setTags(taxi, listOf(" trip "), 1L) // the same tag, typed differently

        assertEquals(listOf("Trip", "Work"), names(hotel))
        assertEquals(listOf("Trip"), names(taxi))
        assertEquals(mapOf("Trip" to 2, "Work" to 1), inUse())
        val trip = tags.tagsInUse().single { it.name == "Trip" }.id
        assertEquals(setOf(hotel, taxi), tags.transactionIdsWith(trip).toSet())
    }

    @Test
    fun savingTheSameTagsAgainChangesNothingAndATagLeftOutIsRemoved() = runTest {
        val id = row("Test Hotel", 10_005, "JOD")
        tags.setTags(id, listOf("Trip", "Work", "TRIP"), 1L)
        tags.setTags(id, listOf("Trip", "Work"), 2L) // a retried save

        assertEquals(listOf("Trip", "Work"), names(id))
        assertEquals(mapOf("Trip" to 1, "Work" to 1), inUse())

        tags.setTags(id, listOf("Trip"), 3L)
        assertEquals(listOf("Trip"), names(id))
        // Nothing carries Work any more, so it is gone.
        assertEquals(mapOf("Trip" to 1), inUse())

        tags.setTags(id, emptyList(), 4L)
        assertTrue(names(id).isEmpty())
        assertTrue(inUse().isEmpty())
    }

    @Test
    fun deletingARowRemovesItsTagsAndASecondDeleteChangesNothing() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val taxi = row("Test Taxi", 1_250, "USD")
        tags.setTags(hotel, listOf("Trip", "Work"), 1L)
        tags.setTags(taxi, listOf("Trip"), 1L)

        transactions.softDelete(hotel, 2L)
        transactions.softDelete(hotel, 3L)

        // The soft delete fires no cascade: the links went in the delete itself.
        assertTrue(names(hotel).isEmpty())
        assertEquals(mapOf("Trip" to 1), inUse())
        assertFailsWith<TransactionGoneException> { tags.setTags(hotel, listOf("Trip"), 4L) }
        assertEquals(mapOf("Trip" to 1), inUse())
    }

    @Test
    fun tagsRoundTripThroughABackupAndRestoringTwiceLeavesOneCopy() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        row("Test Market", 500, "JOD")
        tags.setTags(hotel, listOf("Trip", "Work"), 1L)
        val exported = db.backupDao().read().toSnapshot()
        assertEquals(listOf("Trip", "Work"), exported.transactions.single { it.merchantName == "Test Hotel" }.tags)

        tags.setTags(hotel, listOf("Other"), 2L)
        db.backupDao().replace(exported.toTables(nowEpochMillis = 5L))
        db.backupDao().replace(exported.toTables(nowEpochMillis = 6L))

        val restored = db.backupDao().read().toSnapshot().transactions
        assertEquals(listOf("Trip", "Work"), restored.single { it.merchantName == "Test Hotel" }.tags)
        assertEquals(emptyList(), restored.single { it.merchantName == "Test Market" }.tags)
        assertEquals(mapOf("Trip" to 1, "Work" to 1), inUse())
    }

    @Test
    fun aBackupMadeBeforeTagsRestoresRowsWithNone() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        tags.setTags(hotel, listOf("Trip"), 1L)
        val old = db.backupDao().read().toSnapshot().let { snapshot ->
            snapshot.copy(transactions = snapshot.transactions.map { it.copy(tags = emptyList()) })
        }

        db.backupDao().replace(old.toTables(nowEpochMillis = 5L))

        assertTrue(inUse().isEmpty())
        db.backupDao().replace(SharedBackupTables(emptyList(), emptyList(), emptyList(), emptyList()))
        assertTrue(inUse().isEmpty())
    }

    @Test
    fun theMigrationBuildsTheSameTablesRoomDoes() = runTest {
        // What Room created for a fresh install, as SQLite stored it.
        val stored = db.useReaderConnection { connection ->
            connection.usePrepared(
                "SELECT sql FROM sqlite_master WHERE tbl_name IN ('shared_tags', 'shared_transaction_tags') AND sql IS NOT NULL ORDER BY name"
            ) { statement ->
                buildList { while (statement.step()) add(statement.getText(0)) }
            }
        }
        // SQLite keeps a CREATE as written, minus IF NOT EXISTS.
        val migrated = SharedDatabase.TAG_TABLES.map { it.replace("IF NOT EXISTS ", "") }
        assertEquals(migrated.sorted(), stored.sorted())
    }
}
