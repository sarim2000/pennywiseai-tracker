package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedBudgetDao {
    @Query("SELECT * FROM shared_budgets ORDER BY updated_at_epoch_millis DESC")
    fun observeAllBudgets(): Flow<List<SharedBudgetEntity>>

    @Query("SELECT * FROM shared_budgets WHERE id = :id")
    suspend fun byId(id: Long): SharedBudgetEntity?

    @Query("SELECT name FROM shared_budgets WHERE is_active = 1 AND id <> :excludedId")
    suspend fun activeBudgetNamesExcept(excludedId: Long): List<String>

    @Query("""
        SELECT b.* FROM shared_budgets b
        WHERE b.is_active = 1 AND b.group_type = 'LIMIT'
        AND NOT EXISTS (SELECT 1 FROM shared_budget_categories c WHERE c.budget_id = b.id)
    """)
    suspend fun activeAllExpenseLimits(): List<SharedBudgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBudget(budget: SharedBudgetEntity): Long

    @Update
    suspend fun updateBudget(budget: SharedBudgetEntity)

    @Query("DELETE FROM shared_budgets WHERE id = :id")
    suspend fun deleteBudget(id: Long)

    @Query("SELECT * FROM shared_budget_categories WHERE budget_id = :budgetId")
    fun observeCategoriesForBudget(budgetId: Long): Flow<List<SharedBudgetCategoryEntity>>

    @Query("SELECT * FROM shared_budget_categories WHERE budget_id = :budgetId")
    suspend fun categoriesForBudget(budgetId: Long): List<SharedBudgetCategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudgetCategories(categories: List<SharedBudgetCategoryEntity>)

    @Query("DELETE FROM shared_budget_categories WHERE budget_id = :budgetId")
    suspend fun deleteBudgetCategories(budgetId: Long)
}
