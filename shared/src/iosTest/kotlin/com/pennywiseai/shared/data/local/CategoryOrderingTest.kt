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

    private fun category(name: String, system: Boolean = false) = SharedCategoryEntity(
        name = name,
        colorHex = "#112233",
        isSystem = system,
        displayOrder = if (system) 1 else 999,
        createdAtEpochMillis = 1,
        updatedAtEpochMillis = 1
    )
}
