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
 * The "no real balance yet" hint's input ([BALANCE_SOURCE_ROWS_SQL]) and the accounts
 * listed ([ALL_LATEST_BALANCES_SQL]) run on a real SQLite, over the tables as Room's latest exported schema creates them.
 */
class BalanceSourceRowsSqlTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")
    private val tables = mutableMapOf<String, JsonObject>()
    private var nextId = 1L

    @Before
    fun createTables() {
        val dir = listOf("../core/database/schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val latest = dir.listFiles()!!.maxBy { it.nameWithoutExtension.toInt() }
        val entities = Json.parseToJsonElement(latest.readText()).jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject }
        for (name in listOf("transactions", "account_balances", "cards")) {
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

    @Test
    fun `the account a card made for itself is left out once the card is linked`() {
        balance(BANK, "1111", null, smsSource = "A/c 1111 credited")
        balance(BANK, "2222", null, smsSource = "Spent 450 From Card x2222")
        // A correction after an edit carries no SMS.
        balance(BANK, "2222", null, smsSource = null, time = "13:00:00")

        card("2222", linkedTo = null)
        assertEquals(setOf("1111", "2222"), listed())
        connection.execSQL("UPDATE cards SET account_last4 = '2222'")
        assertEquals("a card linked to its own digits", setOf("1111", "2222"), listed())
        connection.execSQL("UPDATE cards SET account_last4 = '9999'")
        assertEquals("linked to an account that isn't here", setOf("1111", "2222"), listed())
        connection.execSQL("UPDATE cards SET account_last4 = '1111'")
        assertEquals(setOf("1111"), listed())
        connection.execSQL("UPDATE cards SET card_type = 'CREDIT'")
        assertEquals("a credit card owes its own balance", setOf("1111", "2222"), listed())
    }

    @Test
    fun `an account of its own with a linked card's digits stays`() {
        balance(BANK, "1111", null, smsSource = "A/c 1111 credited")
        for (digits in listOf("2222", "3333", "4444", "5555", "6666")) {
            balance(BANK, digits, null, smsSource = "Spent 450 From Card x$digits")
            card(digits, linkedTo = "1111")
        }
        balance(BANK, "2222", null, smsSource = null, sourceType = "MANUAL", time = "13:00:00")
        balance(BANK, "3333", null, smsSource = "A/c 3333 credited", time = "13:00:00")
        connection.execSQL("UPDATE account_balances SET profile_id = 2 WHERE account_last4 = '4444'")
        connection.execSQL("UPDATE account_balances SET account_type = 'CASH' WHERE account_last4 = '6666'")
        balance("Other Bank", "5555", null, smsSource = "Spent 450 From Card x5555")

        assertEquals(setOf("1111", "2222", "3333", "4444", "6666", "Other Bank 5555"), listed())
    }

    @Test
    fun `an account another card is linked to stays`() {
        for (digits in listOf("1111", "2222", "3333")) balance(BANK, digits, null, smsSource = "Spent 450 From Card x$digits")
        card("2222", linkedTo = "3333")
        card("3333", linkedTo = "1111")
        assertEquals(setOf("1111", "3333"), listed())
    }

    @Test
    fun `a card message in another language still counts as a card's`() {
        balance(BANK, "1111", null, smsSource = "A/c 1111 credited")
        listOf("شراء مدى *2221", "بطاقة: ***2222", "کارت 2223", "Карта 2224", "KARTA 2225").forEachIndexed { i, sms ->
            balance(BANK, "222${i + 1}", null, smsSource = sms)
            card("222${i + 1}", linkedTo = "1111")
        }
        assertEquals(setOf("1111"), listed())
    }

    private fun card(last4: String, linkedTo: String?) = insert(
        "cards",
        mapOf("id" to nextId++, "card_last4" to last4, "card_type" to "DEBIT", "bank_name" to BANK, "account_last4" to linkedTo)
    )

    /** The last 4 of each account listed, with its bank when it isn't [BANK]. */
    private fun listed(): Set<String> {
        val statement = connection.prepare(ALL_LATEST_BALANCES_SQL)
        val rows = mutableSetOf<String>()
        try {
            val columns = statement.getColumnNames()
            while (statement.step()) {
                val bank = statement.getText(columns.indexOf("bank_name"))
                val last4 = statement.getText(columns.indexOf("account_last4"))
                rows += if (bank == BANK) last4 else "$bank $last4"
            }
        } finally {
            statement.close()
        }
        return rows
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
