package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.backup.SharedBackupGoalContribution
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.backup.toSnapshot
import com.pennywiseai.shared.data.backup.toTables
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.domain.goals.InvalidGoalException
import com.pennywiseai.shared.domain.goals.SavingsGoals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Savings goals on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class SavingsGoalStoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val goals = db.goalDao()

    @AfterTest
    fun close() = db.close()

    private suspend fun newGoal(uid: String = "goal-1", currency: String = "JOD", alreadySavedMinor: Long = 0) = goals.create(
        SharedGoalEntity(
            uid = uid, name = "Test Goal", targetMinor = 500_000, currency = currency, alreadySavedMinor = alreadySavedMinor,
            createdAtEpochMillis = 1L, updatedAtEpochMillis = 1L
        )
    )

    private suspend fun put(goalId: Long, amountMinor: Long, uid: String, currency: String = "JOD") = goals.addContribution(
        SharedGoalContributionEntity(uid = uid, goalId = goalId, amountMinor = amountMinor, occurredAtEpochMillis = 1_000L, createdAtEpochMillis = 1L),
        currency
    )

    private suspend fun saved(goalId: Long): Long? {
        val goal = goals.goal(goalId) ?: return null
        return SavingsGoals.savedMinor(goal.alreadySavedMinor, goals.contributions(goalId).map { it.amountMinor })
    }

    @Test
    fun savedIsTheOpeningAmountPlusEveryContributionAndARepeatedSaveAddsNothing() = runTest {
        val id = newGoal(alreadySavedMinor = 10_005) // 10.005 JOD set aside before
        assertEquals(id, newGoal()) // the same form saved twice

        put(id, 3_001, "c-1")
        put(id, 7_004, "c-2")
        put(id, 7_004, "c-2") // a retried save
        put(id, -2_500, "c-3") // taken back out

        assertEquals(1, goals.goals().size)
        assertEquals(3, goals.contributions(id).size)
        assertEquals(17_510L, saved(id))
        // The list and detail reads return each goal with its own contributions.
        assertEquals(listOf("c-3", "c-2", "c-1").sorted(), goals.goalsWithContributions().single().second.map { it.uid }.sorted())
        assertEquals(3, goals.goalWithContributions(id)?.second?.size)
        assertNull(goals.goalWithContributions(id + 1))
    }

    @Test
    fun usdIsNeverPutIntoAJodGoal() = runTest {
        val id = newGoal()
        val refused = assertFailsWith<InvalidGoalException> { put(id, 10_000, "c-1", currency = "USD") }
        assertEquals("This goal is in JOD. Add money in JOD, not USD.", refused.message)
        assertTrue(goals.contributions(id).isEmpty())
    }

    @Test
    fun aGoalNeverEndsUpWithLessThanNothingSaved() = runTest {
        val id = newGoal()
        put(id, 5_000, "c-1")
        assertFailsWith<InvalidGoalException> { put(id, -5_001, "c-2") }
        put(id, -2_000, "c-3")
        // Removing the deposit would leave the withdrawal on its own.
        val deposit = goals.contributions(id).single { it.uid == "c-1" }
        assertFailsWith<InvalidGoalException> { goals.deleteContribution(deposit.id) }
        assertEquals(3_000L, saved(id))
        // Lowering the opening amount below what was withdrawn is refused the same way.
        assertFailsWith<InvalidGoalException> { goals.update(id, "Test Goal", 500_000, "JOD", alreadySavedMinor = -1, dueEpochMillis = null, nowEpochMillis = 2L) }
        assertEquals(3_000L, saved(id))
    }

    @Test
    fun aGoalsCurrencyIsFixedOnceMoneyWasPutTowardIt() = runTest {
        val id = newGoal()
        goals.update(id, "Test Trip", 300_000, "usd", alreadySavedMinor = 0, dueEpochMillis = 9_000L, nowEpochMillis = 2L)
        assertEquals("USD", goals.goal(id)?.currency)
        assertEquals(9_000L, goals.goal(id)?.dueEpochMillis)

        put(id, 1_000, "c-1", currency = "USD")
        assertFailsWith<InvalidGoalException> { goals.update(id, "Test Trip", 300_000, "JOD", 0, null, 3L) }
        assertEquals("USD", goals.goal(id)?.currency)
    }

    @Test
    fun anArchivedGoalKeepsItsMoneyButTakesNoMore() = runTest {
        val id = newGoal()
        put(id, 1_000, "c-1")
        goals.setArchived(id, archived = true, nowEpochMillis = 2L)
        assertFailsWith<InvalidGoalException> { put(id, 1_000, "c-2") }
        assertEquals(1_000L, saved(id))
        goals.setArchived(id, archived = false, nowEpochMillis = 3L)
        put(id, 1_000, "c-2")
        assertEquals(2_000L, saved(id))
    }

    @Test
    fun deletingAGoalDeletesItsContributionsAndASecondDeleteChangesNothing() = runTest {
        val id = newGoal()
        put(id, 1_000, "c-1")
        goals.delete(id)
        goals.delete(id)
        assertNull(goals.goal(id))
        assertTrue(goals.allContributions().isEmpty())
        assertFailsWith<InvalidGoalException> { put(id, 1_000, "c-2") }
    }

    @Test
    fun contributionsAreNotTransactionsAndMoveNoBalance() = runTest {
        db.ledgerDao().saveAccount(
            SharedAccountBalanceEntity(
                bankName = "Test Wallet", accountLast4 = "0001", timestampEpochMillis = 1L, balanceMinor = 100_000,
                accountType = "SAVINGS", isCreditCard = false, currency = "JOD", createdAtEpochMillis = 1L
            )
        )
        val id = newGoal()
        put(id, 25_000, "c-1")
        goals.deleteContribution(goals.contributions(id).single().id)
        put(id, 10_000, "c-2")

        // The spending figures read transactions only, and there are none.
        assertTrue(db.backupDao().read().transactions.isEmpty())
        assertEquals(100_000L, db.accountBalanceDao().getLatest("Test Wallet", "0001")?.balanceMinor)
    }

    @Test
    fun goalsRoundTripThroughABackupWithTheirUidsAndThreeDecimals() = runTest {
        val id = newGoal(alreadySavedMinor = 10_005)
        put(id, 3_001, "c-1")
        goals.setArchived(id, archived = true, nowEpochMillis = 2L)
        val exported = db.backupDao().read().toSnapshot()

        goals.delete(id)
        newGoal(uid = "goal-other")
        db.backupDao().replace(exported.toTables(nowEpochMillis = 5L))

        val restored = goals.goals().single()
        assertEquals("goal-1", restored.uid)
        assertTrue(restored.isArchived)
        assertEquals(listOf("c-1"), goals.contributions(restored.id).map { it.uid })
        assertEquals(13_006L, saved(restored.id))
        // Restoring the same file again leaves one copy.
        db.backupDao().replace(exported.toTables(nowEpochMillis = 6L))
        assertEquals(1, goals.goals().size)
        assertEquals(1, goals.allContributions().size)
    }

    @Test
    fun aBackupMadeBeforeGoalsLeavesTheGoalsHere() = runTest {
        newGoal()
        db.backupDao().replace(SharedBackupTables(emptyList(), emptyList(), emptyList(), emptyList()))
        assertEquals(1, goals.goals().size)
    }

    @Test
    fun aBackupGoalLeftBelowZeroRefusesTheWholeRestore() = runTest {
        newGoal()
        val damaged = db.backupDao().read().toSnapshot().let { snapshot ->
            snapshot.copy(goals = snapshot.goals!!.map { it.copy(contributions = listOf(SharedBackupGoalContribution("c-1", -1, 0L, null))) })
        }
        assertFailsWith<InvalidGoalException> { db.backupDao().replace(damaged.toTables(5L)) }
        assertEquals(1, goals.goals().size)
        assertTrue(goals.allContributions().isEmpty())
    }
}
