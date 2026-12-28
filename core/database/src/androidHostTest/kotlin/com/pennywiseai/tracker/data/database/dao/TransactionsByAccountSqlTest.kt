package com.pennywiseai.tracker.data.database.dao

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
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
 * An account's details list ([TRANSACTIONS_BY_ACCOUNT_SQL]) run on a real SQLite, over
 * the transactions table as Room's latest exported schema creates it: a manual transfer,
 * filed under its source, shows under its target too.
 */
class TransactionsByAccountSqlTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")
    private lateinit var table: JsonObject
    private var nextId = 1L

    @Before
    fun createTable() {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val latest = dir.listFiles()!!.maxBy { it.nameWithoutExtension.toInt() }
        table = Json.parseToJsonElement(latest.readText()).jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == "transactions" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "transactions"))
    }

    @After
    fun close() = connection.close()

    @Test
    fun `the target sees a manual transfer and the source still does`() {
        val id = transfer()

        assertEquals(listOf(id), listed(SOURCE_BANK, "5202"))
        assertEquals(listOf(id), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `a manual transfer to a Cash wallet with no number shows in the wallet`() {
        val id = transfer(toBank = "Cash", toAccount = "")

        assertEquals(listOf(id), listed("Cash", ""))
    }

    @Test
    fun `a row of another type with a target account is not pulled in`() {
        row(type = "EXPENSE", toBank = TARGET_BANK, toAccount = "0100")
        row(type = "INCOME", toBank = TARGET_BANK, toAccount = "0100")

        assertEquals(emptyList<Long>(), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `an SMS row edited into a transfer shows in the target`() {
        val id = transfer(smsBody = "synthetic message")

        assertEquals(listOf(id), listed(TARGET_BANK, "0100"))
        assertEquals(listOf(id), listed(SOURCE_BANK, "5202"))
    }

    @Test
    fun `an incoming SMS row filed under the target shows in the source too`() {
        val id = row(
            type = "TRANSFER", bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100", smsBody = "synthetic message",
        )

        assertEquals(listOf(id), listed(SOURCE_BANK, "5202"))
        assertEquals(listOf(id), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `an ATM withdrawal routed to a Cash wallet shows in the wallet`() {
        val id = transfer(toBank = "Cash", toAccount = "", smsBody = "synthetic message")

        assertEquals(listOf(id), listed("Cash", ""))
    }

    @Test
    fun `a parsed SMS transfer with no bank on the other side is not matched`() {
        // Incoming, filed under the target, source known only by its last 4.
        row(type = "TRANSFER", bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = null, toAccount = "0100", smsBody = "synthetic message")
        // Outgoing, filed under the source, target known only by its last 4.
        row(type = "TRANSFER", bank = SOURCE_BANK, account = "5202", fromAccount = "5202", fromBank = null, toBank = null, toAccount = "0100", smsBody = "synthetic message")

        assertEquals(listOf(2L), listed(SOURCE_BANK, "5202"))
        assertEquals(listOf(1L), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `a row filed under the account that also names it as a side is listed once`() {
        val id = row(type = "TRANSFER", bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK, toBank = TARGET_BANK, toAccount = "0100")

        assertEquals(listOf(id), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `a transfer with no target bank is not matched`() {
        transfer(toBank = null)

        assertEquals(emptyList<Long>(), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `the same last four at another bank is not matched`() {
        transfer()

        assertEquals(emptyList<Long>(), listed("Other Bank", "0100"))
    }

    @Test
    fun `a marked pair's legs are listed once each, under their own account`() {
        val out = transfer(pairId = "pair-1")
        val incoming = row(type = "TRANSFER", bank = TARGET_BANK, account = "0100", fromAccount = "5202", toBank = TARGET_BANK, toAccount = "0100", pairId = "pair-1")

        assertEquals(listOf(incoming), listed(TARGET_BANK, "0100"))
        assertEquals(listOf(out), listed(SOURCE_BANK, "5202"))
    }

    @Test
    fun `a transfer between the same account is listed once`() {
        val id = transfer(toBank = SOURCE_BANK, toAccount = "5202")

        assertEquals(listOf(id), listed(SOURCE_BANK, "5202"))
    }

    @Test
    fun `a deleted transfer is not shown in the target`() {
        transfer(deleted = true)

        assertEquals(emptyList<Long>(), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `a target with its own credit row lists that row, not the transfer`() {
        val manual = transfer()
        val credit = row(type = "INCOME", bank = TARGET_BANK, account = "0100")

        assertEquals(listOf(credit), listed(TARGET_BANK, "0100"))
        assertEquals(listOf(manual), listed(SOURCE_BANK, "5202"))
    }

    @Test
    fun `a manual transfer into an account whose only rows are other money is listed`() {
        val manual = transfer()
        val other = row(type = "INCOME", bank = TARGET_BANK, account = "0100", amount = "5")

        assertEquals(setOf(manual, other), listed(TARGET_BANK, "0100").toSet())
    }

    @Test
    fun `two unpaired transfers edited one by one show once in each account`() {
        val out = transfer()
        val into = row(
            type = "TRANSFER", bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100",
        )

        assertEquals(listOf(out), listed(SOURCE_BANK, "5202"))
        assertEquals(listOf(into), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `the source's own debit suppresses a transfer filed under the target`() {
        val incoming = row(
            type = "TRANSFER", bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100",
        )
        val debit = row(type = "EXPENSE")

        assertEquals(listOf(debit), listed(SOURCE_BANK, "5202"))
        assertEquals(listOf(incoming), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `an own row going the wrong way, or a different amount, currency or time, does not suppress`() {
        val manual = transfer()
        val nearMisses = listOf(
            row(type = "EXPENSE", bank = TARGET_BANK, account = "0100"),
            row(type = "INCOME", bank = TARGET_BANK, account = "0100", amount = "101"),
            row(type = "INCOME", bank = TARGET_BANK, account = "0100", currency = "USD"),
            row(type = "INCOME", bank = TARGET_BANK, account = "0100", time = "13:01:00"),
            row(type = "INCOME", bank = TARGET_BANK, account = "0100", time = "10:59:00"),
            row(type = "INCOME", bank = TARGET_BANK, account = "0100", deleted = true),
        )

        // Every live near miss is listed, and so is the transfer.
        assertEquals(setOf(manual) + nearMisses.dropLast(1), listed(TARGET_BANK, "0100").toSet())
    }

    @Test
    fun `an own row at the edge of the window, its amount written with decimals, suppresses`() {
        transfer()
        val credit = row(type = "INCOME", bank = TARGET_BANK, account = "0100", amount = "100.00", time = "13:00:00")

        assertEquals(listOf(credit), listed(TARGET_BANK, "0100"))
    }

    @Test
    fun `a transfer SMS linked to your other account at the bank shows in both, and an unlinked one only in its own`() {
        // Out of 5202, its own side named by last 4 only, the far side's bank set by the link.
        val linked = row(
            type = "TRANSFER", fromAccount = "5202", fromBank = null, toBank = SOURCE_BANK, toAccount = "7300",
            smsBody = "synthetic message",
        )
        // Into 5202 from 7400: the far account wasn't one of yours, so its side keeps no bank.
        val unlinked = row(
            type = "TRANSFER", fromAccount = "7400", fromBank = null, toBank = null, toAccount = "5202",
            smsBody = "synthetic message", time = "15:00:00",
        )

        assertEquals(listOf(linked, unlinked), listed(SOURCE_BANK, "5202").sorted())
        assertEquals(listOf(linked), listed(SOURCE_BANK, "7300"))
        assertEquals(emptyList<Long>(), listed(SOURCE_BANK, "7400"))
    }

    private fun transfer(
        toBank: String? = TARGET_BANK,
        toAccount: String = "0100",
        smsBody: String? = null,
        pairId: String? = null,
        deleted: Boolean = false,
    ) = row(
        type = "TRANSFER", bank = SOURCE_BANK, account = "5202", fromAccount = "5202",
        toBank = toBank, toAccount = toAccount, smsBody = smsBody, pairId = pairId, deleted = deleted,
    )

    /** Runs the DAO's SQL as Room would, its named arguments bound in place; returns the ids. */
    private fun listed(bank: String, last4: String): List<Long> {
        val sql = TRANSACTIONS_BY_ACCOUNT_SQL.replace(":bankName", "?1").replace(":accountLast4", "?2")
        val statement = connection.prepare(sql)
        try {
            statement.bindText(1, bank)
            statement.bindText(2, last4)
            val idColumn = statement.getColumnNames().indexOf("id")
            val found = mutableListOf<Long>()
            while (statement.step()) found += statement.getLong(idColumn)
            return found
        } finally {
            statement.close()
        }
    }

    /** A transactions row with these values, and a placeholder in every other required column. */
    private fun row(
        type: String,
        bank: String? = SOURCE_BANK,
        account: String? = "5202",
        fromAccount: String? = null,
        fromBank: String? = bank,
        toBank: String? = null,
        toAccount: String? = null,
        smsBody: String? = null,
        pairId: String? = null,
        deleted: Boolean = false,
        amount: String = "100",
        currency: String = "EGP",
        time: String = "12:00:00",
    ): Long {
        val id = nextId++
        val values = mapOf(
            "id" to id, "transaction_type" to type, "bank_name" to bank, "account_number" to account,
            "from_account" to fromAccount, "from_bank_name" to fromBank, "to_account" to toAccount, "to_bank_name" to toBank,
            "sms_body" to smsBody, "transfer_pair_id" to pairId, "is_deleted" to if (deleted) 1 else 0,
            "date_time" to "2026-01-01T$time", "transaction_hash" to "hash-$id",
            "amount" to amount, "currency" to currency,
        )
        val required = table["fields"]!!.jsonArray.map { it.jsonObject }
            .filter { it["notNull"]?.jsonPrimitive?.content == "true" && it["defaultValue"] == null }
            .associate { field ->
                val placeholder: Any = if (field["affinity"]!!.jsonPrimitive.content == "INTEGER") 0 else "0"
                field["columnName"]!!.jsonPrimitive.content to placeholder
            }
            .filterKeys { it != "id" }
        val all = required + values
        val statement = connection.prepare(
            "INSERT INTO transactions (${all.keys.joinToString { "`$it`" }}) VALUES (${all.keys.joinToString { "?" }})"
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
        return id
    }

    private companion object {
        const val SOURCE_BANK = "Test Bank"
        const val TARGET_BANK = "Other Test Bank"
    }
}
