package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.review.SharedReviewedBudgetCategory
import com.pennywiseai.shared.domain.review.SharedReviewedPlanningResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class ReviewedBudgetEditsTest {
    @Test
    fun stagesCreatesUpdatesAndDeletesOnlyReviewedBudgetRows() = runTest {
        withLedger { facade, database ->
            val dao = database.budgetDao()
            val editor = facade.reviewedBudgetEdits()
            val create = editor.prepare("propose_create_budget", """
                {"name":"Fixture cap","limit":"14.250","period":"monthly","month_start_day":10,"rollover":true,
                 "categories":[{"name":"Groceries","limit":"3.125"},{"name":"Others"}]}
            """.trimIndent(), "JOD")
            assertNull(create.before)
            assertEquals("JOD", create.after?.currency)
            assertEquals(14_250L, create.after?.limitMinor)
            assertEquals(10, create.after?.monthStartDay)
            assertEquals(
                listOf(SharedReviewedBudgetCategory("Groceries", 3125), SharedReviewedBudgetCategory("Others", 0)),
                create.after?.categories
            )
            assertTrue(dao.observeAllBudgets().first().isEmpty())
            assertEquals(SharedReviewedPlanningResult.APPLIED, editor.apply(create) { true })
            assertEquals(SharedReviewedPlanningResult.STALE, editor.apply(create) { true })
            val existing = dao.observeAllBudgets().first().single()
            assertNotNull(existing.rolloverSinceEpochMillis)

            val renameArgs = """{"id":"${existing.id}","name":"Renamed cap"}"""
            val rename = editor.prepare("update_budget", renameArgs, "USD")
            assertEquals("JOD", rename.after?.currency)
            assertEquals(create.after?.categories, rename.after?.categories)
            assertEquals(false, rename.resetsRollover)
            assertEquals(SharedReviewedPlanningResult.APPLIED, editor.apply(rename) { true })
            val renamed = checkNotNull(dao.byId(existing.id))
            assertEquals(existing.createdAtEpochMillis, renamed.createdAtEpochMillis)
            assertEquals(existing.rolloverSinceEpochMillis, renamed.rolloverSinceEpochMillis)
            val unchangedDraft = editor.prepare("update_budget", renameArgs, "USD")
            assertEquals(SharedReviewedPlanningResult.UNCHANGED, editor.apply(unchangedDraft) { true })

            val fixed = editor.prepare("update_budget", """
                {"id":"${existing.id}","period":"one_time","start_date":"2026-06-10","end_date":"2026-06-18","limit":"20.125"}
            """.trimIndent(), "INR")
            assertEquals("one_time", fixed.after?.period)
            assertEquals("2026-06-10", fixed.after?.startDate)
            assertEquals("2026-06-18", fixed.after?.endDate)
            assertEquals(20_125L, fixed.after?.limitMinor)
            assertEquals(false, fixed.after?.rollover)
            assertEquals(SharedReviewedPlanningResult.APPLIED, editor.apply(fixed) { true })

            val tx = database.ledgerDao().insert(
                row = SharedTransactionEntity(
                    amountMinor = 4250, currency = "JOD", merchantName = "Fixture shop", category = "Groceries",
                    transactionType = "EXPENSE", occurredAtEpochMillis = 100
                ),
                opensAccount = false, now = 1, resolvesUnrecognizedSmsId = null, sourceSmsBody = null
            )
            val delete = editor.prepare("delete_budget", """{"id":"${existing.id}"}""", "USD")
            assertEquals("Renamed cap", delete.before?.name)
            assertNull(delete.after)
            assertEquals(2, delete.deletedCategoryCount)
            assertEquals(0, delete.deletedHistoryCount)
            assertEquals(SharedReviewedPlanningResult.APPLIED, editor.apply(delete) { true })
            assertNull(dao.byId(existing.id))
            assertTrue(dao.categoriesForBudget(existing.id).isEmpty())
            assertNotNull(database.transactionDao().getById(tx))
        }
    }

    @Test
    fun duplicateNamesAndChangedRowsOptionsOrProfilesInvalidateApproval() = runTest {
        withLedger { facade, database ->
            val dao = database.budgetDao()
            val categoryDao = database.categoryDao()
            val editor = facade.reviewedBudgetEdits()
            val create = editor.prepare("create_budget", """{"name":"Fixture cap","limit":"50"}""", "USD")
            val id = dao.upsertBudget(budget("fixture CAP"))
            assertEquals(SharedReviewedPlanningResult.STALE, editor.apply(create) { true })
            assertFailsWith<IllegalArgumentException> {
                editor.prepare("create_budget", """{"name":"Fixture CAP","limit":"40"}""", "USD")
            }
            val update = editor.prepare("update_budget", """{"id":"$id","limit":"100"}""", "USD")
            dao.updateBudget(checkNotNull(dao.byId(id)).copy(limitMinor = 60))
            assertEquals(SharedReviewedPlanningResult.STALE, editor.apply(update) { true })
            assertEquals(60L, dao.byId(id)?.limitMinor)

            val custom = categoryDao.insert(SharedCategoryEntity(
                name = "Fixture category", colorHex = "#223344", createdAtEpochMillis = 1, updatedAtEpochMillis = 1
            ))
            val options = editor.prepare("update_budget", """{"id":"$id","categories":[{"name":"Fixture category"}]}""", "USD")
            categoryDao.update(checkNotNull(categoryDao.getById(custom)).copy(isIncome = true))
            assertEquals(SharedReviewedPlanningResult.STALE, editor.apply(options) { true })
            assertTrue(dao.categoriesForBudget(id).isEmpty())

            val delete = editor.prepare("delete_budget", """{"id":"$id"}""", "USD")
            PennyWiseSharedFacade.selectProfile("personal")
            PennyWiseSharedFacade.selectProfile(facade.profileId)
            assertEquals(SharedReviewedPlanningResult.STALE, editor.apply(delete) { true })
            assertNotNull(dao.byId(id))
        }
    }

    @Test
    fun revocationDuringWriteRollsBackBothBudgetAndCategoryRows() = runTest {
        withLedger { facade, database ->
            val editor = facade.reviewedBudgetEdits()
            val create = editor.prepare(
                "create_budget", """{"name":"Fixture cap","limit":"50","categories":[{"name":"Groceries"}]}""", "USD"
            )
            var checks = 0
            assertEquals(SharedReviewedPlanningResult.STALE, editor.apply(create) { ++checks <= 3 })
            assertEquals(4, checks)
            assertTrue(database.budgetDao().observeAllBudgets().first().isEmpty())
            assertEquals(SharedReviewedPlanningResult.APPLIED, editor.apply(create) { true })
            val row = database.budgetDao().observeAllBudgets().first().single()
            assertEquals(listOf("Groceries"), database.budgetDao().categoriesForBudget(row.id).map { it.categoryName })
            val dao = database.budgetDao()
            dao.updateBudget(row.copy(rolloverSinceEpochMillis = 1))
            val clear = editor.prepare("update_budget", """{"id":"${row.id}","categories":[]}""", "USD")
            assertTrue(clear.resetsRollover)
            assertTrue(clear.after?.categories.orEmpty().isEmpty())
            assertEquals(SharedReviewedPlanningResult.APPLIED, editor.apply(clear) { true })
            assertTrue(dao.categoriesForBudget(row.id).isEmpty())
            assertTrue(checkNotNull(dao.byId(row.id)?.rolloverSinceEpochMillis) > 1)
        }
    }

    private fun budget(name: String) = SharedBudgetEntity(
        name = name, limitMinor = 50, periodType = "weekly", startEpochMillis = 0, endEpochMillis = 10,
        groupType = "LIMIT", currency = "USD", createdAtEpochMillis = 1, updatedAtEpochMillis = 1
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
