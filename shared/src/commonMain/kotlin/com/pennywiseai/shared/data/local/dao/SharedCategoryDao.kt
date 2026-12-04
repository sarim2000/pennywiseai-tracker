package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.domain.categories.RelayCategoryAuthorizationExpired
import com.pennywiseai.shared.domain.categories.SharedRelayCategoryWriteResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedCategoryDao {
    @Query("SELECT * FROM shared_categories ORDER BY display_order ASC, name ASC")
    fun observeCategories(): Flow<List<SharedCategoryEntity>>

    @Query("SELECT * FROM shared_categories ORDER BY display_order ASC, name ASC")
    suspend fun listCategories(): List<SharedCategoryEntity>

    @Query("SELECT * FROM shared_categories WHERE is_income = :isIncome ORDER BY display_order ASC, name ASC")
    fun observeCategoriesByIncomeType(isIncome: Boolean): Flow<List<SharedCategoryEntity>>

    @Query("SELECT * FROM shared_categories WHERE id = :id")
    suspend fun getById(id: Long): SharedCategoryEntity?

    @Query("SELECT COUNT(*) FROM shared_categories")
    suspend fun countCategories(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(categories: List<SharedCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(category: SharedCategoryEntity): Long

    @Query("SELECT COALESCE(MAX(display_order), 998) FROM shared_categories WHERE is_system = 0")
    suspend fun lastCustomOrder(): Int

    @Transaction
    suspend fun appendCustom(category: SharedCategoryEntity): Long {
        require(!category.isSystem)
        require(validParent(category))
        val nextOrder = (lastCustomOrder().toLong() + 1).coerceIn(999, Int.MAX_VALUE.toLong()).toInt()
        return insert(category.copy(displayOrder = nextOrder))
    }

    @Transaction
    suspend fun commitRelayCreation(
        category: SharedCategoryEntity,
        expected: SharedCategoryEntity?,
        isAuthorized: () -> Boolean
    ): SharedRelayCategoryWriteResult {
        currentCoroutineContext().ensureActive()
        if (!isAuthorized()) return SharedRelayCategoryWriteResult.STALE
        val matches = listCategories().filter { it.name.equals(category.name, ignoreCase = true) }
        if (matches.size > 1 || matches.singleOrNull() != expected) {
            return SharedRelayCategoryWriteResult.STALE
        }
        if (expected != null) {
            return if (expected.isIncome == category.isIncome && isAuthorized()) {
                SharedRelayCategoryWriteResult.UNCHANGED
            } else {
                SharedRelayCategoryWriteResult.STALE
            }
        }
        currentCoroutineContext().ensureActive()
        if (!isAuthorized()) return SharedRelayCategoryWriteResult.STALE
        if (appendCustom(category) <= 0) return SharedRelayCategoryWriteResult.STALE
        currentCoroutineContext().ensureActive()
        if (!isAuthorized()) throw RelayCategoryAuthorizationExpired()
        return SharedRelayCategoryWriteResult.CREATED
    }

    @Query("SELECT EXISTS(SELECT 1 FROM shared_categories WHERE parent_id = :id)")
    suspend fun hasChildren(id: Long): Boolean

    @Transaction
    suspend fun updateCustom(category: SharedCategoryEntity): Boolean {
        val existing = getById(category.id) ?: return false
        if (existing.isSystem || !validParent(category)) return false
        if ((category.parentId != null || existing.isIncome != category.isIncome) && hasChildren(category.id)) return false
        update(category)
        return true
    }

    private suspend fun validParent(category: SharedCategoryEntity): Boolean {
        val id = category.parentId ?: return true
        val parent = getById(id) ?: return false
        return id != category.id && parent.parentId == null && parent.isIncome == category.isIncome
    }

    @Query("SELECT id FROM shared_categories WHERE is_system = 0")
    suspend fun customCategoryIds(): List<Long>

    @Query("UPDATE shared_categories SET display_order = :position WHERE id = :id AND is_system = 0")
    suspend fun updateCustomOrder(id: Long, position: Int)

    @Transaction
    suspend fun reorderCustomCategories(ids: List<Long>): Boolean {
        // A restore or another editor may have changed the categories since this list loaded.
        val current = customCategoryIds()
        if (ids.size != current.size || ids.toSet() != current.toSet()) return false
        ids.forEachIndexed { index, id -> updateCustomOrder(id, 999 + index) }
        return true
    }

    @Update
    suspend fun update(category: SharedCategoryEntity)

    @Query("DELETE FROM shared_categories WHERE id = :id AND is_system = 0")
    suspend fun deleteNonSystem(id: Long): Int
}
