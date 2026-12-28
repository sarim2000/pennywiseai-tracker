package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.core.dates.LocalDate
import com.pennywiseai.core.dates.currentDate
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.tracker.data.database.entity.BudgetCategoryEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import kotlinx.coroutines.flow.Flow

@Dao
interface BudgetDao {

    @Query("SELECT * FROM budgets WHERE is_active = 1 ORDER BY display_order ASC")
    fun getActiveBudgets(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets ORDER BY created_at DESC")
    fun getAllBudgets(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budget_categories ORDER BY budget_id")
    fun getAllBudgetCategories(): Flow<List<BudgetCategoryEntity>>

    @Query("SELECT * FROM budgets WHERE id = :budgetId")
    suspend fun getBudgetById(budgetId: Long): BudgetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudget(budget: BudgetEntity): Long

    @Update
    suspend fun updateBudget(budget: BudgetEntity)

    @Update
    suspend fun updateBudgets(budgets: List<BudgetEntity>)

    @Update
    suspend fun updateBudgetCategories(categories: List<BudgetCategoryEntity>)

    @Transaction
    suspend fun updateBudgetsAndCategories(budgets: List<BudgetEntity>, categories: List<BudgetCategoryEntity>) {
        updateBudgets(budgets)
        updateBudgetCategories(categories)
    }

    @Delete
    suspend fun deleteBudget(budget: BudgetEntity)

    @Query("DELETE FROM budgets WHERE id = :budgetId")
    suspend fun deleteBudgetById(budgetId: Long)

    // Budget Categories
    @Query("SELECT * FROM budget_categories WHERE budget_id = :budgetId")
    fun getCategoriesForBudget(budgetId: Long): Flow<List<BudgetCategoryEntity>>

    @Query("SELECT * FROM budget_categories WHERE budget_id = :budgetId")
    suspend fun getCategoriesForBudgetList(budgetId: Long): List<BudgetCategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudgetCategory(category: BudgetCategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudgetCategories(categories: List<BudgetCategoryEntity>)

    @Query("DELETE FROM budget_categories WHERE budget_id = :budgetId")
    suspend fun deleteCategoriesForBudget(budgetId: Long)

    @Query("DELETE FROM budgets")
    suspend fun deleteAllBudgets()

    // Budget Groups queries
    @Transaction
    @Query("SELECT * FROM budgets WHERE is_active = 1 ORDER BY display_order ASC, created_at DESC")
    fun getActiveBudgetsWithCategories(): Flow<List<BudgetWithCategories>>

    @Query("""
        SELECT DISTINCT bc.category_name FROM budget_categories bc
        INNER JOIN budgets b ON bc.budget_id = b.id
        WHERE b.is_active = 1
    """)
    fun getAllAssignedCategoryNames(): Flow<List<String>>

    @Query("UPDATE budget_categories SET budget_amount = :amount WHERE budget_id = :budgetId AND category_name = :categoryName")
    suspend fun updateCategoryBudgetAmount(budgetId: Long, categoryName: String, amount: Decimal)

    @Query("DELETE FROM budget_categories WHERE budget_id = :budgetId AND category_name = :categoryName")
    suspend fun deleteCategoryFromBudget(budgetId: Long, categoryName: String)

    @Query("UPDATE budgets SET limit_amount = :amount, updated_at = datetime('now') WHERE id = :budgetId")
    suspend fun updateBudgetLimitAmount(budgetId: Long, amount: Decimal)

    /** Only the rollover start, so a row read earlier can't undo another save's other columns. */
    @Query("UPDATE budgets SET rollover_since = :since WHERE id = :budgetId")
    suspend fun updateRolloverSince(budgetId: Long, since: LocalDate?)

    @Query("UPDATE budgets SET rollover_since = :since WHERE rollover_enabled = 1 AND scope_profile_id IN (:profileIds)")
    suspend fun restartProfileRollover(profileIds: Set<Long>, since: LocalDate)

    @Query("SELECT * FROM budgets WHERE scope_accounts IS NOT NULL")
    suspend fun getAccountLimitedBudgets(): List<BudgetEntity>

    /**
     * Budgets limited to account [old] count [new] instead: it was renamed, merged or deleted.
     * Leaves `updated_at` and rollover alone while the spending counted stays the same. When it's
     * merged into [mergedInto], a budget that counted only one of the two gains the other's past
     * spending, so its rollover restarts today.
     */
    @Transaction
    suspend fun replaceScopeAccount(old: String, new: Set<String>, mergedInto: String?) {
        getAccountLimitedBudgets().forEach { budget ->
            val keys = budget.scopeAccounts.orEmpty()
            val restart = mergedInto != null && budget.rolloverEnabled && (old in keys) != (mergedInto in keys)
            if (old !in keys && !restart) return@forEach
            updateBudget(
                budget.copy(
                    scopeAccounts = if (old in keys) keys - old + new else keys,
                    rolloverSince = if (restart) currentDate() else budget.rolloverSince
                )
            )
        }
    }

    @Query("SELECT COUNT(*) FROM budgets WHERE is_active = 1")
    suspend fun getActiveGroupCount(): Int

    @Query("SELECT COALESCE(MAX(display_order), -1) FROM budgets WHERE is_active = 1")
    suspend fun getMaxDisplayOrder(): Int
}
