package com.pennywiseai.tracker.data.database

import androidx.room3.RoomDatabaseConstructor

// Room KSP generates the actual per target; iOS has no reflection to find PennyWiseDatabase_Impl.
@Suppress("KotlinNoActualForExpect")
expect object PennyWiseDatabaseConstructor : RoomDatabaseConstructor<PennyWiseDatabase> {
    override fun initialize(): PennyWiseDatabase
}
