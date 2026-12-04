package com.pennywiseai.shared.data.local

expect class SharedDatabaseFactory() {
    fun createDatabase(): SharedDatabase
    internal fun createDatabase(profileId: String): SharedDatabase
}
