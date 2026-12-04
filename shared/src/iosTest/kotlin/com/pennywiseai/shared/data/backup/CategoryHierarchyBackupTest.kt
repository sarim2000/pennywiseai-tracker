package com.pennywiseai.shared.data.backup

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.data.local.SharedDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CategoryHierarchyBackupTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val backup = db.backupDao()

    @AfterTest
    fun close() = db.close()

    @Test
    fun restoresChildrenBeforeParentByNameAndOlderCategoriesFlat() = runTest {
        val child = category("Test Child", "Test Parent")
        val parent = category("Test Parent")
        backup.replace(snapshot(child, parent).toTables(10))
        assertEquals("Test Parent", backup.read().toSnapshot().categories.single { it.name == child.name }.parentName)

        backup.replace(snapshot(child.copy(parentName = null), parent).toTables(20))
        assertEquals(null, backup.read().toSnapshot().categories.single { it.name == child.name }.parentName)
    }

    @Test
    fun mergeKeepsLocalConflictAndLinksNewChildren() = runTest {
        val child = category("Test Child", "Test Local Parent")
        backup.replace(snapshot(child, category("Test Local Parent")).toTables(10))

        val incoming = snapshot(
            child.copy(parentName = "Test Incoming Parent"),
            category("Test New Child", "Test Incoming Parent"),
            category("Test Incoming Parent")
        )
        backup.mergeAndroid(incoming.toTables(20))
        val categories = backup.read().toSnapshot().categories.associateBy { it.name }
        assertEquals("Test Local Parent", categories.getValue("Test Child").parentName)
        assertEquals("Test Incoming Parent", categories.getValue("Test New Child").parentName)
    }

    @Test
    fun invalidHierarchyCannotBecomeRestoreTables() {
        assertFailsWith<IllegalArgumentException> {
            snapshot(category("One", "Two"), category("Two", "One")).toTables(10)
        }
        assertFailsWith<IllegalArgumentException> {
            snapshot(category("Child", "Income"), category("Income").copy(isIncome = true)).toTables(10)
        }
    }

    private fun snapshot(vararg categories: SharedBackupCategory): SharedBackupSnapshot = SharedBackupSnapshot(
        categories = categories.toList(),
        accounts = emptyList(),
        budgets = emptyList(),
        transactions = emptyList()
    )

    private fun category(name: String, parentName: String? = null) = SharedBackupCategory(
        name = name,
        colorHex = "#123456",
        isIncome = false,
        isSystem = false,
        displayOrder = 999,
        parentName = parentName
    )
}
