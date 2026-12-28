package com.pennywiseai.tracker.data.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 83→84 (#1695) adds the profile a goal is for: null, so every existing goal stays listed everywhere. */
class GoalProfileMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")

    @After
    fun close() = connection.close()

    @Test
    fun `existing goals stay in every profile`() = runBlocking {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val table = Json.parseToJsonElement(File(dir, "83.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }.single { it["tableName"]!!.jsonPrimitive.content == "goals" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "goals"))
        connection.execSQL(
            "INSERT INTO goals (uid, name, target_amount, currency, due_date, color, already_saved, is_archived, created_at, updated_at) VALUES " +
                "('u1', 'Trip', '5000', 'INR', '2027-12-31', '#1565C0', '250', 0, '2026-12-01T00:00:00', '2026-12-01T00:00:00')"
        )

        PennyWiseDatabase_AutoMigration_83_84_Impl().migrate(connection)

        connection.prepare("SELECT profile_id IS NULL, target_amount, already_saved FROM goals").use {
            assertTrue(it.step())
            assertEquals(1L, it.getLong(0))
            assertEquals("5000", it.getText(1))
            assertEquals("250", it.getText(2))
        }
    }
}
