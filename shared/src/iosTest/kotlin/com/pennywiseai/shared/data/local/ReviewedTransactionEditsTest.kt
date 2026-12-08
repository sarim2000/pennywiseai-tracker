package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.review.SharedReviewedTransactionChange
import com.pennywiseai.shared.domain.review.SharedReviewedTransactionResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class ReviewedTransactionEditsTest {
    @Test
    fun stagesAndAppliesMetadataAndPreservesTheSourceAmountsAndIdentity() = runTest {
        withLedger { facade, database ->
            val id = row(database, "First")
            val original = checkNotNull(database.transactionDao().getById(id))
            database.tagDao().setTags(id, listOf("Previous tag"), 5)
            val review = facade.reviewedTransactionEdits()
            val inputs = listOf(SharedReviewedTransactionChange(id, "Groceries", listOf("Field work", "field WORK"), true))
            val draft = review.prepare(inputs)
            val item = draft.items.single()
            assertEquals(listOf("Previous tag"), item.beforeTags)
            assertEquals(listOf("Field work"), item.tags)
            assertEquals("Others", item.beforeCategory)
            assertEquals(original, database.transactionDao().getById(id))
            assertEquals(SharedReviewedTransactionResult.APPLIED, review.apply(draft) { true })
            val updated = checkNotNull(database.transactionDao().getById(id))
            assertEquals(original.copy(category = "Groceries", excludedFromAnalytics = true, updatedAtEpochMillis = updated.updatedAtEpochMillis), updated)
            assertEquals(listOf("Field work"), database.tagDao().tagsOf(id).map { it.name })
            assertEquals(SharedReviewedTransactionResult.STALE, review.apply(draft) { true })
            assertEquals(SharedReviewedTransactionResult.UNCHANGED, review.apply(review.prepare(inputs)) { true })
            assertEquals(updated, database.transactionDao().getById(id))
        }
    }

    @Test
    fun includesEmptyTagReplacementAndRollsBackIfTheLastApprovalCheckFails() = runTest {
        withLedger { facade, database ->
            val first = row(database, "First")
            val second = row(database, "Second")
            database.tagDao().setTags(first, listOf("Fixture tag"), 1)
            val review = facade.reviewedTransactionEdits()
            val draft = review.prepare(listOf(
                SharedReviewedTransactionChange(first, null, emptyList(), null),
                SharedReviewedTransactionChange(second, "Groceries", null, true)
            ))
            var checks = 0
            assertEquals(SharedReviewedTransactionResult.STALE, review.apply(draft) { ++checks <= 4 })
            assertEquals(5, checks)
            assertEquals(listOf("Fixture tag"), database.tagDao().tagsOf(first).map { it.name })
            assertFalse(checkNotNull(database.transactionDao().getById(second)).excludedFromAnalytics)
            assertEquals(SharedReviewedTransactionResult.APPLIED, review.apply(draft) { true })
            assertTrue(database.tagDao().tagsOf(first).isEmpty())
            assertTrue(checkNotNull(database.transactionDao().getById(second)).excludedFromAnalytics)
        }
    }

    @Test
    fun refusesInvalidOrStaleRowsAsOneProposalAndInvalidatesItAfterProfileSwitch() = runTest {
        withLedger { facade, database ->
            val id = row(database, "First")
            val review = facade.reviewedTransactionEdits()
            val update = SharedReviewedTransactionChange(id, "Groceries", null, true)
            assertFailsWith<IllegalArgumentException> {
                review.prepare(listOf(update, update.copy(id = Long.MAX_VALUE)))
            }
            assertFailsWith<IllegalArgumentException> {
                review.prepare(listOf(update.copy(category = "Salary")))
            }
            assertFailsWith<IllegalArgumentException> {
                review.prepare(listOf(update.copy(tags = listOf("\u200D"))))
            }
            val draft = review.prepare(listOf(update))
            val prior = PennyWiseSharedFacade.shared.profileId
            PennyWiseSharedFacade.selectProfile("personal")
            PennyWiseSharedFacade.selectProfile(prior)
            assertEquals(SharedReviewedTransactionResult.STALE, review.apply(draft) { true })
            assertEquals("Others", database.transactionDao().getById(id)?.category)
        }
    }

    private suspend fun row(database: SharedDatabase, label: String): Long =
        database.ledgerDao().insert(
            row = SharedTransactionEntity(
                amountMinor = 4250, currency = "JOD", merchantName = "Fixture $label", category = "Others",
                transactionType = "EXPENSE", occurredAtEpochMillis = 100
            ),
            opensAccount = false, now = 1, resolvesUnrecognizedSmsId = null, sourceSmsBody = null
        )

    private suspend fun withLedger(test: suspend (PennyWiseSharedFacade, SharedDatabase) -> Unit) {
        val previous = PennyWiseSharedFacade.shared.profileId
        val id = NSUUID.UUID().UUIDString.lowercase()
        try {
            val facade = PennyWiseSharedFacade.facadeForProfile(id)
            PennyWiseSharedFacade.selectProfile(id)
            facade.prepareProfile()
            test(facade, SharedDataGraph.forProfile(id).database)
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
