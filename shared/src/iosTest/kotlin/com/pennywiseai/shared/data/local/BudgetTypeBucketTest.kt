package com.pennywiseai.shared.data.local

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.SharedBudgetCategoryBreakdown
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.money.BudgetCycles
import com.pennywiseai.shared.domain.money.SpendingPeriod
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class BudgetTypeBucketTest {
    @Test
    fun paceCurrentHistoryAndRolloverUseTheSameTypedLedgerAmounts() = runTest {
        val previousProfile = PennyWiseSharedFacade.shared.profileId
        val profile = NSUUID.UUID().UUIDString.lowercase()
        val path = documentsDatabasePath("pennywise_profile_$profile.db")
        try {
            val facade = PennyWiseSharedFacade.facadeForProfile(profile)
            PennyWiseSharedFacade.selectProfile(profile)
            facade.prepareProfile()
            val db = SharedDataGraph.forProfile(profile).database
            val now = currentTimeMillis()
            val limits = listOf(
                SharedBudgetCategoryBreakdown("Investments", 300, 0),
                SharedBudgetCategoryBreakdown("Investments", 700, 0, "INVESTMENT")
            )
            val id = facade.createBudget(
                "Fixture budget", 1000, "monthly", now, now + 1, currency = "JOD",
                categoryLimits = limits, repeatAnchor = 1, rolloverEnabled = true
            )
            assertTrue(id > 0)
            val zone = TimeZone.currentSystemDefault()
            val saved = checkNotNull(db.budgetDao().byId(id))
            val current = BudgetCycles.resolve(saved, now, zone)
            val previous = BudgetCycles.resolve(saved, current.startEpochMillis - 1, zone)
            db.budgetDao().updateBudget(saved.copy(rolloverSinceEpochMillis = previous.startEpochMillis))
            db.transactionDao().insertAll(listOf(
                row("EXPENSE", 100, previous.startEpochMillis),
                row("INVESTMENT", 300, previous.startEpochMillis),
                row("EXPENSE", 120, current.startEpochMillis),
                row("INCOME", 20, current.startEpochMillis).copy(isRefund = true),
                row("INVESTMENT", 200, current.startEpochMillis).copy(category = "Other"),
                row("INVESTMENT", 800, current.startEpochMillis).copy(currency = "USD"),
                row("INVESTMENT", 400, current.startEpochMillis).copy(excludedFromAnalytics = true),
                row("INVESTMENT", 900, current.endEpochMillis)
            ))

            val detail = assertNotNull(facade.getBudgetDetail(id))
            assertEquals(300L, detail.spentMinor)
            assertEquals(100L, detail.categoryBreakdowns.single { it.matchType == null }.spentMinor)
            assertEquals(200L, detail.categoryBreakdowns.single { it.matchType == "INVESTMENT" }.spentMinor)
            assertEquals(600L, detail.rolloverMinor)
            assertEquals(1600L, detail.limitMinor)
            assertEquals(400L, facade.getBudgetHistory(id).first().spentMinor)
            assertEquals(400L, facade.getBudgetSpending(id, previous))
            assertEquals(300L, facade.getBudgetSpending(id, current))
            assertNull(facade.getBudgetSpending(id, SpendingPeriod(now, now)))
            assertNull(facade.getBudgetSpending(Long.MAX_VALUE, current))
            assertTrue(db.budgetDao().activeAllExpenseLimits().isEmpty())

            assertFalse(
                facade.updateBudget(
                    id, "Fixture budget", 1000, "monthly", now, now + 1, currency = "JOD",
                    categoryLimits = limits + SharedBudgetCategoryBreakdown("Another label", 100, 0, "INVESTMENT"),
                    repeatAnchor = 1
                )
            )
            assertEquals(2, db.budgetDao().categoriesForBudget(id).size)
        } finally {
            PennyWiseSharedFacade.selectProfile(previousProfile)
            SharedDataGraph.forProfile(profile).database.close()
            removeDatabase(path)
        }
    }

    @Test
    fun registeredRoomUpgradePreservesAnExistingLiteralInvestmentsLine() = runTest {
        val profile = NSUUID.UUID().UUIDString.lowercase()
        val path = documentsDatabasePath("pennywise_profile_$profile.db")
        val factory = SharedDatabaseFactory()
        try {
            val fixture = factory.createDatabase(profile)
            val id = try {
                fixture.budgetDao().upsertBudget(
                    SharedBudgetEntity(
                        name = "Fixture budget", limitMinor = 1000, periodType = "custom", startEpochMillis = 10,
                        endEpochMillis = 20, groupType = "LIMIT", currency = "JOD", createdAtEpochMillis = 1, updatedAtEpochMillis = 1
                    )
                ).also {
                    fixture.budgetDao().insertBudgetCategories(
                        listOf(SharedBudgetCategoryEntity(id = 14, budgetId = it, categoryName = "Investments", budgetAmountMinor = 300))
                    )
                }
            } finally {
                fixture.close()
            }
            // Reconstruct the v20 line schema within an otherwise intact Room fixture.
            val raw = BundledSQLiteDriver().open(path)
            try {
                raw.execSQL("BEGIN IMMEDIATE")
                raw.execSQL(
                    "CREATE TABLE v20_budget_categories (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, budget_id INTEGER NOT NULL, " +
                        "category_name TEXT NOT NULL, budget_amount_minor INTEGER NOT NULL, " +
                        "FOREIGN KEY(budget_id) REFERENCES shared_budgets(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                raw.execSQL("INSERT INTO v20_budget_categories SELECT id, budget_id, category_name, budget_amount_minor FROM shared_budget_categories")
                raw.execSQL("DROP TABLE shared_budget_categories")
                raw.execSQL("ALTER TABLE v20_budget_categories RENAME TO shared_budget_categories")
                raw.execSQL(
                    "CREATE UNIQUE INDEX index_shared_budget_categories_budget_id_category_name " +
                        "ON shared_budget_categories (budget_id, category_name)"
                )
                // This fixture starts on the latest schema. Undo the newer rules column as well.
                raw.execSQL("ALTER TABLE shared_transactions DROP COLUMN rule_local_timestamp")
                raw.execSQL("PRAGMA user_version = 20")
                raw.execSQL("COMMIT")
            } finally {
                raw.close()
            }

            val migrated = factory.createDatabase(profile)
            try {
                val dao = migrated.budgetDao()
                val old = dao.categoriesForBudget(id).single()
                assertEquals(14L, old.id)
                assertEquals("Investments", old.categoryName)
                assertEquals(300L, old.budgetAmountMinor)
                assertEquals("", old.matchType)
                dao.insertBudgetCategories(
                    listOf(old.copy(id = 0, matchType = "INVESTMENT", budgetAmountMinor = 700))
                )
                assertEquals(setOf("", "INVESTMENT"), dao.categoriesForBudget(id).map { it.matchType }.toSet())
                dao.deleteBudget(id)
                assertTrue(dao.categoriesForBudget(id).isEmpty())
            } finally {
                migrated.close()
            }
        } finally {
            removeDatabase(path)
        }
    }

    private fun row(type: String, amount: Long, timestamp: Long) = SharedTransactionEntity(
        amountMinor = amount, merchantName = "Fixture shop", category = "Investments",
        transactionType = type, occurredAtEpochMillis = timestamp, currency = "JOD"
    )

    private fun removeDatabase(path: String) {
        for (suffix in listOf("", "-shm", "-wal")) {
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }
}
