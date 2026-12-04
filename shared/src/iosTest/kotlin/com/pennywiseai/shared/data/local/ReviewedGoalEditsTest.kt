package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.review.SharedReviewedGoalEdits
import com.pennywiseai.shared.domain.review.SharedReviewedPlanningResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class ReviewedGoalEditsTest {
    private val now = 1_782_864_000_000L

    @Test
    fun stagesAndAppliesCreateUpdateAndDeleteWhileKeepingFundingTransactions() = runTest {
        withLedger { _, review, database ->
            val goals = database.goalDao()
            val draft = review.prepare(
                "create_goal", """{"name":"Fixture Goal","target_amount":"20.005","already_saved":"2.010","currency":"JOD"}""", "USD"
            )
            assertNull(draft.before)
            val proposed = assertNotNull(draft.after)
            assertNull(proposed.id)
            assertEquals("2027-07-01", proposed.dueDate)
            assertEquals(20_005L, proposed.targetMinor)
            assertEquals(2_010L, proposed.alreadySavedMinor)
            assertTrue(goals.goals().isEmpty())
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(draft) { true })
            val goal = goals.goals().single()

            val transaction = SharedTransactionEntity(
                amountMinor = 5_000, currency = "JOD", merchantName = "Fixture Merchant", category = "Others",
                transactionType = "EXPENSE", occurredAtEpochMillis = now
            )
            val transactionId = database.transactionDao().insert(transaction)
            val funding = SharedGoalContributionEntity(
                uid = "fixture-funding", goalId = goal.id, amountMinor = 1_005, occurredAtEpochMillis = now,
                createdAtEpochMillis = now, transactionId = transactionId
            )
            goals.addContribution(funding, "JOD")
            goals.addContribution(funding.copy(uid = "fixture-second-funding", amountMinor = 1_000), "JOD")
            val contributions = goals.contributions(goal.id)
            val update = review.prepare(
                "update_goal", """{"id":"${goal.id}","name":"Fixture Edited Goal","target_amount":"30.00"}""", "USD"
            )
            val before = assertNotNull(update.before)
            val after = assertNotNull(update.after)
            assertEquals(4_015L, before.savedMinor)
            assertEquals(before.savedMinor, after.savedMinor)
            assertEquals(30_000L, after.targetMinor)
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(update) { true })
            val updated = assertNotNull(goals.goal(goal.id))
            assertEquals(goal.copy(name = "Fixture Edited Goal", targetMinor = 30_000), updated)
            assertEquals(contributions, goals.contributions(goal.id))

            val unchanged = review.prepare("update_goal", """{"id":"${goal.id}","target_amount":"30.000"}""", "USD")
            assertEquals(SharedReviewedPlanningResult.UNCHANGED, review.apply(unchanged) { true })
            assertEquals(updated, goals.goal(goal.id))
            val deletion = review.prepare("delete_goal", """{"id":"${goal.id}"}""", "USD")
            val impact = assertNotNull(deletion.before)
            assertNull(deletion.after)
            assertEquals(2, impact.contributionCount)
            assertEquals(1, impact.linkedTransactionCount)
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(deletion) { true })
            assertNull(goals.goal(goal.id))
            assertTrue(goals.contributions(goal.id).isEmpty())
            assertEquals(transaction.copy(id = transactionId), database.transactionDao().getById(transactionId))
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(draft) { true })
            assertTrue(goals.goals().isEmpty())
        }
    }

    @Test
    fun rejectsAStaleFundingSnapshotAndATransientSwitchToAnotherLedger() = runTest {
        withLedger { profileId, review, database ->
            val dao = database.goalDao()
            val create = review.prepare("create_goal", """{"name":"Fixture Goal","target_amount":"20.00"}""", "USD")
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(create) { true })
            val goal = dao.goals().single()
            val pendingDelete = review.prepare("delete_goal", """{"id":"${goal.id}"}""", "USD")
            dao.addContribution(
                SharedGoalContributionEntity(
                    uid = "fixture-deposit", goalId = goal.id, amountMinor = 25, occurredAtEpochMillis = now,
                    createdAtEpochMillis = now
                ),
                "USD"
            )
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(pendingDelete) { true })
            val draft = review.prepare("update_goal", """{"id":"${goal.id}","name":"Fixture Changed"}""", "USD")
            PennyWiseSharedFacade.selectProfile("personal")
            PennyWiseSharedFacade.selectProfile(profileId)
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(draft) { true })
            assertEquals(goal, dao.goal(goal.id))
            assertEquals(1, dao.contributions(goal.id).size)
        }
    }

    @Test
    fun rechecksDuplicateNamesAndRollsBackAfterRevokedApproval() = runTest {
        withLedger { _, review, database ->
            val first = review.prepare("create_goal", """{"name":"Fixture Goal","target_amount":"20.00"}""", "USD")
            val duplicate = review.prepare("create_goal", """{"name":"fixture goal","target_amount":"10.00"}""", "USD")
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(first) { true })
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(duplicate) { true })

            val another = review.prepare("create_goal", """{"name":"Fixture Second","target_amount":"10.00"}""", "USD")
            var checks = 0
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(another) { ++checks < 4 })
            assertEquals(4, checks)
            assertFalse(database.goalDao().goals().any { it.name == "Fixture Second" })
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(another) { true })
        }
    }

    private suspend fun withLedger(test: suspend (String, SharedReviewedGoalEdits, SharedDatabase) -> Unit) {
        val previous = PennyWiseSharedFacade.shared.profileId
        val id = NSUUID.UUID().UUIDString.lowercase()
        try {
            PennyWiseSharedFacade.selectProfile(id)
            val scope = SharedDataGraph.scope(id)
            test(id, SharedReviewedGoalEdits(scope, now = { now }, timeZone = { TimeZone.UTC }), scope.graph().database)
        } finally {
            PennyWiseSharedFacade.selectProfile(previous)
            SharedDataGraph.forProfile(id).database.close()
            val file = "${NSHomeDirectory()}/Documents/pennywise_profile_$id.db"
            for (suffix in listOf("", "-shm", "-wal")) {
                NSFileManager.defaultManager.removeItemAtPath(file + suffix, error = null)
            }
        }
    }
}
