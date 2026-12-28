package com.pennywiseai.tracker.data.database

import androidx.room3.RoomDatabaseConstructor

/** How iOS, which has no reflection, creates the generated database. Room's compiler writes the actuals. */
@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object PennyWiseDatabaseConstructor : RoomDatabaseConstructor<PennyWiseDatabase> {
    override fun initialize(): PennyWiseDatabase
}
