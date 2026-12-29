package com.pennywiseai.tracker.data.database

import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData

/**
 * Database callback to seed initial data when database is first created
 */
class DatabaseCallback : RoomDatabase.Callback() {
    override suspend fun onCreate(db: SQLiteConnection) {
        super.onCreate(db)

        // Seed default categories for new installations. Synchronous: Room 3
        // confines the connection to this call, so it can't be used from a
        // coroutine launched here.
        seedCategories(db)
        seedProfiles(db)
    }

    private fun seedCategories(db: SQLiteConnection) {
        val categories = DefaultCategoryData.ALL

        categories.forEachIndexed { index, seed ->
            db.execSQL("""
                INSERT OR IGNORE INTO categories (name, color, is_system, system_name, is_income, display_order, created_at, updated_at)
                VALUES (?, ?, 1, ?, ?, ?, datetime('now'), datetime('now'))
            """.trimIndent(), arrayOf<Any>(seed.name, seed.colorHex, seed.name, if (seed.isIncome) 1 else 0, index + 1))
        }
    }

    private fun seedProfiles(db: SQLiteConnection) {
        db.execSQL("INSERT OR IGNORE INTO profiles (id, name, color_hex, sort_order) VALUES (1, 'Personal', '#4CAF50', 0)")
        db.execSQL("INSERT OR IGNORE INTO profiles (id, name, color_hex, sort_order) VALUES (2, 'Business', '#2196F3', 1)")
    }
}
