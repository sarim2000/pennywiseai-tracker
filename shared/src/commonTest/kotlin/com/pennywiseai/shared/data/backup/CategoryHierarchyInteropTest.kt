package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.domain.categories.CategoryHierarchy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CategoryHierarchyInteropTest {
    @Test
    fun androidPortableBackupRemapsParentIdEvenWhenChildComesFirst() {
        val categories = listOf(
            SharedBackupCategory("Test Cafe", "#123456", false, false, 1001, "Test Food"),
            SharedBackupCategory("Test Food", "#123456", false, true, 999)
        )
        val archive = SharedBackupExport(SharedBackupSnapshot(categories, emptyList(), emptyList(), emptyList()), emptyList())
        val encoded = SharedAndroidBackupWriter.encode(archive, "6432d97b-0743-4890-91b4-4949664685f6", "UTC", 1_780_272_000_000)
        val json = assertNotNull(encoded.json)
        val database = Json.parseToJsonElement(json).jsonObject["database"] as JsonObject
        val rows = (database["categories"] as JsonArray).map { it.jsonObject }
        assertEquals(rows[1].getValue("id").jsonPrimitive.long, rows[0].getValue("parentId").jsonPrimitive.long)

        val decoded = assertNotNull(SharedAndroidBackupReader.parse(json, "UTC").snapshot)
        assertEquals(categories, decoded.categories)
    }

    @Test
    fun explicitChildBudgetLineWinsWhileParentFilterStillIncludesIt() {
        val parents = mapOf("Cafe" to "Food", "Groceries" to "Food")
        assertTrue(CategoryHierarchy.includes("Cafe", "Food", parents))
        assertEquals("Food", CategoryHierarchy.budgetLine("Cafe", setOf("Food"), parents))
        assertEquals("Cafe", CategoryHierarchy.budgetLine("Cafe", setOf("Food", "Cafe"), parents))
        assertEquals(null, CategoryHierarchy.budgetLine("Groceries", setOf("Cafe"), parents))
    }
}
