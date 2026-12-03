package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.domain.review.SharedReviewedPlanningResult
import com.pennywiseai.shared.domain.review.SharedReviewedRuleEdits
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

@OptIn(ExperimentalForeignApi::class)
class ReviewedRuleEditsTest {
    private val now = 1_782_864_000_000L
    private val destination = "Fixture Transport"
    private val condition = """{"field":"MERCHANT","operator":"STARTS_WITH","value":"Fixture"}"""
    private val action = """{"field":"CATEGORY","actionType":"SET","value":"Fixture Transport"}"""

    @Test
    fun stageIsReadOnlyAndHistoricalApprovalUsesThePreviewedSelectionAndRetainsMoney() = runTest {
        withLedger { _, review, database ->
            val transactions = database.transactionDao()
            val target = transactions.insert(transaction("Fixture Eligible"))
            val excluded = transactions.insert(transaction("Fixture Excluded").copy(excludedFromAnalytics = true))
            val categorized = transactions.insert(transaction("Fixture Classified", category = "Fixture Existing"))
            val transfer = transactions.insert(transaction("Fixture Transfer").copy(transactionType = "TRANSFER"))
            val split = transactions.insert(transaction("Fixture Split"))
            database.ledgerDao().replaceSplits(
                split, listOf(SharedTransactionSplit(destination, 1_000), SharedTransactionSplit("Fixture Existing", 500)), now
            )
            val irrelevant = transactions.insert(transaction("Independent Merchant"))
            val deleted = transactions.insert(transaction("Fixture Deleted").copy(isDeleted = true))
            val zero = transactions.insert(transaction("Fixture Zero").copy(amountMinor = 0))
            val beforeRows = listOf(target, excluded, categorized, transfer, split, irrelevant, deleted, zero).associateWith {
                assertNotNull(transactions.getById(it))
            }

            val draft = review.prepare("create_rule", create("uncategorized"))
            assertNull(draft.before)
            val after = assertNotNull(draft.after)
            assertNull(after.id)
            assertEquals(destination, after.actions.single().value)
            val preview = draft.historicalChanges.single()
            assertEquals(target, preview.transactionId)
            assertEquals(1_500L, preview.amountMinor)
            assertEquals("JOD", preview.currency)
            assertEquals("Others", preview.beforeCategory)
            assertEquals(destination, preview.afterCategory)
            assertEquals(beforeRows, beforeRows.keys.associateWith { transactions.getById(it) })
            assertTrue(database.ruleDao().listForReview().isEmpty())

            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(draft) { true })
            val rule = database.ruleDao().listForReview().single()
            assertEquals(beforeRows.getValue(target).copy(category = destination, updatedAtEpochMillis = now), transactions.getById(target))
            for (id in beforeRows.keys - target) assertEquals(beforeRows.getValue(id), transactions.getById(id))
            assertEquals(target, database.ruleDao().applicationsForReview(rule.id).single().transactionId)
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(draft) { true })

            val all = review.prepare("update_rule", """{"id":"${rule.id}","apply_to_past":"all"}""")
            assertEquals(setOf(excluded, categorized, zero), all.historicalChanges.map { it.transactionId }.toSet())
        }
    }

    @Test
    fun deletePreviewsExactAuditCountAndRejectsNewHistoryUntilReviewedAgain() = runTest {
        withLedger { _, review, database ->
            val transactions = database.transactionDao()
            val id = transactions.insert(transaction("Fixture First"))
            val created = review.prepare("create_rule", create("all"))
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(created) { true })
            val rule = database.ruleDao().listForReview().single()

            val updated = review.prepare("update_rule", """{"id":"${rule.id}","name":"Fixture Renamed","priority":7}""")
            assertEquals("Fixture Rule", updated.before?.name)
            assertEquals(7, updated.after?.priority)
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(updated) { true })
            val unchanged = review.prepare("update_rule", """{"id":"${rule.id}","priority":7}""")
            assertEquals(SharedReviewedPlanningResult.UNCHANGED, review.apply(unchanged) { true })

            val delete = """{"id":"${rule.id}"}"""
            val staleDelete = review.prepare("delete_rule", delete)
            assertEquals(1, staleDelete.deletedHistoryCount)
            assertNull(staleDelete.after)
            val nextId = transactions.insert(transaction("Fixture Second"))
            val applyToPast = review.prepare("update_rule", """{"id":"${rule.id}","apply_to_past":"all"}""")
            assertEquals(nextId, applyToPast.historicalChanges.single().transactionId)
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(applyToPast) { true })
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(staleDelete) { true })
            val before = listOf(id, nextId).map { assertNotNull(transactions.getById(it)) }
            val confirmedDelete = review.prepare("delete_rule", delete)
            assertEquals(2, confirmedDelete.deletedHistoryCount)
            assertEquals(SharedReviewedPlanningResult.APPLIED, review.apply(confirmedDelete) { true })
            assertTrue(database.ruleDao().listForReview().isEmpty())
            assertTrue(database.ruleDao().applicationsForReview(rule.id).isEmpty())
            assertEquals(before, listOf(id, nextId).map { transactions.getById(it) })
        }
    }

    @Test
    fun newCandidateChangedCategoryProfileSwitchAndRevokedApprovalRemainReadOnly() = runTest {
        withLedger { profile, review, database ->
            val transactions = database.transactionDao()
            val first = transactions.insert(transaction("Fixture Before"))
            val oldDraft = review.prepare("create_rule", create("all"))
            val next = transactions.insert(transaction("Fixture Later"))
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(oldDraft) { true })
            val newCategory = review.prepare("create_rule", create("all"))
            val category = database.categoryDao().listCategories().single { it.name == destination }
            database.categoryDao().update(category.copy(name = "Fixture Changed"))
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(newCategory) { true })
            database.categoryDao().update(category)
            val selection = review.prepare("create_rule", create("all"))
            PennyWiseSharedFacade.selectProfile("personal")
            PennyWiseSharedFacade.selectProfile(profile)
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(selection) { true })

            val revoked = review.prepare("create_rule", create("all"))
            var checks = 0
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(revoked) { ++checks < 4 })
            assertEquals(4, checks)
            assertTrue(database.ruleDao().listForReview().isEmpty())
            assertTrue(database.ruleApplicationDao().recent(null).isEmpty())
            assertEquals(listOf("Others", "Others"), listOf(first, next).map { transactions.getById(it)?.category })
            assertEquals(SharedReviewedPlanningResult.STALE, review.apply(revoked) { true })
        }
    }

    private fun create(mode: String): String =
        """{"name":"Fixture Rule","conditions":[$condition],"actions":[$action],"apply_to_past":"$mode"}"""

    private fun transaction(merchant: String, category: String = "Others") =
        SharedTransactionEntity(
            amountMinor = 1_500, currency = "JOD", merchantName = merchant, category = category,
            transactionType = "EXPENSE", occurredAtEpochMillis = now - 1_000
        )

    private suspend fun withLedger(test: suspend (String, SharedReviewedRuleEdits, SharedDatabase) -> Unit) {
        val previous = PennyWiseSharedFacade.shared.profileId
        val id = NSUUID.UUID().UUIDString.lowercase()
        try {
            PennyWiseSharedFacade.selectProfile(id)
            val scope = SharedDataGraph.scope(id)
            val database = scope.graph().database
            val categories = database.categoryDao()
            for (name in listOf(destination, "Fixture Existing")) {
                categories.appendCustom(SharedCategoryEntity(name = name, colorHex = "#336699", createdAtEpochMillis = now, updatedAtEpochMillis = now))
            }
            test(id, SharedReviewedRuleEdits(scope, now = { now }), database)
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
