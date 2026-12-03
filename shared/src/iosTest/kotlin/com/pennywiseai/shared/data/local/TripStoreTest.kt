package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.dao.TransactionGoneException
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.RoomSharedTransactionRepository
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.toItem
import com.pennywiseai.shared.domain.trips.InvalidTripException
import com.pennywiseai.shared.domain.trips.Trips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Trips on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class TripStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val transactions = RoomSharedTransactionRepository(db.transactionDao(), db.ledgerDao())
    private val trips = db.tripDao()

    @AfterTest
    fun close() = db.close()

    private suspend fun row(
        merchant: String,
        amountMinor: Long,
        currency: String,
        type: SharedTransactionType = SharedTransactionType.EXPENSE
    ): Long = transactions.insert(
        SharedTransaction(
            amountMinor = amountMinor, merchantName = merchant, category = "Travel",
            transactionType = type, occurredAtEpochMillis = 1_000L, currency = currency
        )
    )

    private suspend fun trip(uid: String, name: String = "Test Trip", start: Long? = null, end: Long? = null): Long =
        trips.create(SharedTripEntity(uid = uid, name = name, startEpochMillis = start, endEpochMillis = end, createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L))

    /** Each trip's rows, as the facade reads them. */
    private suspend fun membersOf(tripId: Long): List<Long> =
        trips.members().filter { it.groupId == tripId }.map { it.transactionId }.sorted()

    private suspend fun spent(tripId: Long): List<CurrencyTotal> {
        val ids = membersOf(tripId).toSet()
        return Trips.spent(transactions.observeTransactions().first().filter { it.id in ids }.map { it.toItem() })
    }

    @Test
    fun automaticAssignmentRequiresAnActiveWindowAndEligibleSpending() = runTest {
        val now = 1_782_913_200_000L
        val today = Trips.storedDay(now, TimeZone.currentSystemDefault())
        val id = trips.create(
            SharedTripEntity(
                uid = "automatic-fixture", name = "Test Trip", startEpochMillis = today, endEpochMillis = today,
                createdAtEpochMillis = now, updatedAtEpochMillis = now, automaticAssignment = true
            )
        )
        assertFailsWith<InvalidTripException> {
            trips.create(
                SharedTripEntity(
                    uid = "overlap-fixture", name = "Overlapping Trip", startEpochMillis = today,
                    createdAtEpochMillis = now, updatedAtEpochMillis = now, automaticAssignment = true
                )
            )
        }
        val expense = automaticRow(now, now)
        val credit = automaticRow(now, now, type = "CREDIT")
        val income = automaticRow(now, now, type = "INCOME")
        val older = automaticRow(now - 86_400_000, now)
        val excluded = automaticRow(now, now, excluded = true)
        assertEquals(listOf(expense, credit), membersOf(id))
        assertNull(trips.tripOf(income))
        assertNull(trips.tripOf(older))
        assertNull(trips.tripOf(excluded))
        assertEquals(1, trips.stopAutomaticAssignment(id, now))
        assertNull(trips.tripOf(automaticRow(now, now)))
    }

    @Test
    fun explicitRemovalKeepsBothKindsOfOptOutThroughABackupAndAddingClearsIt() = runTest {
        val now = 1_782_913_200_000L
        val today = Trips.storedDay(now, TimeZone.currentSystemDefault())
        val id = trips.create(
            SharedTripEntity(
                uid = "exclusion-fixture", name = "Test Trip", startEpochMillis = today,
                createdAtEpochMillis = now, updatedAtEpochMillis = now, automaticAssignment = true
            )
        )
        val first = automaticRow(now, now)
        val next = automaticRow(now, now, hash = "trip-test-hash")
        trips.setTrip(first, null)
        trips.setTrip(next, null)
        assertEquals(setOf(first, next), trips.excludedTransactionIds(id).toSet())
        db.ledgerDao().softDelete(next, now)

        val backup = db.backupDao().read().toSnapshot()
        val saved = backup.trips!!.single()
        assertEquals(setOf(0, null), saved.exclusions.map { it.sourceTransactionIndex }.toSet())
        assertTrue(saved.exclusions.any { it.transactionHash == "trip-test-hash" })
        db.backupDao().replace(backup.toTables(now))
        val restored = trips.trips().single()
        assertTrue(restored.automaticAssignment)
        val source = db.backupDao().read().transactions.single().id
        assertEquals(listOf(source), trips.excludedTransactionIds(restored.id))
        assertEquals(1, trips.addAll(restored.id, listOf(source)))
        assertTrue(trips.excludedTransactionIds(restored.id).isEmpty())
        assertEquals(listOf(source), membersOf(restored.id))
    }

    private suspend fun automaticRow(
        occurredAt: Long,
        now: Long,
        type: String = "EXPENSE",
        excluded: Boolean = false,
        hash: String? = null
    ): Long = db.ledgerDao().insert(
        SharedTransactionEntity(
            amountMinor = 1005, merchantName = "Automatic trip fixture", category = "Travel", currency = "JOD",
            transactionType = type, occurredAtEpochMillis = occurredAt, excludedFromAnalytics = excluded, transactionHash = hash
        ),
        opensAccount = false, now = now, resolvesUnrecognizedSmsId = null, sourceSmsBody = null
    )

    @Test
    fun aTripWithJodAndUsdRowsShowsTwoTotals() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val taxi = row("Test Taxi", 2_500, "USD")
        val market = row("Test Market", 20_000, "JOD")
        row("Test Elsewhere", 99_000, "JOD") // not in the trip
        val id = trip("trip-1")

        assertEquals(3, trips.addAll(id, listOf(hotel, taxi, market)))

        assertEquals(listOf(CurrencyTotal("JOD", 30_005), CurrencyTotal("USD", 2_500)), spent(id))
    }

    @Test
    fun addingTheSameRowsAgainChangesNothingAndNeverTakesARowFromAnotherTrip() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val taxi = row("Test Taxi", 2_500, "USD")
        val first = trip("trip-1")
        val second = trip("trip-2")
        trips.addAll(first, listOf(hotel))

        assertEquals(1, trips.addAll(second, listOf(hotel, taxi, taxi)))
        assertEquals(0, trips.addAll(second, listOf(hotel, taxi))) // a retried add

        assertEquals(listOf(hotel), membersOf(first))
        assertEquals(listOf(taxi), membersOf(second))
    }

    @Test
    fun aTransferCantJoinATripAndAnEditIntoATransferTakesItOut() = runTest {
        val leg = row("Test Move", 5_000, "JOD", SharedTransactionType.TRANSFER)
        val hotel = row("Test Hotel", 10_005, "JOD")
        val id = trip("trip-1")

        assertEquals(0, trips.addAll(id, listOf(leg)))
        assertFailsWith<InvalidTripException> { trips.setTrip(leg, id) }

        trips.setTrip(hotel, id)
        transactions.update(transactions.getById(hotel)!!.copy(transactionType = SharedTransactionType.TRANSFER))
        assertTrue(membersOf(id).isEmpty())
    }

    @Test
    fun movingARowPutsItInOneTripAndAnyOtherEditKeepsItThere() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val first = trip("trip-1")
        val second = trip("trip-2")

        trips.setTrip(hotel, first)
        trips.setTrip(hotel, second)
        trips.setTrip(hotel, second) // again: nothing changes
        assertTrue(membersOf(first).isEmpty())
        assertEquals(listOf(hotel), membersOf(second))
        assertEquals(second, trips.tripOf(hotel)?.id)

        // An edit of the row's own fields rebuilds it, but its trip is kept beside it.
        transactions.update(transactions.getById(hotel)!!.copy(merchantName = "Test Inn", amountMinor = 12_000))
        assertEquals(listOf(hotel), membersOf(second))

        trips.setTrip(hotel, null)
        assertNull(trips.tripOf(hotel))
    }

    @Test
    fun deletingARowTakesItOutAndASecondDeleteChangesNothing() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val taxi = row("Test Taxi", 2_500, "USD")
        val id = trip("trip-1")
        trips.addAll(id, listOf(hotel, taxi))

        transactions.softDelete(hotel, 2L)
        transactions.softDelete(hotel, 3L)

        assertEquals(listOf(taxi), membersOf(id))
        assertEquals(listOf(CurrencyTotal("USD", 2_500)), spent(id))
        assertFailsWith<TransactionGoneException> { trips.setTrip(hotel, id) }
        assertEquals(0, trips.addAll(id, listOf(hotel)))
    }

    @Test
    fun changingDatesKeepsItsRowsAndDeletingATripKeepsTheTransactions() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val id = trip("trip-1", start = 100L, end = 200L)
        trips.addAll(id, listOf(hotel))

        trips.update(id, " Test Trip 2 ", "  ", 5_000L, 6_000L, now = 9L)
        assertEquals("Test Trip 2", trips.trip(id)?.name)
        assertNull(trips.trip(id)?.note)
        assertEquals(listOf(hotel), membersOf(id))
        assertFailsWith<InvalidTripException> { trips.update(id, "Test Trip", null, 6_000L, 5_000L, now = 10L) }

        trips.delete(id)
        trips.delete(id)
        assertNull(trips.trip(id))
        assertTrue(trips.members().isEmpty())
        assertEquals(10_005L, transactions.getById(hotel)?.amountMinor)
        assertFailsWith<InvalidTripException> { trips.addAll(id, listOf(hotel)) }
    }

    @Test
    fun savingTheSameNewTripTwiceAddsOne() = runTest {
        val id = trip("trip-1")
        assertEquals(id, trip("trip-1", name = "Changed"))
        assertEquals(listOf("Test Trip"), trips.trips().map { it.name })
        assertFailsWith<InvalidTripException> { trip("trip-2", name = " ") }
        val openEnded = trip("trip-3", start = 100L)
        assertEquals(100L, trips.trip(openEnded)?.startEpochMillis)
        assertNull(trips.trip(openEnded)?.endEpochMillis)
        assertEquals(openEnded, trip("trip-3", start = 100L))
        assertFailsWith<InvalidTripException> { trip("trip-4", end = 100L) }
        assertFailsWith<InvalidTripException> { trip("trip-5", start = 200L, end = 100L) }
    }

    @Test
    fun tripsRoundTripThroughABackupAndRestoringTwiceLeavesOneCopy() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val taxi = row("Test Taxi", 2_500, "USD")
        row("Test Market", 500, "JOD")
        val id = trip("trip-1", start = 100L, end = 200L)
        trip("trip-2", name = "Test Empty Trip")
        trips.addAll(id, listOf(hotel, taxi))
        val exported = db.backupDao().read().toSnapshot()
        assertEquals("trip-1", exported.transactions.single { it.merchantName == "Test Hotel" }.tripUid)

        trips.delete(id)
        db.backupDao().replace(exported.toTables(nowEpochMillis = 5L))
        db.backupDao().replace(exported.toTables(nowEpochMillis = 6L))

        val restored = trips.trips()
        assertEquals(setOf("trip-1", "trip-2"), restored.map { it.uid }.toSet())
        val back = restored.single { it.uid == "trip-1" }
        assertEquals(100L to 200L, back.startEpochMillis to back.endEpochMillis)
        assertEquals(listOf(CurrencyTotal("JOD", 10_005), CurrencyTotal("USD", 2_500)), spent(back.id))
        assertNull(db.backupDao().read().toSnapshot().transactions.single { it.merchantName == "Test Market" }.tripUid)
    }

    @Test
    fun aBackupMadeBeforeTripsKeepsTheTripsButNotTheirRows() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        val id = trip("trip-1")
        trips.addAll(id, listOf(hotel))
        val old = db.backupDao().read().toSnapshot().let { snapshot ->
            snapshot.copy(trips = null, transactions = snapshot.transactions.map { it.copy(tripUid = null) })
        }

        db.backupDao().replace(old.toTables(nowEpochMillis = 5L))

        assertEquals(listOf("trip-1"), trips.trips().map { it.uid })
        assertTrue(trips.members().isEmpty())
    }

    @Test
    fun aRowInATripTheBackupDoesntHaveRefusesTheWholeFile() = runTest {
        val hotel = row("Test Hotel", 10_005, "JOD")
        trips.addAll(trip("trip-1"), listOf(hotel))
        val snapshot = db.backupDao().read().toSnapshot()

        // Whether its trips list is empty or missing altogether.
        assertFailsWith<InvalidTripException> { db.backupDao().replace(snapshot.copy(trips = emptyList()).toTables(nowEpochMillis = 5L)) }
        assertFailsWith<InvalidTripException> { db.backupDao().replace(snapshot.copy(trips = null).toTables(nowEpochMillis = 5L)) }
        assertEquals(listOf(hotel), trips.members().map { it.transactionId })
    }

    @Test
    fun theMigrationBuildsTheSameTablesRoomDoes() = runTest {
        val queries = listOf("shared_transaction_groups", "shared_transaction_group_members", "shared_trip_exclusions").map { table ->
            """
            SELECT 'column:' || name || ':' || type || ':' || "notnull" || ':' || COALESCE(dflt_value, '') || ':' || pk
              FROM pragma_table_info('$table')
            UNION ALL
            SELECT 'foreign key:' || "table" || ':' || "from" || ':' || "to" || ':' || on_update || ':' || on_delete
              FROM pragma_foreign_key_list('$table')
            UNION ALL
            SELECT 'index:' || i.name || ':' || i."unique" || ':' || ix.seqno || ':' || ix.name
              FROM pragma_index_list('$table') i JOIN pragma_index_info(i.name) ix
            ORDER BY 1
            """.trimIndent()
        }
        val stored = db.useReaderConnection { connection ->
            queries.map { sql ->
                connection.usePrepared(sql) { statement ->
                    buildList { while (statement.step()) add(statement.getText(0)) }
                }
            }
        }
        val migrated = BundledSQLiteDriver().open(":memory:").use { connection ->
            connection.execSQL("CREATE TABLE shared_transactions(id INTEGER PRIMARY KEY)")
            connection.execSQL("CREATE TABLE shared_categories(id INTEGER PRIMARY KEY)")
            SharedDatabase.MIGRATION_9_10.migrate(connection)
            SharedDatabase.MIGRATION_13_14.migrate(connection)
            queries.map { sql ->
                connection.prepare(sql).use { statement ->
                    buildList { while (statement.step()) add(statement.getText(0)) }
                }
            }
        }
        assertEquals(migrated, stored)
    }
}
