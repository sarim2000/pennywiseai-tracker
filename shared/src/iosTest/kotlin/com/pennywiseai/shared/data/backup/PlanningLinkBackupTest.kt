package com.pennywiseai.shared.data.backup

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.SharedDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PlanningLinkBackupTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val backups = db.backupDao()

    @AfterTest
    fun close() = db.close()

    @Test
    fun hashlessSourceSurvivesARestoreAndDeletingItDetachesBothMovements() = runTest {
        val backup = fixture()
        backups.replace(backup.toTables(10))
        val id = backups.read().transactions.single().id
        assertEquals(id, db.goalDao().allContributions().single().transactionId)
        assertEquals(id, db.loanDao().allPayments().single().transactionId)
        val saved = backups.read().toSnapshot()
        assertEquals(0, saved.goals?.single()?.contributions?.single()?.sourceTransactionIndex)
        assertEquals(0, saved.loans?.single()?.payments?.single()?.sourceTransactionIndex)

        backups.replace(saved.toTables(20))
        val restored = backups.read().transactions.single().id
        db.ledgerDao().softDelete(restored, 30)
        assertNull(db.goalDao().allContributions().single().transactionId)
        assertNull(db.loanDao().allPayments().single().transactionId)
        val split = backups.read().toSnapshot()
        assertEquals(600L, split.goals?.single()?.contributions?.single()?.amountMinor)
        assertEquals(405L, split.loans?.single()?.payments?.single()?.amountMinor)
        assertEquals(0, split.transactions.size)
    }

    @Test
    fun overallocatedNativeBackupRollsBackBothLinksAndTheirSources() = runTest {
        val initial = fixture()
        backups.replace(initial.toTables(10))
        val before = backups.read().toSnapshot()
        assertFailsWith<IllegalArgumentException> { backups.replace(fixture(repayment = 406).toTables(20)) }
        assertEquals(before, backups.read().toSnapshot())
    }

    @Test
    fun androidMergeUsesAnExistingLocalSourceAndKeepsAnUnresolvedShareStandalone() = runTest {
        val incoming = fixture(hash = "stable-source")
        val local = fixture(hash = "stable-source", repayment = 406).copy(loans = emptyList())
        backups.replace(local.toTables(10))
        val localId = backups.read().transactions.single().id
        val result = backups.mergeAndroid(incoming.toTables(20))
        assertEquals(0, result.transactions)
        assertEquals(0, result.unlinkedMovements)
        assertEquals(localId, db.loanDao().allPayments().single().transactionId)

        val other = fixture(hash = "stable-source").let { snapshot ->
            snapshot.copy(loans = snapshot.loans?.map { it.copy(uid = "another-loan", payments = it.payments.map { p -> p.copy(uid = "another-payment") }) })
        }
        val incompatible = backups.mergeAndroid(other.toTables(30))
        assertEquals(1, incompatible.unlinkedMovements)
        assertNull(db.loanDao().allPayments().single { it.uid == "another-payment" }.transactionId)
        assertEquals(1, backups.read().transactions.size)
    }

    private fun fixture(hash: String? = null, repayment: Long = 405) = SharedBackupSnapshot(
        categories = emptyList(),
        accounts = emptyList(),
        budgets = emptyList(),
        transactions = listOf(
            SharedBackupTransaction(
                merchantName = "Ledger fixture", category = "Others", amountMinor = 1_005,
                currency = "JOD", transactionType = "EXPENSE", occurredAtEpochMillis = 5,
                note = null, bankName = null, accountLast4 = null, transactionHash = hash, reference = null, balanceAfterMinor = null
            )
        ),
        goals = listOf(
            SharedBackupGoal(
                uid = "goal-fixture", name = "Goal fixture", targetMinor = 7_000, currency = "JOD",
                alreadySavedMinor = 0, dueEpochMillis = null, isArchived = false, createdAtEpochMillis = 0,
                contributions = listOf(SharedBackupGoalContribution("contribution-fixture", 600, 5, null, 0))
            )
        ),
        loans = listOf(
            SharedBackupLoan(
                uid = "loan-fixture", personName = "Loan fixture", direction = "BORROWED",
                amountMinor = 5_000, currency = "JOD", note = null, occurredAtEpochMillis = 0,
                createdAtEpochMillis = 0, payments = listOf(SharedBackupLoanPayment("repayment-fixture", repayment, 5, null, 0))
            )
        )
    )
}
