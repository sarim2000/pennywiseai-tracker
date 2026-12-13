package com.pennywiseai.tracker.data.database.dao

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.signedAccountSum
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.time.LocalDateTime

/**
 * The rename / merge retarget ([RETARGET_TRANSFER_LEG_REFS_SQL]) on a real SQLite (#1742):
 * a bankless side that shares the renamed account's last 4 while the other side names
 * that account with its bank is another account, and stays where it is.
 */
class RetargetTransferLegRefsSqlTest {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(":memory:")

    @Before
    fun createTable() {
        val dir = listOf("schemas", "app/schemas")
            .map { File(it, "com.pennywiseai.tracker.data.database.PennyWiseDatabase") }
            .first { it.isDirectory }
        val latest = dir.listFiles()!!.maxBy { it.nameWithoutExtension.toInt() }
        val table = Json.parseToJsonElement(latest.readText()).jsonObject["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tableName"]!!.jsonPrimitive.content == "transactions" }
        connection.execSQL(table["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", "transactions"))
        // Every other column has a default or may be null.
        connection.execSQL(
            """INSERT INTO transactions (id, amount, merchant_name, category, transaction_type, date_time,
               transaction_hash, is_recurring, created_at, updated_at, bank_name, account_number,
               from_bank_name, from_account, to_bank_name, to_account, own_leg_stamped) VALUES
               (1, '500', 'x', 'x', 'TRANSFER', '2026-01-01T12:00', 'h1', 0, '2026-01-01T12:00', '2026-01-01T12:00',
                '$BANK', '1234', '$BANK', '1234', NULL, '1234', 1),
               (2, '500', 'x', 'x', 'TRANSFER', '2026-01-01T12:00', 'h2', 0, '2026-01-01T12:00', '2026-01-01T12:00',
                '$BANK', '1234', NULL, '1234', NULL, '9999', 0),
               (3, '500', 'x', 'x', 'TRANSFER', '2026-01-01T12:00', 'h3', 0, '2026-01-01T12:00', '2026-01-01T12:00',
                '$BANK', '1234', NULL, '1234', NULL, '1234', 0),
               (4, '500', 'x', 'x', 'TRANSFER', '2026-01-01T12:00', 'h4', 0, '2026-01-01T12:00', '2026-01-01T12:00',
                '$BANK', '1234', '$BANK', '1234', NULL, '1234', 0),
               (5, '500', 'x', 'x', 'TRANSFER', '2026-01-01T12:00', 'h5', 0, '2026-01-01T12:00', '2026-01-01T12:00',
                '$BANK', '1234', '$BANK', '1234', NULL, '5678', 1)"""
        )
    }

    @After
    fun close() = connection.close()

    @Test
    fun `a rename keeps a same-digits transfer moving the renamed account and crediting the other one`() {
        retarget(RENAMED, "1234")
        val row = read(1)
        assertEquals(RENAMED to "1234", row.fromBankName to row.fromAccount)
        assertEquals(null to "1234", row.toBankName to row.toAccount)
        // Booked as the source, so a delete or an edit reverts exactly what the insert did.
        assertEquals(TransactionType.EXPENSE, BalanceCalculator.ownLegType(row.transactionType, row, RENAMED, "1234"))
        // A manual account elsewhere with those digits keeps its credit on a recompute.
        assertEquals(BigDecimal("500"), signedAccountSum("Other", "1234", emptyList(), listOf(row)) { true })
    }

    @Test
    fun `a merge moves only the banked source side of a same-digits transfer`() {
        retarget(RENAMED, "5678")
        val row = read(1)
        assertEquals(RENAMED to "5678", row.fromBankName to row.fromAccount)
        assertEquals(null to "1234", row.toBankName to row.toAccount)
        assertEquals(TransactionType.EXPENSE, BalanceCalculator.ownLegType(row.transactionType, row, RENAMED, "5678"))
    }

    @Test
    fun `bankless sides saved before the fix are still retargeted as before`() {
        retarget(RENAMED, "5678")
        assertEquals(listOf(RENAMED to "5678", null to "9999"), read(2).let { listOf(it.fromBankName to it.fromAccount, it.toBankName to it.toAccount) })
        assertEquals(listOf(RENAMED to "5678", RENAMED to "5678"), read(3).let { listOf(it.fromBankName to it.fromAccount, it.toBankName to it.toAccount) })
    }

    @Test
    fun `a row saved before the fix with a banked side is retargeted as before`() {
        // A link, an edit or a rule gave it the bank: it never said the bankless side was another account.
        retarget(RENAMED, "1234")
        val row = read(4)
        assertEquals(listOf(RENAMED to "1234", RENAMED to "1234"), listOf(row.fromBankName to row.fromAccount, row.toBankName to row.toAccount))
    }

    @Test
    fun `a merge onto the digits of a stamped row's bankless side keeps the row's sum`() {
        // Before: the source's −500 on 1234 and the destination's +500 on 5678.
        retarget(RENAMED, "5678")
        val row = read(5)
        assertEquals(listOf(RENAMED to "5678", null to "5678"), listOf(row.fromBankName to row.fromAccount, row.toBankName to row.toAccount))
        assertEquals(false, row.ownLegStamped)
        // After: both on 5678, so the merged account nets to 0 as the two did together.
        assertEquals(0, signedAccountSum(RENAMED, "5678", emptyList(), listOf(row)) { true }.signum())
    }

    private fun retarget(targetBank: String, targetAccount: String) {
        val sql = RETARGET_TRANSFER_LEG_REFS_SQL
            .replace(":sourceBankName", "?1").replace(":targetBankName", "?2")
            .replace(":sourceAccountLast4", "?3").replace(":targetAccountLast4", "?4")
            .replace(":updatedAt", "'2026-01-02T12:00'").replace(":transactionIds", "1, 2, 3, 4, 5")
        val statement = connection.prepare(sql)
        try {
            statement.bindText(1, BANK)
            statement.bindText(2, targetBank)
            statement.bindText(3, "1234")
            statement.bindText(4, targetAccount)
            statement.step()
        } finally {
            statement.close()
        }
    }

    private fun read(id: Long): TransactionEntity {
        val statement = connection.prepare(
            "SELECT from_bank_name, from_account, to_bank_name, to_account, own_leg_stamped FROM transactions WHERE id = $id"
        )
        try {
            statement.step()
            fun text(i: Int) = if (statement.isNull(i)) null else statement.getText(i)
            return TransactionEntity(
                id = id, amount = BigDecimal("500"), merchantName = "x", category = "x",
                transactionType = TransactionType.TRANSFER, dateTime = LocalDateTime.of(2026, 1, 1, 12, 0),
                transactionHash = "h$id", bankName = RENAMED,
                fromBankName = text(0), fromAccount = text(1), toBankName = text(2), toAccount = text(3),
                ownLegStamped = statement.getLong(4) == 1L
            )
        } finally {
            statement.close()
        }
    }

    private companion object {
        const val BANK = "Test Bank"
        const val RENAMED = "Renamed Bank"
    }
}
