package com.pennywiseai.tracker.data.repository

import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.entity.BuiltinCategoryNames
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.data.database.entity.hierarchical
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.domain.repository.RuleRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CategoryRepository @Inject constructor(
    private val categoryDao: CategoryDao,
    private val database: PennyWiseDatabase,
    private val ruleRepository: RuleRepository
) {
    fun getAllCategories(): Flow<List<CategoryEntity>> {
        return categoryDao.getAllCategories().map { it.hierarchical() }
    }

    fun getExpenseCategories(): Flow<List<CategoryEntity>> {
        return categoryDao.getExpenseCategories().map { it.hierarchical() }
    }

    // Visible-only variants for pickers — hidden categories are excluded (#736).
    fun getVisibleCategories(): Flow<List<CategoryEntity>> {
        return categoryDao.getVisibleCategories().map { it.hierarchical() }
    }

    fun getVisibleExpenseCategories(): Flow<List<CategoryEntity>> {
        return categoryDao.getVisibleExpenseCategories().map { it.hierarchical() }
    }

    fun getVisibleIncomeCategories(): Flow<List<CategoryEntity>> {
        return categoryDao.getVisibleIncomeCategories().map { it.hierarchical() }
    }

    /**
     * Flips a category's hidden flag and returns the row as it now stands.
     * See [CategoryDao.toggleCategoryHidden] for why this isn't a read,
     * flip and write from the caller.
     */
    suspend fun toggleCategoryHidden(categoryId: Long): CategoryEntity? =
        categoryDao.toggleCategoryHiddenCascading(categoryId)

    suspend fun getCategoryByName(categoryName: String): CategoryEntity? {
        return categoryDao.getCategoryByName(categoryName)
    }

    suspend fun createCategory(
        name: String,
        color: String,
        isIncome: Boolean = false,
        icon: String? = null,
        parentId: Long? = null
    ): Long {
        val category = CategoryEntity(
            name = name,
            color = color,
            icon = icon,
            parentId = parentId,
            isSystem = false,
            isIncome = isIncome,
            displayOrder = 999
        )
        return categoryDao.insertCategory(category)
    }

    /**
     * Saves an edited category. When its name changed, every transaction,
     * split, budget, merchant mapping, recurring entry, subscription and rule
     * that stored [previousName] moves to the new name in the same transaction,
     * so nothing is left pointing at a name that no longer exists.
     */
    suspend fun updateCategory(category: CategoryEntity, previousName: String = category.name) {
        // The built-in name mirror switches inside the transaction, before commit, so
        // nothing classified after this rename can still get the old name (#823); a
        // row saved under the new name before commit waits on the write lock and
        // finds it once the rename lands. If the rename fails, the mirror is rebuilt
        // from what is actually committed — not from a snapshot, which an overlapping
        // save that did commit would make stale.
        try {
            database.withTransaction {
                categoryDao.updateCategory(category.copy(updatedAt = LocalDateTime.now()))
                if (previousName != category.name) {
                    categoryDao.renameReferences(previousName, category.name)
                    ruleRepository.renameCategory(previousName, category.name)
                    BuiltinCategoryNames.update(categoryDao.getAllCategoriesList())
                }
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) { BuiltinCategoryNames.update(categoryDao.getAllCategoriesList()) }
            throw e
        }
    }

    suspend fun deleteCategory(categoryId: Long): Boolean {
        // Only delete non-system categories
        val category = categoryDao.getCategoryById(categoryId)
        if (category != null && !category.isSystem) {
            categoryDao.detachChildren(categoryId)
            categoryDao.deleteCategory(categoryId)
            return true
        }
        return false
    }

    suspend fun categoryExists(categoryName: String): Boolean {
        return categoryDao.categoryExists(categoryName)
    }

    /**
     * Makes [name] a category a transaction of this type can be filed under, from a
     * picker's "Add category": creates it, or brings back a hidden one of that name
     * (with its sub-categories / parent, like Settings, #374). Refuses a name taken
     * by the other type, which the picker would filter out, or by a category under
     * another parent, which would drop the parent the user picked.
     */
    suspend fun addForPick(name: String, color: String, isIncome: Boolean, icon: String?, parentId: Long?): AddForPick =
        // One transaction: the startup built-in sync can't add this name (as the other
        // type) between the check and the insert, which the unique name would then ignore.
        database.withTransaction {
            val existing = categoryDao.getCategoryByName(name)
            when {
                existing == null -> createCategory(name, color, isIncome, icon, parentId)
                existing.isIncome != isIncome -> return@withTransaction AddForPick.OtherType(existing.isIncome)
                parentId != null && existing.parentId != parentId -> return@withTransaction AddForPick.OtherParent
                // Shown, not toggled: a second tap on Save must not hide it again.
                existing.isHidden -> {
                    categoryDao.setCategoryHidden(existing.id, false)
                    categoryDao.setChildrenHidden(existing.id, false)
                    existing.parentId?.let { categoryDao.setCategoryHidden(it, false) }
                }
            }
            AddForPick.Ready
        }

    /**
     * Adds the built-ins this install was seeded without (Charity, Rent, …) and
     * moves every built-in into the seed order, so they sit with their kind and
     * Others stays last. A built-in can't be deleted, so one missing was never
     * added. Runs at each start; a no-op once nothing is missing.
     */
    suspend fun addMissingBuiltins() {
        database.withTransaction {
            val sync = builtinSync(categoryDao.getAllCategoriesList())
            if (sync.added.isEmpty()) return@withTransaction
            categoryDao.insertCategories(sync.added)
            sync.reordered.forEach { categoryDao.updateCategory(it) }
        }
    }
}

/** What a picker's "Add category" came to ([CategoryRepository.addForPick]). */
sealed interface AddForPick {
    /** The name is now a visible category of the transaction's type. */
    data object Ready : AddForPick
    /** Taken by a category of the other type; [isIncome] is that one's. */
    data class OtherType(val isIncome: Boolean) : AddForPick
    /** Taken by a category under another parent. */
    data object OtherParent : AddForPick
}

/** Built-ins to insert, and existing built-in rows with their new display order. */
internal data class BuiltinSync(val added: List<CategoryEntity>, val reordered: List<CategoryEntity>)

/**
 * The seeds [existing] lacks — neither a built-in by that key (maybe renamed) nor
 * a category of that name in any case ("rent"), which stays the user's — and, when any are added,
 * the system rows whose order differs from the seed order. User categories keep
 * theirs (999, after the built-ins).
 */
internal fun builtinSync(existing: List<CategoryEntity>): BuiltinSync {
    val keys = existing.mapNotNullTo(HashSet()) { it.builtinKey }
    val names = existing.mapTo(HashSet()) { it.name.lowercase() }
    val order = DefaultCategoryData.ALL.withIndex().associate { (i, seed) -> seed.name to i + 1 }
    val added = DefaultCategoryData.ALL
        .filter { it.name !in keys && it.name.lowercase() !in names }
        .map {
            CategoryEntity(
                name = it.name,
                color = it.colorHex,
                isSystem = true,
                systemName = it.name,
                isIncome = it.isIncome,
                displayOrder = order.getValue(it.name)
            )
        }
    if (added.isEmpty()) return BuiltinSync(emptyList(), emptyList())
    val reordered = existing.mapNotNull { row ->
        val wanted = row.builtinKey?.takeIf { row.isSystem }?.let(order::get)
        if (wanted == null || wanted == row.displayOrder) null else row.copy(displayOrder = wanted)
    }
    return BuiltinSync(added, reordered)
}
