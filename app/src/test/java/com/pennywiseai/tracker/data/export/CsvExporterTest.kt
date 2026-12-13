package com.pennywiseai.tracker.data.export

import android.content.Context
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.GoalDao
import com.pennywiseai.tracker.data.database.dao.ProfileDao
import com.pennywiseai.tracker.data.database.dao.TagDao
import com.pennywiseai.tracker.data.database.dao.TransactionGroupDao
import com.pennywiseai.tracker.data.database.dao.TransactionLinkDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLinkEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionTagName
import com.pennywiseai.tracker.data.database.entity.TransactionType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class CsvExporterTest {

    private val context = mockk<Context>(relaxed = true)
    private val tagDao = mockk<TagDao>()
    private val transactionSplitDao = mockk<TransactionSplitDao>()
    private val transactionGroupDao = mockk<TransactionGroupDao>()
    private val goalDao = mockk<GoalDao>()
    private val transactionLinkDao = mockk<TransactionLinkDao>()
    private val accountBalanceDao = mockk<AccountBalanceDao>()
    private val profileDao = mockk<ProfileDao>()

    private val exporter = CsvExporter(
        context = context,
        tagDao = tagDao,
        transactionSplitDao = transactionSplitDao,
        transactionGroupDao = transactionGroupDao,
        goalDao = goalDao,
        transactionLinkDao = transactionLinkDao,
        accountBalanceDao = accountBalanceDao,
        profileDao = profileDao
    )

    @Test
    fun `CSV_HEADER contains expected 20 columns in correct order`() {
        val expected = arrayOf(
            "ID",
            "Date",
            "Time",
            "Merchant",
            "Category",
            "Type",
            "Amount",
            "Currency",
            "Bank",
            "Account",
            "Balance After",
            "Status",
            "Classification",
            "Tags",
            "Group",
            "Goal",
            "Linked ID",
            "Linked Amount",
            "Description",
            "SMS Body"
        )
        assertArrayEquals(expected, CsvExporter.CSV_HEADER)
    }

    @Test
    fun `toCsvRow formats basic transaction with ID, Status, Classification`() {
        val txn = TransactionEntity(
            id = 101L,
            amount = BigDecimal("150.00"),
            merchantName = "Cafe Coffee",
            category = "Food",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 1, 15, 10, 30, 0),
            currency = "INR",
            bankName = "HDFC",
            accountNumber = "1234",
            balanceAfter = BigDecimal("5000.00"),
            transactionHash = "hash1",
            isRecurring = false
        )

        val metadata = CsvExporter.ExportMetadata()

        with(exporter) {
            val row = txn.toCsvRow(exportId = 1, metadata = metadata)
            assertEquals("1", row[0]) // ID
            assertEquals("2026-01-15", row[1]) // Date
            assertEquals("10:30:00", row[2]) // Time
            assertEquals("Cafe Coffee", row[3]) // Merchant
            assertEquals("Food", row[4]) // Category
            assertEquals("Expense", row[5]) // Type
            assertEquals("150.00", row[6]) // Amount
            assertEquals("INR", row[7]) // Currency
            assertEquals("HDFC", row[8]) // Bank
            assertEquals("1234", row[9]) // Account
            assertEquals("5000.00", row[10]) // Balance After
            assertEquals("One-time", row[11]) // Status
            assertEquals("Personal", row[12]) // Classification
            assertEquals("", row[13]) // Tags
            assertEquals("", row[14]) // Group
            assertEquals("", row[15]) // Goal
            assertEquals("", row[16]) // Linked ID
            assertEquals("", row[17]) // Linked Amount
            assertEquals("", row[18]) // Description
            assertEquals("", row[19]) // SMS Body
        }
    }

    @Test
    fun `toCsvRow formats status and classification overrides`() {
        val txn = TransactionEntity(
            id = 102L,
            amount = BigDecimal("5000.00"),
            merchantName = "Software License",
            category = "Services",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 2, 1, 9, 0, 0),
            currency = "USD",
            transactionHash = "hash2",
            isRecurring = true,
            profileId = ProfileEntity.BUSINESS_ID
        )

        val metadata = CsvExporter.ExportMetadata(
            profilesById = mapOf(
                ProfileEntity.BUSINESS_ID to ProfileEntity(ProfileEntity.BUSINESS_ID, "Business", "#000000")
            )
        )

        with(exporter) {
            val row = txn.toCsvRow(exportId = 2, metadata = metadata)
            assertEquals("2", row[0])
            assertEquals("Recurring", row[11]) // Status
            assertEquals("Business", row[12]) // Classification
        }
    }

    @Test
    fun `toCsvRow formats split categories with pipe delimiter and amounts`() {
        val txn = TransactionEntity(
            id = 103L,
            amount = BigDecimal("100.00"),
            merchantName = "Supermarket",
            category = "Food",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 2, 5, 14, 0, 0),
            currency = "INR",
            transactionHash = "hash3"
        )

        val splits = listOf(
            TransactionSplitEntity(id = 1L, transactionId = 103L, category = "Groceries", amount = BigDecimal("60.00")),
            TransactionSplitEntity(id = 2L, transactionId = 103L, category = "Personal Care", amount = BigDecimal("40.00"))
        )

        val metadata = CsvExporter.ExportMetadata(
            splitsByTxnId = mapOf(103L to splits)
        )

        with(exporter) {
            val row = txn.toCsvRow(exportId = 3, metadata = metadata)
            assertEquals("Groceries (60.00) | Personal Care (40.00)", row[4])
            assertEquals("100.00", row[6]) // Amount remains total, preventing double counting
        }
    }

    @Test
    fun `toCsvRow formats comma-separated tags, groups, and goals`() {
        val txn = TransactionEntity(
            id = 104L,
            amount = BigDecimal("2000.00"),
            merchantName = "Resort Hotel",
            category = "Travel",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 2, 10, 18, 0, 0),
            currency = "INR",
            transactionHash = "hash4",
            groupId = 5L
        )

        val metadata = CsvExporter.ExportMetadata(
            tagsByTxnId = mapOf(104L to listOf("vacation", "weekend", "hotel")),
            groupsById = mapOf(5L to TransactionGroupEntity(id = 5L, name = "Goa Trip")),
            goalsById = mapOf(10L to GoalEntity(id = 10L, name = "Holiday Savings")),
            goalContributionsByTxnId = mapOf(
                104L to listOf(GoalContributionEntity(id = 1L, goalId = 10L, amount = BigDecimal("500.00"), transactionId = 104L))
            )
        )

        with(exporter) {
            val row = txn.toCsvRow(exportId = 4, metadata = metadata)
            assertEquals("vacation, weekend, hotel", row[13]) // Tags
            assertEquals("Goa Trip", row[14]) // Group
            assertEquals("Holiday Savings (500.00)", row[15]) // Goal
        }
    }

    @Test
    fun `toCsvRow formats internal and external linked transactions`() {
        val expenseTxn = TransactionEntity(
            id = 105L,
            amount = BigDecimal("10.00"),
            merchantName = "Lunch",
            category = "Food",
            transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 2, 12, 12, 0, 0),
            currency = "INR",
            transactionHash = "hash5"
        )

        // 105 is linked to 106 (present in export as row 2) and 999 (not in export -> external)
        every { tagDao.getAllTransactionTagPairs() } returns flowOf(emptyList())
        every { transactionSplitDao.getAllSplits() } returns flowOf(emptyList())
        every { transactionGroupDao.getAllGroups() } returns flowOf(emptyList())
        coEvery { goalDao.getAllGoals() } returns emptyList()
        coEvery { goalDao.getAllContributions() } returns emptyList()
        coEvery { transactionLinkDao.getAllLinksSync() } returns listOf(
            TransactionLinkEntity(id = 1L, expenseId = 105L, incomeId = 106L, expenseAmount = BigDecimal("6.00"), incomeAmount = BigDecimal("6.00")),
            TransactionLinkEntity(id = 2L, expenseId = 105L, incomeId = 999L, expenseAmount = BigDecimal("4.00"), incomeAmount = BigDecimal("4.00"))
        )
        coEvery { accountBalanceDao.getAllLatestBalancesOnce() } returns emptyList()
        coEvery { profileDao.getAllProfiles() } returns emptyList()

        val incomeTxn = TransactionEntity(
            id = 106L,
            amount = BigDecimal("6.00"),
            merchantName = "Friend Repay",
            category = "Income",
            transactionType = TransactionType.INCOME,
            dateTime = LocalDateTime.of(2026, 2, 12, 13, 0, 0),
            currency = "INR",
            transactionHash = "hash6"
        )

        val txns = listOf(expenseTxn, incomeTxn)
        val metadata = runBlocking { exporter.loadMetadata(txns) }

        with(exporter) {
            val expenseRow = expenseTxn.toCsvRow(exportId = 1, metadata = metadata)
            assertEquals("2, #999 (external)", expenseRow[16]) // Linked ID
            assertEquals("6.00, 4.00", expenseRow[17]) // Linked Amount

            val incomeRow = incomeTxn.toCsvRow(exportId = 2, metadata = metadata)
            assertEquals("1", incomeRow[16]) // Linked ID pointing back to expense (row 1)
            assertEquals("6.00", incomeRow[17]) // Linked Amount
        }
    }
}
