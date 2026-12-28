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
 * [PennyWiseMigrations.MIGRATION_77_78] (#1830): adds counts_as_spending and flags the live
 * transfers into a Loan account, nothing else. Runs on a real SQLite, over the tables as
 * version 77 creates them.
 */
class CountsAsSpendingMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")
    private var nextId = 1L

    @Before
    fun createTables() {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        Json.parseToJsonElement(File(dir, "77.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }
            .filter { it["tableName"]!!.jsonPrimitive.content in setOf("transactions", "account_balances") }
            .forEach { table ->
                val name = table["tableName"]!!.jsonPrimitive.content
                connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name))
            }
        account("Bank", "0001", "SAVINGS")
        account("Bank", "0002", "LOAN")
        account("Bank", "0002", null) // an older balance row of the same loan, untyped
        account("Card Bank", "0003", "CREDIT")
    }

    @After
    fun close() = connection.close()

    @Test
    fun `transfers into a loan account are flagged, nothing else is`() {
        val emi = tx("TRANSFER", toBank = "Bank", toAccount = "0002")
        val deletedEmi = tx("TRANSFER", toBank = "Bank", toAccount = "0002", deleted = true)
        val disbursal = tx("TRANSFER", fromBank = "Bank", fromAccount = "0002", toBank = "Bank", toAccount = "0001")
        val cardBill = tx("TRANSFER", toBank = "Card Bank", toAccount = "0003")
        val noBank = tx("TRANSFER", toBank = null, toAccount = "0002")
        val otherBank = tx("TRANSFER", toBank = "Other Bank", toAccount = "0002")
        val expense = tx("EXPENSE", toBank = "Bank", toAccount = "0002")

        migrate()

        assertEquals(1L, flag(emi))
        listOf(deletedEmi, disbursal, cardBill, noBank, otherBank, expense).forEach { assertEquals(0L, flag(it)) }
    }

    @Test
    fun `running it twice is harmless`() {
        val emi = tx("TRANSFER", toBank = "Bank", toAccount = "0002")

        migrate()
        migrate()

        assertEquals(1L, flag(emi))
    }

    @Test
    fun `the DAO refresh follows the account's type and the row's type`() {
        // TransactionDao.refreshAllCountsAsSpending / refreshCountsAsSpending run this SQL.
        val emi = tx("TRANSFER", fromAccount = "0009", toBank = "Bank", toAccount = "0001")
        migrate()
        assertEquals(0L, flag(emi))

        connection.execSQL("UPDATE account_balances SET account_type = 'LOAN' WHERE account_last4 = '0001'")
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL + " WHERE transaction_type = 'TRANSFER' OR counts_as_spending = 1")
        assertEquals(1L, flag(emi))

        connection.execSQL("UPDATE transactions SET transaction_type = 'EXPENSE' WHERE id = $emi")
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL + " WHERE id IN ($emi)")
        assertEquals(0L, flag(emi))
    }

    @Test
    fun `a flagged EMI keeps its flag when its loan account is deleted, and loses it when the account stops being a loan`() {
        val refreshAll = com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL +
            " WHERE transaction_type = 'TRANSFER' OR counts_as_spending = 1"
        val emi = tx("TRANSFER", toBank = "Bank", toAccount = "0002")
        val cleared = tx("TRANSFER", toBank = null, toAccount = null)
        migrate()
        connection.execSQL("UPDATE transactions SET counts_as_spending = 1 WHERE id = $cleared")
        assertEquals(1L, flag(emi))

        connection.execSQL("UPDATE account_balances SET account_type = 'SAVINGS' WHERE account_last4 = '0002'")
        connection.execSQL(refreshAll)
        assertEquals(0L, flag(emi))

        connection.execSQL("UPDATE account_balances SET account_type = 'LOAN' WHERE account_last4 = '0002'")
        connection.execSQL(refreshAll)
        connection.execSQL("DELETE FROM account_balances WHERE account_last4 = '0002'")
        connection.execSQL(refreshAll)
        assertEquals(1L, flag(emi))
        // A destination the linker cleared is no longer an EMI.
        assertEquals(0L, flag(cleared))
    }

    @Test
    fun `the newest type decides, and a loan paid from another loan is not spending`() {
        // As a backup merge can leave it: once a loan, now a card.
        account("Bank", "0004", "LOAN", at = "2026-10-01T00:00:00")
        account("Bank", "0004", "CREDIT", at = "2026-11-05T00:00:00")
        account("Bank", "0005", "LOAN")
        val cardPayment = tx("TRANSFER", toBank = "Bank", toAccount = "0004")
        val refinance = tx("TRANSFER", fromBank = "Bank", fromAccount = "0005", toBank = "Bank", toAccount = "0002")
        // The source's bank is not named, but it is the row's own account.
        val ownRefinance = tx("TRANSFER", fromBank = null, fromAccount = "0005", toBank = "Bank", toAccount = "0002", ownBank = "Bank", ownAccount = "0005")
        val emi = tx("TRANSFER", toBank = "Bank", toAccount = "0005")
        val ownEmi = tx("TRANSFER", fromBank = null, fromAccount = "0001", toBank = "Bank", toAccount = "0005", ownBank = "Bank", ownAccount = "0001")
        val all = listOf(cardPayment, refinance, ownRefinance, emi, ownEmi)

        migrate()
        assertEquals(listOf(0L, 0L, 0L, 1L, 1L), all.map { flag(it) })

        connection.execSQL(com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL + " WHERE transaction_type = 'TRANSFER' OR counts_as_spending = 1")
        assertEquals(listOf(0L, 0L, 0L, 1L, 1L), all.map { flag(it) })
    }

    @Test
    fun `money into an investment account counts as invested, a switch or a redemption doesn't`() {
        account("Fund A", "WALLET", "INVESTMENT")
        account("Fund B", "WALLET", "INVESTMENT")
        val sip = tx("TRANSFER", toBank = "Fund A", toAccount = "WALLET")
        val switch = tx("TRANSFER", fromBank = "Fund A", fromAccount = "WALLET", toBank = "Fund B", toAccount = "WALLET")
        val redemption = tx("TRANSFER", fromBank = "Fund A", fromAccount = "WALLET", toBank = "Bank", toAccount = "0001")
        val emi = tx("TRANSFER", toBank = "Bank", toAccount = "0002")
        // Not in the currency Fund B is kept in: its balance and what was invested leave it out.
        val foreignSip = tx("TRANSFER", toBank = "Fund B", toAccount = "WALLET", currency = "USD")
        val all = listOf(sip, switch, redemption, emi, foreignSip)
        migrate()

        connection.execSQL(com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL)
        assertEquals(listOf(1L, 0L, 0L, 0L, 0L), all.map { flag(it, "counts_as_investment") })
        assertEquals(listOf(0L, 0L, 0L, 1L, 0L), all.map { flag(it) })

        // A fund sold and its account deleted: past months keep what was invested, and a switch
        // out of it doesn't become money newly invested in Fund B.
        connection.execSQL("DELETE FROM account_balances WHERE bank_name = 'Fund A'")
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.REFRESH_ALL_COUNTS_SQL)
        assertEquals(listOf(1L, 0L), listOf(sip, switch).map { flag(it, "counts_as_investment") })

        // Nor does the SIP into the deleted fund stop counting when its source becomes an investment.
        connection.execSQL("UPDATE account_balances SET account_type = 'INVESTMENT' WHERE account_last4 = '0001'")
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.REFRESH_ALL_COUNTS_SQL)
        assertEquals(1L, flag(sip, "counts_as_investment"))
    }

    @Test
    fun `retyping an account flags transfers into it even from a source with no balance row`() {
        account("Loan Bank", "0009", "SAVINGS")
        val emi = tx("TRANSFER", fromBank = "Card Bank", fromAccount = "7777", toBank = "Loan Bank", toAccount = "0009")
        migrate()
        connection.execSQL("UPDATE account_balances SET account_type = 'LOAN' WHERE account_last4 = '0009'")
        // AccountBalanceRepository.setAccountType: the retyped account's rows from scratch, then the rest.
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL + " WHERE to_bank_name = 'Loan Bank' AND to_account = '0009'")
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.REFRESH_ALL_COUNTS_SQL)
        assertEquals(1L, flag(emi))
    }

    @Test
    fun `a rebuild keeps a switch between two funds, which counts as neither`() {
        account("Fund A", "WALLET", "INVESTMENT")
        account("Fund B", "WALLET", "INVESTMENT")
        val switch = tx("TRANSFER", fromBank = "Fund A", fromAccount = "WALLET", toBank = "Fund B", toAccount = "WALLET")
        tx("TRANSFER", toBank = "Card Bank", toAccount = "0003")
        migrate()
        connection.execSQL(com.pennywiseai.tracker.data.database.dao.COUNTS_AS_SPENDING_SQL)
        assertEquals(0L, flag(switch, "counts_as_investment"))

        // TransactionDao.getRebuildableSmsTransactions leaves out the rows this matches.
        val kept = connection.prepare(
            "SELECT id FROM transactions WHERE " + com.pennywiseai.tracker.data.database.dao.MOVES_INVESTMENT_SQL
        ).use { buildList { while (it.step()) add(it.getLong(0)) } }
        assertEquals(listOf(switch), kept)
    }

    /** 77→78, then the column 78→79 adds, which the DAO's SQL also writes. */
    private fun migrate() {
        runBlocking { PennyWiseMigrations.MIGRATION_77_78.migrate(connection) }
        val has = connection.prepare("SELECT COUNT(*) FROM pragma_table_info('transactions') WHERE name = 'counts_as_investment'")
            .use { it.step(); it.getLong(0) > 0 }
        if (!has) connection.execSQL("ALTER TABLE transactions ADD COLUMN counts_as_investment INTEGER NOT NULL DEFAULT 0")
    }

    private fun flag(id: Long, column: String = "counts_as_spending"): Long =
        connection.prepare("SELECT $column FROM transactions WHERE id = ?").use {
            it.bindLong(1, id)
            it.step()
            it.getLong(0)
        }

    private fun account(bank: String, last4: String, type: String?, at: String = "2026-11-01T00:00:00") {
        connection.prepare(
            "INSERT INTO account_balances (bank_name, account_last4, balance, timestamp, created_at, account_type) " +
                "VALUES (?, ?, '0', '$at', '$at', ?)"
        ).use {
            it.bindText(1, bank)
            it.bindText(2, last4)
            if (type == null) it.bindNull(3) else it.bindText(3, type)
            it.step()
        }
    }

    private fun tx(
        type: String,
        fromBank: String? = "Bank",
        fromAccount: String? = "0001",
        toBank: String?,
        toAccount: String?,
        deleted: Boolean = false,
        ownBank: String? = null,
        ownAccount: String? = null,
        currency: String = "INR",
    ): Long {
        val id = nextId++
        val at = "2026-11-10T12:00:00"
        val values = mapOf(
            "id" to id, "amount" to "5000", "merchant_name" to "Synthetic", "category" to "Others",
            "transaction_type" to type, "date_time" to at, "transaction_hash" to "hash-$id",
            "currency" to currency, "is_deleted" to if (deleted) 1L else 0L, "is_recurring" to 0L,
            "from_bank_name" to fromBank, "from_account" to fromAccount,
            "bank_name" to ownBank, "account_number" to ownAccount,
            "to_bank_name" to toBank, "to_account" to toAccount,
            "created_at" to at, "updated_at" to at,
        )
        connection.prepare(
            "INSERT INTO transactions (${values.keys.joinToString { "`$it`" }}) VALUES (${values.keys.joinToString { "?" }})"
        ).use { statement ->
            values.values.forEachIndexed { i, value ->
                when (value) {
                    null -> statement.bindNull(i + 1)
                    is Long -> statement.bindLong(i + 1, value)
                    else -> statement.bindText(i + 1, value.toString())
                }
            }
            statement.step()
        }
        return id
    }
}
