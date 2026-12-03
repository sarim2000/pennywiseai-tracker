package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSHomeDirectory

actual class SharedDatabaseFactory actual constructor() {
    actual fun createDatabase(): SharedDatabase {
        val dbPath = "${NSHomeDirectory()}/Documents/${SharedDatabase.DATABASE_NAME}"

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
                SharedDatabase.MIGRATION_12_13
            )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.Default)
            .build()
    }
}
