package com.pennywiseai.tracker.data.repository

import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinCategorySyncTest {

    private val seeds = DefaultCategoryData.ALL

    private fun builtin(name: String, order: Int, isIncome: Boolean = false, rename: String? = null, id: Long = order.toLong()) =
        CategoryEntity(
            id = id,
            name = rename ?: name,
            color = "#000000",
            isSystem = true,
            systemName = name,
            isIncome = isIncome,
            displayOrder = order
        )

    /** The built-ins every install had before Rent, Subscriptions, Gifts, Charity and Freelance. */
    private val before = listOf(
        "Food & Dining", "Groceries", "Transportation", "Shopping", "Bills & Utilities", "Entertainment",
        "Healthcare", "Investments", "Banking", "Personal Care", "Education", "Mobile", "Fitness",
        "Insurance", "Travel", "Salary", "Income", "Others"
    )

    private fun oldInstall() = before.mapIndexed { i, name -> builtin(name, i + 1, isIncome = name == "Salary" || name == "Income") }

    @Test
    fun `a fresh install already has every built-in`() {
        val fresh = seeds.mapIndexed { i, s -> builtin(s.name, i + 1, s.isIncome) }
        val sync = builtinSync(fresh)
        assertTrue(sync.added.isEmpty())
        assertTrue(sync.reordered.isEmpty())
    }

    @Test
    fun `an older install gets the new built-ins, in the seed order`() {
        val sync = builtinSync(oldInstall())

        assertEquals(listOf("Rent", "Subscriptions", "Gifts", "Charity", "Freelance"), sync.added.map { it.name })
        sync.added.forEach {
            assertTrue(it.isSystem)
            assertEquals(it.name, it.systemName)
            assertEquals(seeds.indexOfFirst { s -> s.name == it.name } + 1, it.displayOrder)
        }
        assertTrue(sync.added.single { it.name == "Freelance" }.isIncome)

        // Every built-in now sits where a fresh install puts it, so Others stays last.
        val orders = (oldInstall().associateBy { it.id } + sync.reordered.associateBy { it.id }).values
            .associate { it.name to it.displayOrder } + sync.added.associate { it.name to it.displayOrder }
        assertEquals(seeds.map { it.name }, orders.entries.sortedBy { it.value }.map { it.key })
    }

    @Test
    fun `a name the user already uses is left to them`() {
        val own = CategoryEntity(id = 100, name = "Charity", color = "#123456", displayOrder = 999)
        val sync = builtinSync(oldInstall() + own)

        assertTrue(sync.added.none { it.name == "Charity" })
        assertTrue(sync.reordered.none { it.id == own.id })
    }

    @Test
    fun `a name the user wrote in another case is left to them too`() {
        val own = CategoryEntity(id = 100, name = "rent", color = "#123456", displayOrder = 999)
        assertTrue(builtinSync(oldInstall() + own).added.none { it.name == "Rent" })
    }

    @Test
    fun `a renamed built-in is not added again`() {
        val rows = oldInstall() + builtin("Rent", 30, rename = "Housing", id = 30)
        assertTrue(builtinSync(rows).added.none { it.name == "Rent" })
    }

    @Test
    fun `nothing moves while nothing is missing`() {
        // Same rows as a fresh install, in an order of their own.
        val shuffled = seeds.mapIndexed { i, s -> builtin(s.name, seeds.size - i, s.isIncome) }
        assertTrue(builtinSync(shuffled).reordered.isEmpty())
    }
}
