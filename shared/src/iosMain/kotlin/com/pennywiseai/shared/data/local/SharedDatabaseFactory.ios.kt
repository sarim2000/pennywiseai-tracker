package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.SharedDataGraph
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory

actual class SharedDatabaseFactory actual constructor() {
    actual fun createDatabase(): SharedDatabase = createDatabase(SharedDataGraph.DEFAULT_PROFILE_ID)

    internal actual fun createDatabase(profileId: String): SharedDatabase {
        val key = SharedDataGraph.normalizeProfileId(profileId)
        val fileName = if (key == SharedDataGraph.DEFAULT_PROFILE_ID) SharedDatabase.DATABASE_NAME else "pennywise_profile_$key.db"
        val dbPath = documentsDatabasePath(fileName)

        // No destructive fallback: this is a finance database — a schema bump
        // must ship a Migration or fail loudly in development, never silently
        // wipe the user's data. The schema was born at version 2; add each
        // migration here as the version grows.
        return Room.databaseBuilder<SharedDatabase>(name = dbPath)
            .addMigrations(
                SharedDatabase.MIGRATION_2_3,
                SharedDatabase.MIGRATION_3_4,
                SharedDatabase.MIGRATION_4_5,
                SharedDatabase.MIGRATION_5_6,
                SharedDatabase.MIGRATION_6_7,
                SharedDatabase.MIGRATION_7_8,
                SharedDatabase.MIGRATION_8_9,
                SharedDatabase.MIGRATION_9_10,
                SharedDatabase.MIGRATION_10_11,
                SharedDatabase.MIGRATION_11_12,
                SharedDatabase.MIGRATION_12_13,
                SharedDatabase.MIGRATION_13_14,
                SharedDatabase.MIGRATION_14_15,
                SharedDatabase.MIGRATION_15_16,
                SharedDatabase.MIGRATION_16_17,
                SharedDatabase.MIGRATION_17_18,
                SharedDatabase.MIGRATION_18_19,
                SharedDatabase.MIGRATION_19_20,
                SharedDatabase.MIGRATION_20_21,
                SharedDatabase.MIGRATION_21_22
            )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.Default)
            .build()
    }
}

/** Foundation can return a home directory before its Documents subdirectory exists. */
@OptIn(ExperimentalForeignApi::class)
internal fun documentsDatabasePath(fileName: String, homeDirectory: String = NSHomeDirectory()): String {
    val documents = "$homeDirectory/Documents"
    check(NSFileManager.defaultManager.createDirectoryAtPath(
        path = documents,
        withIntermediateDirectories = true,
        attributes = null,
        error = null
    )) { "Unable to create the ledger Documents directory" }
    return "$documents/$fileName"
}
