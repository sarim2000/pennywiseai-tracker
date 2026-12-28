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

/**
 * 79→80 (#1757) adds transactions.loan_credit, null on every existing row: no repayment
 * from before the upgrade is offered to a later bill. Runs Room's generated auto-migration
 * on a real SQLite, over the transactions table as version 79 creates it.
 */
class LoanCreditMigrationTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")

    @After
    fun close() = connection.close()

    @Test
    fun `existing repayments get no credit`() = runBlocking {
        val dir = listOf("schemas", "core/database/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val table = Json.parseToJsonElement(File(dir, "79.json").readText()).jsonObject["database"]!!.jsonObject["entities"]!!
            .jsonArray.map { it.jsonObject }.single { it["tableName"]!!.jsonPrimitive.content == "transactions" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "transactions"))
        // A capped repayment from before: 6,000 in, 5,000 counted toward the loan.
        connection.execSQL(
            "INSERT INTO transactions (amount, merchant_name, category, transaction_type, date_time, is_recurring, " +
                "created_at, updated_at, loan_id, loan_contribution) VALUES ('6000', 'Payment', 'Income', 'INCOME', " +
                "'2026-10-01T20:00:00', 0, '2026-10-01T20:00:00', '2026-10-01T20:00:00', 1, '5000')"
        )

        PennyWiseDatabase_AutoMigration_79_80_Impl().migrate(connection)

        connection.prepare("SELECT loan_credit IS NULL, loan_contribution FROM transactions").use {
            assertTrue(it.step())
            assertEquals(1L, it.getLong(0))
            assertEquals("5000", it.getText(1))
        }
        // LoanDao.getPaymentsWithLoanCredit compares the TEXT column as a number.
        connection.execSQL("UPDATE transactions SET loan_credit = '0'")
        connection.prepare("SELECT COUNT(*) FROM transactions WHERE CAST(loan_credit AS REAL) > 0").use {
            it.step(); assertEquals(0L, it.getLong(0))
        }
        connection.execSQL("UPDATE transactions SET loan_credit = '1000.00'")
        connection.prepare("SELECT COUNT(*) FROM transactions WHERE CAST(loan_credit AS REAL) > 0").use {
            it.step(); assertEquals(1L, it.getLong(0))
        }
    }
}
