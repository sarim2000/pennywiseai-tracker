package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.dao.CategoryDao
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class BeancountCategoryResolverTest {

    private val categoryDao = mockk<CategoryDao>(relaxed = true)
    private val resolver = BeancountCategoryResolver(categoryDao)

    @Before
    fun setup() {
        coEvery { categoryDao.getAllCategoriesList() } returns emptyList()
    }

    @Test
    fun testFoodAndDiningVariations() = runBlocking {
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:FoodAndDining"))
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:FoodDining"))
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:food"))
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:dining"))
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:fooddrink"))
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:FoodAndDrink"))
        assertEquals("Food & Dining", resolver.resolveCategory("Expenses:Needs:restaurant"))
    }

    @Test
    fun testPersonalCareVariations() = runBlocking {
        assertEquals("Personal Care", resolver.resolveCategory("Expenses:Wants:PersonalCare"))
        assertEquals("Personal Care", resolver.resolveCategory("Expenses:Wants:personalcare"))
        assertEquals("Personal Care", resolver.resolveCategory("Expenses:Wants:salon"))
    }

    @Test
    fun testBillsAndUtilitiesStrictMatching() = runBlocking {
        // Must match Bills & Utilities
        assertEquals("Bills & Utilities", resolver.resolveCategory("Expenses:Needs:BillsAndUtilities"))
        assertEquals("Bills & Utilities", resolver.resolveCategory("Expenses:Needs:bills"))
        assertEquals("Bills & Utilities", resolver.resolveCategory("Expenses:Needs:utility"))
        assertEquals("Bills & Utilities", resolver.resolveCategory("Expenses:Needs:recharge"))

        // Distinct categories must NOT collapse into Bills & Utilities!
        assertEquals("Flat Maintenance", resolver.resolveCategory("Expenses:Needs:FlatMaintenance"))
        assertEquals("Repairing", resolver.resolveCategory("Expenses:Needs:Repairing"))
    }

    @Test
    fun testDistinctCategoriesPreserved() = runBlocking {
        // Personal Growth must NOT be Education
        assertEquals("Personal Growth", resolver.resolveCategory("Expenses:Wants:PersonalGrowth"))

        // Remote Homestay must NOT be Travel
        assertEquals("Remote Homestay", resolver.resolveCategory("Expenses:Wants:RemoteHomestay"))

        // Donation must NOT be Others
        assertEquals("Donation", resolver.resolveCategory("Expenses:Wants:Donation"))
    }

    @Test
    fun testNarrationHintPriority() = runBlocking {
        assertEquals(
            "Food & Dining",
            resolver.resolveCategory(
                beancountAccount = "Expenses:Needs:CustomExpense",
                narrationHint = "Food & Dining"
            )
        )
    }

    @Test
    fun testRefundAndReimbursementSingularPlural() = runBlocking {
        assertEquals("Refund", resolver.resolveCategory("Income:Refunds"))
        assertEquals("Refund", resolver.resolveCategory("Income:Refund"))
        assertEquals("Reimbursement", resolver.resolveCategory("Income:Reimbursements"))
        assertEquals("Reimbursement", resolver.resolveCategory("Income:Reimbursement"))
        assertEquals("Interest", resolver.resolveCategory("Income:Interest"))
        assertEquals("Rewards", resolver.resolveCategory("Income:Rewards"))
        assertEquals("Rewards", resolver.resolveCategory("Income:Reward"))
    }

    @Test
    fun testNewExpenseCategoryDefaultsToWantsTag() = runBlocking {
        val capturedCategory = io.mockk.slot<com.pennywiseai.tracker.data.database.entity.CategoryEntity>()
        io.mockk.coEvery { categoryDao.insertCategory(capture(capturedCategory)) } returns 101L

        val resolved = resolver.resolveCategory("Expenses:Wants:UnheardCustomHobby", createIfMissing = true)
        assertEquals("Unheard Custom Hobby", resolved)
        io.mockk.coVerify { categoryDao.insertCategory(any()) }
        assertEquals("WANTS", capturedCategory.captured.defaultTag)
        assertEquals(false, capturedCategory.captured.isIncome)
        assertEquals(false, capturedCategory.captured.isInvestment)
    }

    @Test
    fun testSeedExpenseCategoryGetsItsSeedDefaultTag() = runBlocking {
        val capturedCategory = io.mockk.slot<com.pennywiseai.tracker.data.database.entity.CategoryEntity>()
        io.mockk.coEvery { categoryDao.insertCategory(capture(capturedCategory)) } returns 102L

        val resolved = resolver.resolveCategory("Expenses:Groceries", createIfMissing = true)
        assertEquals("Groceries", resolved)
        io.mockk.coVerify { categoryDao.insertCategory(any()) }
        assertEquals("NEEDS", capturedCategory.captured.defaultTag)
    }

    @Test
    fun testShortAccountExpensesNeedsResolvesToGeneral() = runBlocking {
        assertEquals("General", resolver.resolveCategory("Expenses:Needs"))
        assertEquals("General", resolver.resolveCategory("Expenses:Wants"))
    }
}
