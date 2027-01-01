package com.pennywiseai.tracker.data.csv

import com.opencsv.CSVWriter
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter
import java.math.BigDecimal
import java.time.LocalDateTime

class CsvTransactionImporterTest {

    private val importer = CsvTransactionImporter()

    private val header =
        "Date,Time,Merchant,Category,Type,Amount,Currency,Bank,Account,Balance After,Description,SMS Body"

    @Test
    fun `parses valid rows into transactions`() {
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Coffee Shop,Food,Expense,250.00,INR,DemoBank,1234,4750.00,Morning coffee,")
            appendLine("2026-01-16,18:00:00,Employer,Income,Income,50000.00,INR,DemoBank,1234,54750.00,Salary,")
            appendLine("2026-01-17,12:00:00,Broker,Investments,Investment,1000.00,USD,DemoBank,9876,,,")
        }

        val result = importer.parse(StringReader(csv), "INR")

        assertEquals(0, result.failedCount)
        assertEquals(3, result.transactions.size)

        val expense = result.transactions[0]
        assertEquals(BigDecimal("250.00"), expense.amount)
        assertEquals(TransactionType.EXPENSE, expense.transactionType)
        assertEquals("Coffee Shop", expense.merchantName)
        assertEquals("INR", expense.currency)
        assertEquals(LocalDateTime.of(2026, 1, 15, 9, 30, 0), expense.dateTime)
        assertEquals("DemoBank", expense.bankName)
        assertEquals("1234", expense.accountNumber)
        assertEquals(BigDecimal("4750.00"), expense.balanceAfter)
        assertNull(expense.smsBody)

        val income = result.transactions[1]
        assertEquals(BigDecimal("50000.00"), income.amount)
        assertEquals(TransactionType.INCOME, income.transactionType)
        assertEquals("Employer", income.merchantName)

        // Currency must be per-row, never assumed to be a single currency.
        val investment = result.transactions[2]
        assertEquals(TransactionType.INVESTMENT, investment.transactionType)
        assertEquals("USD", investment.currency)
        // Missing Time falls back to midnight; missing balance/description -> null.
        assertNull(investment.balanceAfter)
        assertNull(investment.description)
    }

    @Test
    fun `bad amount row is counted as failed not crashed`() {
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Coffee Shop,Food,Expense,250.00,INR,DemoBank,1234,,,")
            appendLine("2026-01-16,10:00:00,Broken,Food,Expense,not-a-number,INR,DemoBank,1234,,,")
        }

        val result = importer.parse(StringReader(csv), "INR")

        assertEquals(1, result.transactions.size)
        assertEquals(1, result.failedCount)
        assertTrue(result.failureReasons.any { it.contains("Amount") })
    }

    @Test
    fun `non-positive amount row is rejected as failed`() {
        // Amounts must be positive (direction is carried by Type). A signed-debit
        // CSV must fail the row rather than silently corrupt analytics totals.
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Ok,Food,Expense,250.00,INR,DemoBank,1234,,,")
            appendLine("2026-01-16,10:00:00,Negative,Food,Expense,-250.00,INR,DemoBank,1234,,,")
            appendLine("2026-01-17,10:00:00,Zero,Food,Expense,0,INR,DemoBank,1234,,,")
        }

        val result = importer.parse(StringReader(csv), "INR")

        assertEquals(1, result.transactions.size)
        assertEquals(2, result.failedCount)
        assertTrue(result.failureReasons.all { it.contains("Amount") })
    }

    @Test
    fun `type labels and bare enum names map back case-insensitively`() {
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Card Merchant,Shopping,Credit Card,99.00,INR,DemoBank,1234,,,")
            appendLine("2026-01-16,09:30:00,Enum Merchant,Shopping,credit,99.00,INR,DemoBank,1234,,,")
        }

        val result = importer.parse(StringReader(csv), "INR")

        assertEquals(2, result.transactions.size)
        assertEquals(TransactionType.CREDIT, result.transactions[0].transactionType)
        assertEquals(TransactionType.CREDIT, result.transactions[1].transactionType)
    }

    @Test
    fun `missing currency column falls back to the given base currency`() {
        val csv = buildString {
            appendLine("Date,Type,Amount")
            appendLine("2026-02-01,Expense,42.00")
        }

        val result = importer.parse(StringReader(csv), "SAR")

        assertEquals("SAR", result.transactions.single().currency)
    }

    @Test
    fun `column order and extra columns are tolerated via header matching`() {
        // Reordered columns plus an unknown extra column.
        val reorderedHeader = "Amount,Type,Date,Merchant,ExtraCol,Currency"
        val csv = buildString {
            appendLine(reorderedHeader)
            appendLine("500.00,Expense,2026-02-01,Reordered Merchant,ignore-me,EUR")
        }

        val result = importer.parse(StringReader(csv), "INR")

        assertEquals(0, result.failedCount)
        assertEquals(1, result.transactions.size)
        val txn = result.transactions[0]
        assertEquals(BigDecimal("500.00"), txn.amount)
        assertEquals(TransactionType.EXPENSE, txn.transactionType)
        assertEquals("Reordered Merchant", txn.merchantName)
        assertEquals("EUR", txn.currency)
        // Missing Category/Bank -> defaults.
        assertEquals("Others", txn.category)
        assertEquals("Imported", txn.bankName)
    }

    @Test
    fun `UTF-8 BOM before the first header is ignored`() {
        // Excel's "CSV UTF-8" save option writes a BOM before "Date".
        val csv = "﻿" + buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Coffee Shop,Food,Expense,250.00,INR,DemoBank,1234,,,")
        }

        val result = importer.parse(StringReader(csv), "INR")

        assertTrue(result.failureReasons.isEmpty())
        assertEquals(1, result.transactions.size)
        assertEquals(LocalDateTime.of(2026, 1, 15, 9, 30, 0), result.transactions[0].dateTime)
    }

    @Test
    fun `a BOM before a quoted first header is ignored too`() {
        val csv = "\uFEFF\"Currency\",\"Date\",\"Type\",\"Amount\"\n\"AED\",\"2026-01-15\",\"Expense\",\"250.00\"\n"

        assertEquals("AED", importer.parse(StringReader(csv), "INR").transactions.single().currency)
    }

    @Test
    fun `rows a file repeats and rows from another bank each get their own hash, the same on every parse`() {
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,12:00:00,Tea Stall,Food,Expense,20.00,INR,Bank A,,,,")
            appendLine("2026-01-15,12:00:00,Tea Stall,Food,Expense,20.00,INR,Bank B,,,,")
            appendLine("2026-01-15,12:00:00,Tea Stall,Food,Expense,20.00,INR,Bank A,,,,")
        }

        val rows = importer.parse(StringReader(csv), "INR").transactions

        assertEquals(3, rows.map { it.transactionHash }.toSet().size)
        assertEquals(rows.map { it.transactionHash }, importer.parse(StringReader(csv), "INR").transactions.map { it.transactionHash })
        // The hash from before #1804 has no bank in it: all three share it.
        assertEquals(1, rows.map(CsvTransactionImporter::legacyHash).toSet().size)
    }

    @Test
    fun `the old hash is the one imports stored before`() {
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Coffee Shop,Food,Expense,250.00,INR,DemoBank,1234,,,")
        }
        val expected = java.security.MessageDigest.getInstance("MD5")
            .digest("CSV_v1_2026-01-15T09:30_Coffee Shop_250.00_EXPENSE_INR_1234".toByteArray())
            .joinToString("") { "%02x".format(it) }

        assertEquals(expected, CsvTransactionImporter.legacyHash(importer.parse(StringReader(csv), "INR").transactions.single()))
    }

    @Test
    fun `the content key reads an entry the way its exported row parses back`() {
        val stored = CsvTransactionImporter.contentKey(
            LocalDateTime.of(2026, 1, 15, 9, 30, 0, 123_000_000), "Coffee Shop", BigDecimal("250"),
            TransactionType.EXPENSE, "inr", null, null
        )
        val csv = buildString {
            appendLine(header)
            appendLine("2026-01-15,09:30:00,Coffee Shop,Food,Expense,250.00,INR,,,,,")
            appendLine("2026-01-15,09:30:00,Coffee Shop,Food,Expense,250.00,INR,DemoBank,,,,")
        }

        val keys = importer.parse(StringReader(csv), "INR").transactions.map(CsvTransactionImporter::contentKey)

        assertEquals(stored, keys[0])
        assertTrue(stored != keys[1])
    }

    @Test
    fun `backslashes, quotes and line breaks come back as exported`() {
        val texts = listOf("C:\\", "UPI\\AB12\\Shop", "The \"Corner\" Shop", "Line one\nline two", "Plain")
        val file = StringWriter()
        CSVWriter(file).use { writer ->
            writer.writeNext(header.split(",").toTypedArray())
            texts.forEach {
                writer.writeNext(arrayOf("2026-01-15", "09:30:00", it, "Food", "Expense", "250.00", "INR", "", "", "", it, ""))
            }
        }

        val result = importer.parse(StringReader(file.toString()), "INR")

        assertEquals(0, result.failedCount)
        assertEquals(texts, result.transactions.map { it.merchantName })
        assertEquals(texts, result.transactions.map { it.description })
    }
}
