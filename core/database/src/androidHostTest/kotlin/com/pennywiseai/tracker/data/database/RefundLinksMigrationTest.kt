package com.pennywiseai.tracker.data.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.tracker.data.database.converter.Converters
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * [PennyWiseMigrations.MIGRATION_75_76] (#1525): adds the refund_links table and the two
 * totals, and leaves every reimbursement (#1389) as it was. Runs on a real SQLite, over the
 * tables as version 75 creates them.
 */
class RefundLinksMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")
    private val converters = Converters()
    private val day = LocalDateTime.of(2026, 11, 10, 12, 0)
    private var nextId = 1L

    @Before
    fun createTables() {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        Json.parseToJsonElement(File(dir, "75.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }
            .filter { it["tableName"]!!.jsonPrimitive.content in setOf("transactions", "goal_contributions") }
            .forEach { table ->
                val name = table["tableName"]!!.jsonPrimitive.content
                connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name))
            }
    }

    @After
    fun close() = connection.close()

    @Test
    fun `old reimbursements are left as they were`() {
        val payment = tx("INCOME", "800", impact = "DEDUCT_SPENT")
        val hotel = tx("EXPENSE", "500", daysAgo = 3, status = "REIMBURSED", by = payment)
        val taxi = tx("EXPENSE", "300", daysAgo = 2, status = "REIMBURSED", by = payment)
        val pending = tx("EXPENSE", "70", status = "PENDING")

        migrate()

        assertEquals(emptyList<Pair<Long, String>>(), allLinks())
        listOf(hotel, taxi).forEach {
            assertEquals("REIMBURSED", column(it, "reimbursement_status"))
            assertEquals(payment.toString(), column(it, "reimbursed_by_id"))
            assertNull(column(it, "refunded_total"))
        }
        assertEquals("PENDING", column(pending, "reimbursement_status"))
        assertNull(column(payment, "refund_linked_total"))
        // The payment keeps its own budget impact: nothing is linked yet.
        assertEquals("DEDUCT_SPENT", column(payment, "budget_impact_type"))
    }

    @Test
    fun `running it twice is harmless`() {
        tx("EXPENSE", "10")

        migrate()
        migrate()

        assertEquals(emptyList<Pair<Long, String>>(), allLinks())
    }

    private fun migrate() = runBlocking { PennyWiseMigrations.MIGRATION_75_76.migrate(connection) }

    private fun allLinks(): List<Pair<Long, String>> =
        connection.prepare("SELECT purchase_id, amount FROM refund_links").use {
            buildList { while (it.step()) add(it.getLong(0) to it.getText(1)) }
        }

    private fun column(id: Long, name: String): String? =
        connection.prepare("SELECT $name FROM transactions WHERE id = ?").use {
            it.bindLong(1, id)
            it.step()
            if (it.isNull(0)) null else it.getText(0).let { v -> v.toBigDecimalOrNull()?.toPlainString() ?: v }
        }

    private fun tx(
        type: String,
        amount: String,
        currency: String = "EGP",
        daysAgo: Long = 0,
        status: String? = null,
        by: Long? = null,
        impact: String? = null,
        lentShares: String? = null,
        deleted: Boolean = false,
    ): Long {
        val id = nextId++
        val at = converters.fromLocalDateTime(day.minusDays(daysAgo))
        val values = mapOf(
            "id" to id, "amount" to amount, "merchant_name" to "Synthetic", "category" to "Others",
            "transaction_type" to type, "date_time" to at, "transaction_hash" to "hash-$id",
            "currency" to currency, "is_deleted" to if (deleted) 1L else 0L, "is_recurring" to 0L,
            "reimbursement_status" to status, "reimbursed_by_id" to by,
            "budget_impact_type" to impact, "budget_category" to impact?.let { "Shopping" },
            "lent_shares_total" to lentShares, "created_at" to at, "updated_at" to at,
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
