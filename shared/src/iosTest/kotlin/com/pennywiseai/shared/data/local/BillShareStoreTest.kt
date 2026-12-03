package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.repository.mapper.toDomain
import com.pennywiseai.shared.domain.money.CurrencyConverter
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.toItem
import com.pennywiseai.shared.domain.usecase.BillSharing
import com.pennywiseai.shared.domain.usecase.PlanningLinks
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BillShareStoreTest {
    @Test
    @OptIn(ExperimentalForeignApi::class)
    fun immutableSharesKeepTheGrossChargeAndDebtAcrossRestoreAndDeletion() = runTest {
        val profile = NSUUID.UUID().UUIDString.lowercase()
        val db = SharedDataGraph.forProfile(profile).database
        val shares = BillSharing.forProfile(profile)
        try {
            val source = add(db, "EXPENSE", 1_005)
            assertNull(shares.allocate("bill-share-fixture", source, 405, null, "Test Recipient"))
            assertNull(shares.allocate("bill-share-fixture", source, 405, null, "Test Recipient"))
            assertNotNull(shares.allocate("too-much", source, 601, null, "Test Other"))
            assertNotNull(shares.allocate("same-person", source, 100, null, "test recipient"))
            val bill = db.transactionDao().getWithSplitsById(source)!!.toDomain().toItem()
            assertEquals(1_005L, bill.amountMinor)
            assertEquals(405L, bill.billShareMinor)
            assertEquals(600L, PeriodSpending.spendMinor(bill))
            val loan = db.loanDao().loans().single()
            assertEquals(405L, loan.amountMinor)

            val backup = db.backupDao().read().toSnapshot()
            assertEquals(0, backup.extras!!.billShares!!.single().sourceTransactionIndex)
            db.backupDao().replace(backup.toTables(10))
            val restoredSource = db.backupDao().read().transactions.single().id
            val restoredLoan = db.loanDao().loans().single()
            assertEquals(405L, shares.sharesForTransaction(restoredSource).single().amountMinor)
            assertEquals(405L, restoredLoan.amountMinor)

            val incoming = add(db, "INCOME", 600)
            val planning = PlanningLinks.forProfile(profile)
            assertNull(planning.addLoanRepayment("payment-fixture", restoredLoan.id, incoming, 205, null))
            assertEquals(205L, db.loanDao().payments(restoredLoan.id).single().amountMinor)
            val charge = db.transactionDao().getWithSplitsById(restoredSource)!!.toDomain().toItem()
            val incomingRow = db.transactionDao().getWithSplitsById(incoming)!!.toDomain().toItem()
            assertEquals(600L, incomingRow.amountMinor)
            assertEquals(205L, incomingRow.billRepaymentMinor)
            val period = PeriodSpending.totals(listOf(charge, incomingRow))
            assertEquals(listOf(CurrencyTotal("JOD", 600)), period.spent)
            assertEquals(listOf(CurrencyTotal("JOD", 395)), period.income)
            assertEquals(listOf(CurrencyTotal("JOD", -205)), period.net)
            val usd = CurrencyConverter("USD", mapOf("JOD" to 2_000_000L)).totalsOf(period)
            assertEquals(120L, usd.spent.amountMinor)
            assertEquals(79L, usd.income.amountMinor)
            assertEquals(-41L, usd.net.amountMinor)

            db.ledgerDao().softDelete(restoredSource, 15)
            assertNull(shares.sharesForLoan(restoredLoan.id).single().transactionId)
            assertEquals(395L, PeriodSpending.incomeMinor(db.transactionDao().getWithSplitsById(incoming)!!.toDomain().toItem()))
            assertEquals(1, db.backupDao().read().transactions.size)
        } finally {
            remove(profile, db)
        }
    }

    @Test
    @OptIn(ExperimentalForeignApi::class)
    fun archiveAndSharesAreProfileLocalEvenWhenTransactionIdsMatch() = runTest {
        val first = NSUUID.UUID().UUIDString.lowercase()
        val second = NSUUID.UUID().UUIDString.lowercase()
        val a = SharedDataGraph.forProfile(first).database
        val b = SharedDataGraph.forProfile(second).database
        val previous = SharedDataGraph.activeProfileId()
        try {
            val rowA = add(a, "EXPENSE", 1_005)
            val rowB = add(b, "EXPENSE", 1_005)
            assertEquals(rowA, rowB)
            val editor = BillSharing.forProfile(first)
            PennyWiseSharedFacade.selectProfile(second)
            assertNull(editor.allocate("first-fixture", rowA, 405, null, "Test Recipient"))
            assertTrue(BillSharing.forProfile(second).sharesForTransaction(rowB).isEmpty())
            assertTrue(b.loanDao().loans().isEmpty())

            val loan = a.loanDao().loans().single()
            assertNull(editor.archiveLoan(loan.id, true))
            assertTrue(a.loanDao().loan(loan.id)!!.isArchived)
            val newBill = add(a, "EXPENSE", 2_000)
            assertNotNull(editor.allocate("archived-fixture", newBill, 500, loan.id, null))
            assertEquals(405L, a.loanDao().loan(loan.id)!!.amountMinor)
            val saved = a.backupDao().read().toSnapshot()
            assertTrue(saved.loans!!.single().isArchived)
            assertEquals(405L, saved.extras!!.billShares!!.single().amountMinor)
        } finally {
            PennyWiseSharedFacade.selectProfile(previous)
            remove(first, a)
            remove(second, b)
        }
    }

    private suspend fun add(db: SharedDatabase, type: String, amount: Long): Long = db.ledgerDao().insert(
        SharedTransactionEntity(
            amountMinor = amount, merchantName = "Bill Share Fixture", category = "Food", transactionType = type,
            occurredAtEpochMillis = 5, currency = "JOD"
        ),
        opensAccount = false, now = 10, resolvesUnrecognizedSmsId = null, sourceSmsBody = null
    )

    @OptIn(ExperimentalForeignApi::class)
    private fun remove(profile: String, db: SharedDatabase) {
        db.close()
        val file = "${NSHomeDirectory()}/Documents/pennywise_profile_$profile.db"
        for (suffix in listOf("", "-shm", "-wal")) NSFileManager.defaultManager.removeItemAtPath(file + suffix, error = null)
    }
}
