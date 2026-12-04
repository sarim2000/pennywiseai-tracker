package com.pennywiseai.tracker.data.database

import android.content.Context
import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.di.DatabaseCallback
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * The installed database keeps its identity when the code that opens it moves into a shared
 * (KMP) module. The same file, opened by path with no Context, reads and writes what the app's
 * builder wrote, and no open changes `user_version`, Room's identity hash or the stored schema.
 *
 * The app's driver, AndroidSQLiteDriver, needs a device, so both builders here use the bundled
 * SQLite: this pins the builder, the file and the schema, not the engine (FullUpgradeTest
 * covers that on the oldest supported SQLite).
 */
class DatabaseFileIdentityTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = mockk<Context>(relaxed = true) {
        every { getDatabasePath(any()) } answers { File(folder.root, firstArg<String>()) }
        every { getSystemService(any<String>()) } returns null
    }
    private val schema = exportedSchema(SCHEMA_VERSION)
    private val released = FileIdentity(
        userVersion = SCHEMA_VERSION.toLong(),
        identityHash = schema["identityHash"]!!.jsonPrimitive.content,
        ddl = emptyList(),
    )

    @Test
    fun `a file from the released schema opens through either builder unchanged`() = runBlocking {
        val file = context.getDatabasePath(PennyWiseDatabase.DATABASE_NAME)
        createDatabaseFromSchema(file, SCHEMA_VERSION)
        val before = identityOf(file)
        assertEquals(released, before.copy(ddl = emptyList()))

        openAsApp().use { db ->
            db.transactionDao().insertTransaction(row(1, "250.50"))
            assertEquals(OPENED, db.pragmas())
        }
        assertEquals(before, identityOf(file))

        openByPath(file).use { db ->
            assertEquals(BigDecimal("250.50"), db.transactionDao().getTransactionById(1)!!.amount)
            db.transactionDao().insertTransaction(row(2, "19.90"))
            assertEquals(OPENED, db.pragmas())
        }
        assertEquals(before, identityOf(file))

        openAsApp().use { db -> assertEquals(BigDecimal("19.90"), db.transactionDao().getTransactionById(2)!!.amount) }
        assertEquals(before, identityOf(file))

        // The same stored text, whichever builder wrote the row.
        assertEquals(
            listOf(listOf("250.50", "2026-01-15T12:00:00"), listOf("19.90", "2026-01-15T12:00:00")),
            BundledSQLiteDriver().open(file.absolutePath).use { it.rows("SELECT amount, date_time FROM transactions ORDER BY id") },
        )
        // No second database: only the file and its sidecars (-wal, -shm, and Room's .lck open lock).
        assertTrue(folder.root.list()!!.all { it.startsWith(PennyWiseDatabase.DATABASE_NAME) })
    }

    @Test
    fun `a fresh install writes the exported schema, whichever builder creates the file`() = runBlocking {
        val fromSchema = File(folder.newFolder("released"), PennyWiseDatabase.DATABASE_NAME)
        createDatabaseFromSchema(fromSchema, SCHEMA_VERSION)
        val expected = identityOf(fromSchema)

        val byApp = context.getDatabasePath(PennyWiseDatabase.DATABASE_NAME)
        openAsApp().use { it.seeded() }
        val byPath = File(folder.newFolder("shared"), PennyWiseDatabase.DATABASE_NAME)
        openByPath(byPath).use { it.seeded() }

        assertEquals(expected, identityOf(byApp))
        assertEquals(expected, identityOf(byPath))
        openByPath(byApp).use { assertTrue(it.categoryDao().getAllCategoriesList().isNotEmpty()) }
        openAsApp().use { assertEquals(listOf(1L, 2L), it.profileDao().getAllProfiles().map { p -> p.id }.sorted()) }
    }

    /** As `DatabaseModule` builds it, on the bundled SQLite instead of the system one. */
    private fun openAsApp(): PennyWiseDatabase =
        Room.databaseBuilder(context, PennyWiseDatabase::class.java, PennyWiseDatabase.DATABASE_NAME)
            .addMigrations(*PennyWiseMigrations.ALL_MIGRATIONS)
            .setDriver(BundledSQLiteDriver())
            .addCallback(DatabaseCallback())
            .build()

    private data class FileIdentity(val userVersion: Long, val identityHash: String, val ddl: List<List<String?>>)

    private fun identityOf(file: File): FileIdentity = BundledSQLiteDriver().open(file.absolutePath).use { c ->
        FileIdentity(
            userVersion = c.rows("PRAGMA user_version").single().single()!!.toLong(),
            identityHash = c.rows("SELECT identity_hash FROM room_master_table WHERE id = 42").single().single()!!,
            ddl = c.rows(
                "SELECT type, name, tbl_name, sql FROM sqlite_master " +
                    "WHERE name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table') ORDER BY type, name"
            ),
        )
    }

    private suspend fun PennyWiseDatabase.pragmas(): List<String?> = useReaderConnection { c ->
        listOf("journal_mode", "foreign_keys").map { c.usePrepared("PRAGMA $it") { s -> s.step(); s.getText(0) } }
    }

    private suspend fun PennyWiseDatabase.seeded() {
        assertTrue(categoryDao().getAllCategoriesList().isNotEmpty())
    }

    private fun row(id: Long, amount: String) = TransactionEntity(
        id = id,
        amount = BigDecimal(amount),
        merchantName = "Synthetic Shop",
        category = "Others",
        transactionType = TransactionType.EXPENSE,
        dateTime = DAY,
        transactionHash = "identity-$id",
        createdAt = DAY,
        updatedAt = DAY,
    )

    private inline fun <R> PennyWiseDatabase.use(block: (PennyWiseDatabase) -> R): R =
        try { block(this) } finally { close() }

    private companion object {
        val DAY: LocalDateTime = LocalDateTime.of(2026, 1, 15, 12, 0)
        val OPENED = listOf("wal", "1")
    }
}
