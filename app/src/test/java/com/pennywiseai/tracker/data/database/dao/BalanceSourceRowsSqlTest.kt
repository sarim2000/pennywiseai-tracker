package com.pennywiseai.tracker.data.database.dao

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The "no real balance yet" hint's input ([BALANCE_SOURCE_ROWS_SQL]) run on a real
 * SQLite, over the tables as Room's latest exported schema creates them.
 */
class BalanceSourceRowsSqlTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")
    private val tables = mutableMapOf<String, JsonObject>()
    private var nextId = 1L

    @Before
    fun createTables() {
        val dir = listOf("schemas", "app/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val latest = dir.listFiles()!!.maxBy { it.nameWithoutExtension.toInt() }
        val entities = Json.parseToJsonElement(latest.readText()).jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject }
        for (name in listOf("transactions", "account_balances")) {
            val table = entities.first { it["tableName"]!!.jsonPrimitive.content == name }
            tables[name] = table
            connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name))
        }
    }

    @After
    fun close() = connection.close()

    @Test
    fun `an SMS that stated its balance anchors its account`() {
        val txn = transaction(balanceAfter = "5000")
        balance(BANK, "1111", txn, smsSource = "synthetic message")

        assertEquals(emptySet<Pair<String, String>>(), unanchored())
    }

    @Test
    fun `an SMS that stated no balance leaves its account unanchored`() {
        val txn = transaction(balanceAfter = null)
        balance(BANK, "1111", txn, smsSource = "synthetic message")

        assertEquals(setOf(BANK to "1111"), unanchored())
    }

    @Test
    fun `a row the app wrote doesn't take the stated balance of its transaction's SMS`() {
        val txn = transaction(balanceAfter = "5000")
        balance(BANK, "1111", txn, smsSource = "synthetic message")
        // Account 2222's own SMS stated nothing. The app then wrote it a row linked to the
        // transaction above (an edit's correction or a transfer leg): no sms_source.
        balance(BANK, "2222", transaction(balanceAfter = null), smsSource = "synthetic message", time = "11:00:00")
        balance(BANK, "2222", txn, smsSource = null)

        assertEquals(setOf(BANK to "2222"), unanchored())
    }

    @Test
    fun `manual, opening and balance-notice rows still anchor`() {
        balance(BANK, "3333", null, smsSource = null, sourceType = "MANUAL")
        balance(BANK, "4444", null, smsSource = null, sourceType = "OPENING")
        balance(BANK, "5555", null, smsSource = "synthetic notice", sourceType = null)

        assertEquals(emptySet<Pair<String, String>>(), unanchored())
    }

    private fun unanchored(): Set<Pair<String, String>> {
        val statement = connection.prepare(BALANCE_SOURCE_ROWS_SQL)
        val rows = mutableListOf<BalanceSourceRow>()
        try {
            val columns = statement.getColumnNames()
            while (statement.step()) {
                val stated = columns.indexOf("statedBalance")
                val type = columns.indexOf("sourceType")
                rows += BalanceSourceRow(
                    bankName = statement.getText(columns.indexOf("bankName")),
                    accountLast4 = statement.getText(columns.indexOf("accountLast4")),
                    sourceType = if (statement.isNull(type)) null else statement.getText(type),
                    statedBalance = if (statement.isNull(stated)) null else statement.getLong(stated) == 1L,
                )
            }
        } finally {
            statement.close()
        }
        return BalanceCalculator.unanchoredAccounts(rows)
    }

    private fun transaction(balanceAfter: String?): Long {
        val id = nextId++
        insert(
            "transactions",
            mapOf(
                "id" to id, "transaction_type" to "TRANSFER", "bank_name" to BANK, "account_number" to "1111",
                "balance_after" to balanceAfter, "date_time" to "2026-01-01T12:00:00", "transaction_hash" to "hash-$id",
                "amount" to "100", "currency" to "EGP",
            )
        )
        return id
    }

    private fun balance(
        bank: String,
        last4: String,
        transactionId: Long?,
        smsSource: String?,
        sourceType: String? = "TRANSACTION",
        time: String = "12:00:00",
    ) = insert(
        "account_balances",
        mapOf(
            "id" to nextId++, "bank_name" to bank, "account_last4" to last4, "balance" to "100",
            "timestamp" to "2026-01-01T$time", "transaction_id" to transactionId, "sms_source" to smsSource,
            "source_type" to sourceType, "currency" to "EGP",
        )
    )

    /** A row with these values, and a placeholder in every other required column. */
    private fun insert(tableName: String, values: Map<String, Any?>) {
        val required = tables.getValue(tableName)["fields"]!!.jsonArray.map { it.jsonObject }
            .filter { it["notNull"]?.jsonPrimitive?.content == "true" && it["defaultValue"] == null }
            .associate { field ->
                val placeholder: Any = if (field["affinity"]!!.jsonPrimitive.content == "INTEGER") 0 else "0"
                field["columnName"]!!.jsonPrimitive.content to placeholder
            }
            .filterKeys { it != "id" }
        val all = required + values
        val statement = connection.prepare(
            "INSERT INTO $tableName (${all.keys.joinToString { "`$it`" }}) VALUES (${all.keys.joinToString { "?" }})"
        )
        try {
            all.values.forEachIndexed { i, value ->
                when (value) {
                    null -> statement.bindNull(i + 1)
                    is Int -> statement.bindLong(i + 1, value.toLong())
                    is Long -> statement.bindLong(i + 1, value)
                    else -> statement.bindText(i + 1, value.toString())
                }
            }
            statement.step()
        } finally {
            statement.close()
        }
    }

    private companion object {
        const val BANK = "Banque Misr"
    }
}
