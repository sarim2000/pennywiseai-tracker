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

/** 84→85 (#2027) adds the loan an EMI pays: null, so no existing bill is linked to one. */
class LoanEmiMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")

    @After
    fun close() = connection.close()

    @Test
    fun `existing bills keep their plan and link to no loan`() = runBlocking {
        val dir = listOf("schemas", "app/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val table = Json.parseToJsonElement(File(dir, "84.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }.single { it["tableName"]!!.jsonPrimitive.content == "subscriptions" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "subscriptions"))
        connection.execSQL(
            "INSERT INTO subscriptions (merchant_name, amount, next_payment_date, state, created_at, updated_at, total_payments, payments_made) VALUES " +
                "('Home loan EMI', '24500', '2027-01-10', 'ACTIVE', '2026-12-01T00:00:00', '2026-12-01T00:00:00', 180, 42)"
        )

        PennyWiseDatabase_AutoMigration_84_85_Impl().migrate(connection)

        connection.prepare("SELECT loan_account IS NULL, amount, total_payments, payments_made FROM subscriptions").use {
            assertTrue(it.step())
            assertEquals(1L, it.getLong(0))
            assertEquals("24500", it.getText(1))
            assertEquals(180L, it.getLong(2))
            assertEquals(42L, it.getLong(3))
        }
    }
}
