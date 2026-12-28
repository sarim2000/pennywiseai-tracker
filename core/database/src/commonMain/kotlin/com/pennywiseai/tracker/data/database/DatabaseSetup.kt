package com.pennywiseai.tracker.data.database

import androidx.room3.RoomDatabase

/**
 * What every platform's builder needs besides its own file location and SQLite driver:
 * the migrations and the first-run rows. One place, so Android and iOS can't drift.
 */
fun RoomDatabase.Builder<PennyWiseDatabase>.withPennyWiseSetup(): RoomDatabase.Builder<PennyWiseDatabase> =
    addMigrations(*PennyWiseMigrations.ALL_MIGRATIONS).addCallback(DatabaseCallback())
