package com.pennywiseai.shared.data.local

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CategoryOrderingTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val categories = db.categoryDao()

    @AfterTest
    fun close() = db.close()

    @Test
    fun reordersOnlyCustomCategoriesAndAppendsNewCategories() = runTest {
        val builtIn = categories.insert(category("Test Built-in", system = true))
        val first = categories.appendCustom(category("Test A"))
        val second = categories.appendCustom(category("Test B"))

        assertFalse(categories.reorderCustomCategories(listOf(builtIn, second)))
        assertTrue(categories.reorderCustomCategories(listOf(second, first)))
        val third = categories.appendCustom(category("Test 0"))
        assertEquals(
            listOf(builtIn, second, first, third),
            categories.observeCategories().first().map { it.id }
        )
        assertEquals(-1L, categories.appendCustom(category("Test Built-in")))
        assertTrue(categories.getById(builtIn)?.isSystem == true)
    }

    @Test
    fun onlyCompatibleTopLevelCategoriesCanBeParents() = runTest {
        val parent = categories.appendCustom(category("Test Parent"))
        val child = categories.appendCustom(category("Test Child").copy(parentId = parent))
        val income = categories.appendCustom(category("Test Income").copy(isIncome = true))
        assertFailsWith<IllegalArgumentException> { categories.appendCustom(category("Test Grandchild").copy(parentId = child)) }
        assertFailsWith<IllegalArgumentException> { categories.appendCustom(category("Test Conflict").copy(parentId = income)) }
        checkNotNull(categories.getById(parent)).let { row ->
            assertFalse(categories.updateCustom(row.copy(parentId = child)))
            assertFalse(categories.updateCustom(row.copy(isIncome = true)))
        }
        checkNotNull(categories.getById(child)).let { assertFalse(categories.updateCustom(it.copy(parentId = child))) }
        assertEquals(1, categories.deleteNonSystem(parent))
        assertEquals(null, categories.getById(child)?.parentId)
    }

    private fun category(name: String, system: Boolean = false) = SharedCategoryEntity(
        name = name,
        colorHex = "#112233",
        isSystem = system,
        displayOrder = if (system) 1 else 999,
        createdAtEpochMillis = 1,
        updatedAtEpochMillis = 1
    )
}
