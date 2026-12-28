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

/** 81→82 (#1750) adds what a budget is limited to: null, so every existing budget counts what it did. */
class BudgetScopeMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")

    @After
    fun close() = connection.close()

    @Test
    fun `existing budgets keep counting every account`() = runBlocking {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val table = Json.parseToJsonElement(File(dir, "81.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }.single { it["tableName"]!!.jsonPrimitive.content == "budgets" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "budgets"))
        connection.execSQL(
            "INSERT INTO budgets (name, limit_amount, period_type, start_date, end_date, created_at, updated_at) VALUES " +
                "('Monthly', '5000', 'MONTHLY', '2026-12-01', '2026-12-31', '2026-12-01T00:00:00', '2026-12-01T00:00:00')"
        )

        PennyWiseDatabase_AutoMigration_81_82_Impl().migrate(connection)

        connection.prepare("SELECT scope_profile_id IS NULL AND scope_accounts IS NULL, limit_amount FROM budgets").use {
            assertTrue(it.step())
            assertEquals(1L, it.getLong(0))
            assertEquals("5000", it.getText(1))
        }
    }
}
