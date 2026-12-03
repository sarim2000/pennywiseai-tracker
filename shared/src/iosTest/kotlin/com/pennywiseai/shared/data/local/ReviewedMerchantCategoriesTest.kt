package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.domain.review.SharedReviewedMerchantCategoryChange
import com.pennywiseai.shared.domain.review.SharedReviewedMerchantCategoryResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class ReviewedMerchantCategoriesTest {
    @Test
    fun onlyReviewedUnsplitAndUnlinkedPurchasesMoveAndLearningFoldsAsciiCase() = runTest {
        withLedger { facade, database ->
            val transactions = database.transactionDao()
            val categories = facade.reviewedMerchantCategories()
            val spend = transactions.insert(transaction())
            val card = transactions.insert(transaction("fixture MARKET", type = "CREDIT"))
            val filed = transactions.insert(transaction(category = "Food & Dining"))
            val prefix = transactions.insert(transaction("Fixture Market North"))
            val incoming = transactions.insert(transaction(type = "INCOME"))
            val refund = transactions.insert(transaction(type = "INCOME").copy(isRefund = true))
            val transfer = transactions.insert(transaction(type = "TRANSFER"))
            val split = transactions.insert(transaction())
            database.ledgerDao().replaceSplits(
                split, listOf(SharedTransactionSplit("Dining", 1000), SharedTransactionSplit("Travel", 1500)), 20
            )
            val loanPayment = transactions.insert(transaction())
            val loan = database.loanDao().create(SharedLoanEntity(
                uid = "loan-test", personName = "Fixture person", direction = "BORROWED", amountMinor = 5000,
                currency = "JOD", occurredAtEpochMillis = 100, createdAtEpochMillis = 100, updatedAtEpochMillis = 100
            ))
            database.loanDao().addPayment(
                SharedLoanPaymentEntity(uid = "payment-test", loanId = loan, amountMinor = 1000,
                    occurredAtEpochMillis = 100, createdAtEpochMillis = 100, transactionId = loanPayment), "JOD"
            )
            val savings = transactions.insert(transaction())
            val goal = database.goalDao().create(SharedGoalEntity(
                uid = "goal-test", name = "Fixture savings", targetMinor = 10000,
                currency = "JOD", createdAtEpochMillis = 100, updatedAtEpochMillis = 100
            ))
            database.goalDao().addContribution(
                SharedGoalContributionEntity(uid = "contribution-test", goalId = goal, amountMinor = 1000,
                    occurredAtEpochMillis = 100, createdAtEpochMillis = 100, transactionId = savings), "JOD"
            )
            val tripExpense = transactions.insert(transaction())
            val trip = database.tripDao().create(SharedTripEntity(
                uid = "trip-test", name = "Fixture trip", createdAtEpochMillis = 100, updatedAtEpochMillis = 100
            ))
            database.tripDao().setTrip(tripExpense, trip)
            val gone = transactions.insert(transaction().copy(isDeleted = true))

            val change = change("fixture Market")
            val draft = categories.prepare(listOf(change))
            val item = draft.items.single()
            assertNull(item.previousCategory)
            assertEquals("Others", item.fromCategory)
            assertEquals("Groceries", item.category)
            assertEquals(2, item.pastTransactionCount)
            assertEquals(listOf(spend, card), item.pastTransactions.map { it.id })
            assertTrue(item.pastTransactions.all { it.currency == "JOD" && it.amountMinor == 2500L })
            assertNull(database.merchantMappingDao().getByMerchant("Fixture Market"))
            val originalSpend = checkNotNull(transactions.getById(spend))

            assertEquals(SharedReviewedMerchantCategoryResult.APPLIED, categories.apply(draft) { true })
            val updated = checkNotNull(transactions.getById(spend))
            assertEquals(originalSpend.copy(category = "Groceries", updatedAtEpochMillis = updated.updatedAtEpochMillis), updated)
            assertEquals("Groceries", transactions.getById(card)?.category)
            assertEquals("Food & Dining", transactions.getById(filed)?.category)
            for (id in listOf(prefix, incoming, refund, transfer, split, loanPayment, savings, tripExpense, gone)) {
                assertEquals("Others", transactions.getById(id)?.category)
            }
            assertEquals("Groceries", database.merchantMappingDao().getByMerchant("  FIXTURE MARKET ")?.category)
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, categories.apply(draft) { true })
            assertEquals(SharedReviewedMerchantCategoryResult.UNCHANGED, categories.apply(categories.prepare(listOf(change))) { true })
            val incomeDraft = categories.prepare(listOf(SharedReviewedMerchantCategoryChange("Fixture Market", "Salary", null)))
            assertEquals(listOf(incoming), incomeDraft.items.single().pastTransactions.map { it.id })
            assertEquals(SharedReviewedMerchantCategoryResult.APPLIED, categories.apply(incomeDraft) { true })
            assertEquals("Salary", transactions.getById(incoming)?.category)
            assertEquals("Others", transactions.getById(refund)?.category)
        }
    }

    @Test
    fun respectsAnExplicitSourceAndCanLearnForAPayeeWithNoEligibleRows() = runTest {
        withLedger { facade, database ->
            val dao = database.transactionDao()
            val editorial = facade.reviewedMerchantCategories()
            val prior = dao.insert(transaction(category = "Food & Dining"))
            val untouched = dao.insert(transaction())
            val income = dao.insert(transaction(type = "INCOME", category = "Food & Dining"))
            val learnedOnly = dao.insert(transaction("Fixture Books", category = "Travel"))
            val learned = database.merchantMappingDao()
            learned.upsert(SharedMerchantMappingEntity("Fixture Market", "Travel", 1, Long.MAX_VALUE))
            learned.upsert(SharedMerchantMappingEntity("Fixture MARKET", "Food & Dining", 1, 100))

            val draft = editorial.prepare(listOf(change("Fixture Market", source = "food & dining"), change("Fixture Books")))
            assertEquals("Travel", draft.items.first().previousCategory)
            assertEquals("Food & Dining", draft.items.first().fromCategory)
            assertEquals(listOf(prior), draft.items.first().pastTransactions.map { it.id })
            assertEquals(0, draft.items.last().pastTransactionCount)
            assertEquals(SharedReviewedMerchantCategoryResult.APPLIED, editorial.apply(draft) { true })
            assertEquals("Groceries", dao.getById(prior)?.category)
            assertEquals("Others", dao.getById(untouched)?.category)
            assertEquals("Food & Dining", dao.getById(income)?.category)
            assertEquals("Travel", dao.getById(learnedOnly)?.category)
            assertEquals("Groceries", learned.getByMerchant("FIXTURE MARKET")?.category)
            assertEquals("Groceries", learned.getByMerchant("FIXTURE BOOKS")?.category)
            assertEquals(2, learned.matchingMappings("Fixture Market").size)
        }
    }

    @Test
    fun ledgerChangesProfileChangesAndRevocationCannotPartiallyCommit() = runTest {
        withLedger { facade, database ->
            val rows = database.transactionDao()
            val first = rows.insert(transaction())
            val second = rows.insert(transaction("Fixture Books"))
            val editor = facade.reviewedMerchantCategories()
            val changes = listOf(change("Fixture Market"), change("Fixture Books"))

            val rowDraft = editor.prepare(changes)
            val original = checkNotNull(rows.getById(second))
            rows.update(original.copy(amountMinor = 2501))
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, editor.apply(rowDraft) { true })
            assertEquals("Others", rows.getById(first)?.category)
            assertNull(database.merchantMappingDao().getByMerchant("Fixture Market"))

            val setDraft = editor.prepare(changes)
            rows.insert(transaction("fixture market"))
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, editor.apply(setDraft) { true })

            val profileDraft = editor.prepare(changes)
            PennyWiseSharedFacade.selectProfile("personal")
            PennyWiseSharedFacade.selectProfile(facade.profileId)
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, editor.apply(profileDraft) { true })

            val revokeDraft = editor.prepare(changes)
            var checks = 0
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, editor.apply(revokeDraft) { ++checks <= 3 })
            assertEquals(4, checks)
            assertEquals("Others", rows.getById(first)?.category)
            assertEquals("Others", rows.getById(second)?.category)
            assertNull(database.merchantMappingDao().getByMerchant("Fixture Market"))
            assertNull(database.merchantMappingDao().getByMerchant("Fixture Books"))

            val mappingDraft = editor.prepare(changes)
            database.merchantMappingDao().upsert(SharedMerchantMappingEntity("fixture Market", "Travel", 1, 1))
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, editor.apply(mappingDraft) { true })
            assertEquals("Travel", database.merchantMappingDao().getByMerchant("Fixture Market")?.category)
        }
    }

    @Test
    fun refusesAnUnknownPayeeOrAnUnreviewablyLargeBatch() = runTest {
        withLedger { facade, database ->
            val editor = facade.reviewedMerchantCategories()
            assertFailsWith<IllegalArgumentException> { editor.prepare(listOf(change("Fixture unknown"))) }
            val rows = database.transactionDao()
            rows.insertAll(List(500) { transaction() })
            val full = editor.prepare(listOf(change("Fixture Market")))
            assertEquals(500, full.items.single().pastTransactions.size)
            rows.insert(transaction())
            assertEquals(SharedReviewedMerchantCategoryResult.STALE, editor.apply(full) { true })
            assertFailsWith<IllegalArgumentException> { editor.prepare(listOf(change("Fixture Market"))) }
        }
    }

    private fun transaction(merchant: String = "Fixture Market", category: String = "Others", type: String = "EXPENSE") =
        SharedTransactionEntity(
            amountMinor = 2500, merchantName = merchant, category = category, transactionType = type,
            currency = "JOD", occurredAtEpochMillis = 100
        )

    private fun change(merchant: String, source: String? = null) =
        SharedReviewedMerchantCategoryChange(merchant, "Groceries", source)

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
