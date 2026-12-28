package com.pennywiseai.tracker.data.backup

import com.pennywiseai.shared.data.backup.SharedAndroidBackupWriter
import com.pennywiseai.shared.data.backup.SharedAndroidExportReceipt
import com.pennywiseai.shared.data.backup.SharedBackupAccount
import com.pennywiseai.shared.data.backup.SharedBackupBudget
import com.pennywiseai.shared.data.backup.SharedBackupBudgetCategory
import com.pennywiseai.shared.data.backup.SharedBackupCategory
import com.pennywiseai.shared.data.backup.SharedBackupExport
import com.pennywiseai.shared.data.backup.SharedBackupGoal
import com.pennywiseai.shared.data.backup.SharedBackupGoalContribution
import com.pennywiseai.shared.data.backup.SharedBackupLoan
import com.pennywiseai.shared.data.backup.SharedBackupLoanPayment
import com.pennywiseai.shared.data.backup.SharedBackupSnapshot
import com.pennywiseai.shared.data.backup.SharedBackupTransaction
import com.pennywiseai.shared.data.backup.SharedBackupTrip
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.ledgerType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class IosPortableBackupDecodeTest {
    @Test
    fun decodesIphoneLedgerWithAndroidsProductionSerializersAndTransferLogic() {
        val date = 1_781_481_600_000L
        val expense = SharedBackupTransaction(
            merchantName = "Test Store",
            category = "Food",
            amountMinor = 10_005,
            currency = "JOD",
            transactionType = "EXPENSE",
            occurredAtEpochMillis = date,
            note = "Synthetic memo",
            bankName = "Test Bank",
            accountLast4 = "0001",
            transactionHash = "synthetic-source-hash",
            reference = "synthetic-reference",
            balanceAfterMinor = 89_995,
            splits = listOf(SharedTransactionSplit("Food", 5_001), SharedTransactionSplit("Work", 5_004)),
            tags = listOf("Test Tag")
        )
        val refund = expense.copy(
            amountMinor = 1_005,
            transactionType = "INCOME",
            transactionHash = null,
            splits = emptyList(),
            isRefund = true,
            excludedFromAnalytics = true
        )
        val from = expense.copy(
            transactionType = "TRANSFER",
            bankName = "Test Cash",
            accountLast4 = null,
            transactionHash = null,
            transferPairId = "synthetic-pair",
            splits = emptyList(),
            tags = emptyList()
        )
        val to = from.copy(bankName = "Test Savings", accountLast4 = "0002", isTransferIn = true)
        val snapshot = SharedBackupSnapshot(
            categories = listOf(SharedBackupCategory("Food", "#336699", false, true, 0)),
            accounts = listOf(SharedBackupAccount("Test Bank", "0001", 89_995, "JOD", "SAVINGS", false, date, lowBalanceThresholdMinor = 12_345)),
            budgets = listOf(
                SharedBackupBudget(
                    "Test Budget", 111_000, "monthly", "LIMIT", "JOD", true,
                    date, date + 86_400_000 * 30L, listOf(SharedBackupBudgetCategory("Food", 30_000)),
                    repeatAnchor = 15,
                    rolloverSinceEpochMillis = date
                )
            ),
            transactions = listOf(expense.copy(tripUid = "synthetic-trip"), refund, from, to),
            goals = listOf(
                SharedBackupGoal(
                    "test-goal", "Test Goal", 50_000, "JOD", 1_002,
                    date + 86_400_000 * 30L, false, date,
                    listOf(SharedBackupGoalContribution("test-goal-contribution", 2_005, date, null, sourceTransactionIndex = 0))
                )
            ),
            loans = listOf(
                SharedBackupLoan(
                    "test-loan", "Test Person", "LENT", 100_000, "JOD", null, date, date,
                    listOf(SharedBackupLoanPayment("test-payment", 33_005, date, null))
                )
            ),
            trips = listOf(SharedBackupTrip("synthetic-trip", "Test Trip", null, date, date, date))
        )
        val result = SharedAndroidBackupWriter.encodeWithReceipts(
            SharedBackupExport(snapshot, listOf(17, 19, 23, 29)),
            "ad27a740-267f-4d80-b440-8481e354037d",
            "UTC",
            date,
            listOf(SharedAndroidExportReceipt(0, true, "JVBERi0=")),
            0
        )
        val backup = backupJson.decodeFromString<PennyWiseBackup>(checkNotNull(result.json))

        assertEquals(PennyWiseBackup.CURRENT_FORMAT, backup.format)
        assertEquals("Food", backup.database.categories.single().name)
        val ledger = backup.database.transactions
        assertEquals("synthetic-source-hash", ledger[0].transactionHash)
        assertEquals(BigDecimal("10.005"), ledger[0].amount)
        assertEquals(BigDecimal("89.995"), ledger[0].balanceAfter)
        assertEquals("JOD", ledger[0].currency)
        assertEquals("synthetic-reference", ledger[0].reference)
        assertEquals(1, backup.metadata.statistics.totalReceipts)
        assertEquals(ledger[0].receiptPath, backup.receipts.single().path)
        assertEquals("JVBERi0=", backup.receipts.single().dataBase64)
        assertEquals(BudgetImpactType.DEDUCT_SPENT, ledger[1].budgetImpactType)
        assertEquals("Food", ledger[1].budgetCategory)
        assertTrue(ledger[1].excludedFromAnalytics)
        assertEquals(TransactionType.EXPENSE, ledger[2].ledgerType())
        assertEquals(TransactionType.INCOME, ledger[3].ledgerType())
        assertEquals(ledger[2].transferPairId, ledger[3].transferPairId)
        assertEquals(listOf(ledger[0].id, ledger[0].id), backup.database.transactionSplits.map { it.transactionId })
        assertEquals(listOf(BigDecimal("5.001"), BigDecimal("5.004")), backup.database.transactionSplits.map { it.amount })
        val tag = backup.database.tags.single()
        assertEquals("Test Tag", tag.name)
        assertEquals(2, backup.database.transactionTagCrossRefs.size)
        assertTrue(backup.database.transactionTagCrossRefs.all { it.tagId == tag.id && it.transactionId in ledger.take(2).map { row -> row.id } })
        assertEquals(BigDecimal("89.995"), backup.database.accountBalances.single().balance)
        assertEquals(BigDecimal("12.345"), backup.database.accountBalances.single().lowBalanceThreshold)
        assertEquals("MANUAL", backup.database.accountBalances.single().sourceType)
        assertEquals(15, backup.database.budgets.single().monthStartDay)
        assertTrue(backup.database.budgets.single().rolloverEnabled)
        assertEquals(backup.database.budgets.single().id, backup.database.budgetCategories.single().budgetId)
        assertEquals(backup.database.transactionGroups.single().id, ledger[0].groupId)
        assertEquals(backup.database.goals.single().id, backup.database.goalContributions.single().goalId)
        assertEquals(ledger[0].id, backup.database.goalContributions.single().transactionId)
        assertEquals(BigDecimal("2.005"), backup.database.goalContributions.single().amount)
        assertTrue(backup.database.loans.isEmpty())
        assertEquals(1, result.omittedSections["active loans with unsupported repayments"])
    }
}
