package com.pennywiseai.tracker.data.backup

import com.pennywiseai.shared.data.backup.SharedAndroidBackupWriter
import com.pennywiseai.shared.data.backup.SharedBackupCategory
import com.pennywiseai.shared.data.backup.SharedBackupExport
import com.pennywiseai.shared.data.backup.SharedBackupSnapshot
import com.pennywiseai.shared.data.backup.SharedBackupTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.ledgerType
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
            accounts = emptyList(),
            budgets = emptyList(),
            transactions = listOf(expense, refund, from, to)
        )
        val result = SharedAndroidBackupWriter.encode(
            SharedBackupExport(snapshot, listOf(17, 19, 23, 29)),
            "ad27a740-267f-4d80-b440-8481e354037d",
            "UTC",
            date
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
        assertTrue(backup.database.accountBalances.isEmpty())
    }
}
