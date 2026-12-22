package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.dao.BudgetDao
import com.pennywiseai.tracker.data.database.dao.CategoryDao
import com.pennywiseai.tracker.data.database.entity.BudgetCategoryEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.preferences.BudgetPreferences
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal

/** Smart Defaults are sized by the INR rate for the user's currency, and only ever created once. */
class SmartDefaultsCurrencyTest {

    private val budgets = mutableListOf<BudgetEntity>()
    private val buckets = mutableListOf<BudgetCategoryEntity>()

    private val dao = mockk<BudgetDao>(relaxed = true) {
        coEvery { getActiveGroupCount() } answers { budgets.size }
        coEvery { insertBudget(any()) } answers { budgets += firstArg<BudgetEntity>(); budgets.size.toLong() }
        coEvery { insertBudgetCategories(any()) } answers { buckets += firstArg<List<BudgetCategoryEntity>>() }
    }
    private val categories = mockk<CategoryDao> { coEvery { getAllCategoriesList() } returns emptyList() }
    private val prefs = mockk<BudgetPreferences> { coEvery { getBudgetCycleStartDay() } returns 1 }
    private val repository = BudgetGroupRepository(dao, mockk(), prefs, categories, mockk(), mockk(), mockk(), mockk())

    @Test
    fun `a yen user gets yen-sized defaults, once`() = runBlocking {
        repeat(2) { repository.createSmartDefaults("JPY", BigDecimal("1.8"), "Spending", "Fixed", "Investments") }

        assertEquals(3, budgets.size)
        // ₹5,000 food is ¥9,000, not the ¥60 the old flat 0.012 gave every currency.
        assertEquals(BigDecimal("9000"), buckets.first { it.categoryName == "Food & Dining" }.budgetAmount)
        assertEquals(BigDecimal("27000"), budgets.last().limitAmount)
    }
}
