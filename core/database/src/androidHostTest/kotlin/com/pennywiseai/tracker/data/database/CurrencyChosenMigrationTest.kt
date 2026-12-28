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
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * [PennyWiseMigrations.MIGRATION_80_81] (#1865): adds currency_chosen and sets it on every
 * row of an account no SMS wrote to, never touching an amount or a currency. Runs on a real
 * SQLite, over account_balances as version 80 creates it.
 */
class CurrencyChosenMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")
    private var nextSecond = 0

    @Before
    fun createTable() {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val table = Json.parseToJsonElement(File(dir, "80.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == "account_balances" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "account_balances"))
    }

    @After
    fun close() = connection.close()

    @Test
    fun `a hand-made card is flagged on every row, an account with any SMS row is not`() {
        // A USD card added by hand, then a spend: its newest row is a TRANSACTION row.
        row("HDFC Bank", "1111", "MANUAL", "USD", sms = null)
        row("HDFC Bank", "1111", "TRANSACTION", "USD", sms = null)
        // An SMS account, one manual "Update balance" on top.
        row("HDFC Bank", "2222", "TRANSACTION", "INR", sms = "debited")
        row("HDFC Bank", "2222", "MANUAL", "INR", sms = null)
        // A card rebuilt from SMS that stated a balance: no SMS text kept, nothing typed by hand.
        row("IDFC Bank", "3333", "TRANSACTION", "EUR", sms = null)

        migrate()

        assertEquals(listOf(0L), flags("3333"))

        assertEquals(listOf(1L, 1L), flags("1111"))
        assertEquals(listOf(0L, 0L), flags("2222"))
        // Same currencies and amounts as before.
        assertEquals(listOf("USD", "USD", "INR", "INR", "EUR"), column("currency"))
        assertEquals(listOf("10", "10", "10", "10", "10"), column("balance"))
    }

    @Test
    fun `running it twice is harmless`() {
        row("Cash", "CASH", "MANUAL", "EUR", sms = null)
        migrate()
        migrate()
        assertEquals(listOf(1L), flags("CASH"))
    }

    private fun migrate() = runBlocking { PennyWiseMigrations.MIGRATION_80_81.migrate(connection) }

    private fun row(bank: String, last4: String, source: String, currency: String, sms: String?) {
        connection.prepare(
            "INSERT INTO account_balances (bank_name, account_last4, balance, timestamp, sms_source, source_type, created_at, currency) " +
                "VALUES (?, ?, '10', ?, ?, ?, '2026-12-01T00:00:00', ?)"
        ).use {
            it.bindText(1, bank)
            it.bindText(2, last4)
            it.bindText(3, "2026-12-01T00:00:%02d".format(nextSecond++))
            if (sms == null) it.bindNull(4) else it.bindText(4, sms)
            it.bindText(5, source)
            it.bindText(6, currency)
            it.step()
        }
    }

    private fun flags(last4: String): List<Long> =
        connection.prepare("SELECT currency_chosen FROM account_balances WHERE account_last4 = ? ORDER BY id").use {
            it.bindText(1, last4)
            buildList { while (it.step()) add(it.getLong(0)) }
        }

    private fun column(name: String): List<String> =
        connection.prepare("SELECT $name FROM account_balances ORDER BY id").use {
            buildList { while (it.step()) add(it.getText(0)) }
        }
}
