package com.pennywiseai.spike

import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteDriver
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.PennyWiseDatabaseConstructor
import com.pennywiseai.tracker.data.database.PennyWiseMigrations
import com.pennywiseai.tracker.di.DatabaseCallback
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.withTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The copied PennyWiseDatabase on one driver: first-run seeding, what RoomCompat.withTransaction
 * and the connection pool do, and the connection's settings. Each platform's subclass names the
 * driver and what it expects where the drivers differ; [report] lines are the spike doc's table.
 */
abstract class DriverBehaviour {
    abstract val driver: SQLiteDriver
    abstract val driverName: String
    abstract fun databasePath(name: String): String

    /** What a caught failure inside a nested withTransaction leaves behind (see the test). */
    abstract val expectedNestedFailure: String

    private val opened = mutableListOf<PennyWiseDatabase>()

    @AfterTest
    fun close() = opened.forEach { it.close() }

    private fun open(name: String): PennyWiseDatabase =
        Room.databaseBuilder(databasePath(name)) { PennyWiseDatabaseConstructor.initialize() }
            .setDriver(driver)
            .addMigrations(*PennyWiseMigrations.ALL_MIGRATIONS)
            .addCallback(DatabaseCallback())
            .build()
            .also(opened::add)

    // Kotlin/Native's linker crashes on a suspend call whose receiver is PennyWiseDatabase
    // (see the spike doc), so the database is a parameter here, and RoomDatabase where it
    // has to be a receiver.
    private suspend fun addCategory(db: PennyWiseDatabase, name: String) =
        db.categoryDao().insertCategory(CategoryEntity(name = name, color = "#000000"))

    private suspend fun spikeCategories(db: PennyWiseDatabase) =
        db.categoryDao().getAllCategoriesList().map { it.name }.filter { it.startsWith("spike ") }.sorted()

    @Test
    fun aNewFileIsSeededByTheAppsCallback() = runTest {
        val seeded = withContext(Dispatchers.Default) {
            val db = open("seeded.db")
            val categories = db.categoryDao().getAllCategoriesList()
            Triple(categories.map { it.name }.toSet(), db.profileDao().getAllProfiles().map { it.id }.sorted(), categories.first().createdAt)
        }
        report("seeded created_at (datetime('now'), read back)", seeded.third.toString())
        assertEquals(DefaultCategoryData.ALL.map { it.name }.toSet(), seeded.first)
        assertEquals(listOf(1L, 2L), seeded.second)
    }

    @Test
    fun nestedFailureCaughtInsideAnOuterTransaction() = runTest {
        val outcome = withContext(Dispatchers.Default) {
            val db = open("nested.db")
            val room: RoomDatabase = db
            val thrown = runCatching {
                room.withTransaction {
                    addCategory(db, "spike outer 1")
                    runCatching { room.withTransaction { addCategory(db, "spike inner"); error("inner failure") } }
                    addCategory(db, "spike outer 2")
                }
            }.exceptionOrNull()
            "threw=${thrown?.let { it::class.simpleName }} kept=${spikeCategories(db)}"
        }
        report("nested failure", outcome)
        assertEquals(expectedNestedFailure, outcome)
    }

    @Test
    fun readOutsideAnOpenWriteTransaction() = runTest {
        val seen = withContext(Dispatchers.Default) {
            val db = open("isolation.db")
            val room: RoomDatabase = db
            addCategory(db, "spike committed")
            val written = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val writer = launch {
                room.withTransaction {
                    addCategory(db, "spike uncommitted")
                    written.complete(Unit)
                    release.await()
                }
            }
            written.await()
            val read = withTimeoutOrNull(5_000) { spikeCategories(db) }
            release.complete(Unit)
            writer.join()
            read
        }
        report("read during write", seen.toString())
        // WAL on both: another coroutine reads the last commit, without waiting for the writer.
        assertEquals(listOf("spike committed"), seen)
    }

    @Test
    fun connectionSettings() = runTest {
        val settings = withContext(Dispatchers.Default) {
            val room: RoomDatabase = open("settings.db")
            room.useReaderConnection { c ->
                listOf(
                    "journal_mode" to "PRAGMA journal_mode",
                    "foreign_keys" to "PRAGMA foreign_keys",
                    "synchronous" to "PRAGMA synchronous",
                    "busy_timeout" to "PRAGMA busy_timeout",
                    "recursive_triggers" to "PRAGMA recursive_triggers",
                    "sqlite_version" to "SELECT sqlite_version()",
                    "lower('ÄÖ')" to "SELECT lower('ÄÖ')",
                    "upper('straße')" to "SELECT upper('straße')",
                    "'é' LIKE 'É'" to "SELECT 'é' LIKE 'É'",
                    "'É' = 'é' COLLATE NOCASE" to "SELECT 'É' = 'é' COLLATE NOCASE",
                ).associate { (name, sql) -> name to c.usePrepared(sql) { s -> s.step(); s.getText(0) } }
            }
        }
        settings.forEach { (name, value) -> report(name, value) }
        assertEquals("wal", settings["journal_mode"])
        assertEquals("1", settings["foreign_keys"])
    }

    private fun report(name: String, value: String) = println("S4[$driverName] $name: $value")
}
