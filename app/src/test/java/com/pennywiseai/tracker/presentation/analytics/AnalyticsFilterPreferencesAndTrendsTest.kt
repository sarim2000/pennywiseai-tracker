package com.pennywiseai.tracker.presentation.analytics

import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.presentation.common.TimePeriod
import com.pennywiseai.tracker.presentation.common.TransactionTypeFilter
import com.pennywiseai.tracker.presentation.common.isCategoryCompatibleWithType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AnalyticsFilterPreferencesAndTrendsTest {

    @Test
    fun `This Month with Monthly, Quarterly or Yearly granularity would produce single bucket`() {
        assertTrue(wouldProduceSingleBucket(TimePeriod.THIS_MONTH, null, TrendGranularity.MONTHLY))
        assertTrue(wouldProduceSingleBucket(TimePeriod.THIS_MONTH, null, TrendGranularity.QUARTERLY))
        assertTrue(wouldProduceSingleBucket(TimePeriod.THIS_MONTH, null, TrendGranularity.YEARLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.THIS_MONTH, null, TrendGranularity.WEEKLY))
    }

    @Test
    fun `Last Month with Monthly, Quarterly or Yearly granularity would produce single bucket`() {
        assertTrue(wouldProduceSingleBucket(TimePeriod.LAST_MONTH, null, TrendGranularity.MONTHLY))
        assertTrue(wouldProduceSingleBucket(TimePeriod.LAST_MONTH, null, TrendGranularity.QUARTERLY))
        assertTrue(wouldProduceSingleBucket(TimePeriod.LAST_MONTH, null, TrendGranularity.YEARLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.LAST_MONTH, null, TrendGranularity.WEEKLY))
    }

    @Test
    fun `Current FY with Yearly produces single bucket but not with other granularities`() {
        assertTrue(wouldProduceSingleBucket(TimePeriod.CURRENT_FY, null, TrendGranularity.YEARLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.CURRENT_FY, null, TrendGranularity.QUARTERLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.CURRENT_FY, null, TrendGranularity.MONTHLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.CURRENT_FY, null, TrendGranularity.WEEKLY))
    }

    @Test
    fun `Last FY with Yearly produces single bucket but not with other granularities`() {
        assertTrue(wouldProduceSingleBucket(TimePeriod.LAST_FY, null, TrendGranularity.YEARLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.LAST_FY, null, TrendGranularity.QUARTERLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.LAST_FY, null, TrendGranularity.MONTHLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.LAST_FY, null, TrendGranularity.WEEKLY))
    }

    @Test
    fun `All Time with any granularity does not produce single bucket`() {
        assertFalse(wouldProduceSingleBucket(TimePeriod.ALL, null, TrendGranularity.MONTHLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.ALL, null, TrendGranularity.QUARTERLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.ALL, null, TrendGranularity.YEARLY))
        assertFalse(wouldProduceSingleBucket(TimePeriod.ALL, null, TrendGranularity.WEEKLY))
    }

    @Test
    fun `Custom date range of 3 days produces single bucket for weekly`() {
        val start = LocalDate.of(2026, 11, 1)
        val end = LocalDate.of(2026, 11, 3)
        assertTrue(wouldProduceSingleBucket(TimePeriod.CUSTOM, start to end, TrendGranularity.WEEKLY))
    }

    @Test
    fun `Custom date range of 20 days does not produce single bucket for weekly`() {
        val start = LocalDate.of(2026, 11, 1)
        val end = LocalDate.of(2026, 11, 20)
        assertFalse(wouldProduceSingleBucket(TimePeriod.CUSTOM, start to end, TrendGranularity.WEEKLY))
    }

    @Test
    fun `resolveLeastDeviatedGranularity adjusts correctly to prevent single bucket`() {
        // When setting This Month while Monthly is selected -> should adjust to Weekly
        assertEquals(
            TrendGranularity.WEEKLY,
            resolveLeastDeviatedGranularity(TimePeriod.THIS_MONTH, null, TrendGranularity.MONTHLY)
        )
        // When setting This Month while Quarterly is selected -> should adjust to Weekly
        assertEquals(
            TrendGranularity.WEEKLY,
            resolveLeastDeviatedGranularity(TimePeriod.THIS_MONTH, null, TrendGranularity.QUARTERLY)
        )
        // When setting This Month while Yearly is selected -> should adjust to Weekly
        assertEquals(
            TrendGranularity.WEEKLY,
            resolveLeastDeviatedGranularity(TimePeriod.THIS_MONTH, null, TrendGranularity.YEARLY)
        )
        // When setting Current FY while Yearly is selected -> should adjust to Quarterly
        assertEquals(
            TrendGranularity.QUARTERLY,
            resolveLeastDeviatedGranularity(TimePeriod.CURRENT_FY, null, TrendGranularity.YEARLY)
        )
        // When setting All Time while Yearly is selected -> stays Yearly
        assertEquals(
            TrendGranularity.YEARLY,
            resolveLeastDeviatedGranularity(TimePeriod.ALL, null, TrendGranularity.YEARLY)
        )
    }

    @Test
    fun `resolveLeastDeviatedPeriod adjusts correctly to prevent single bucket`() {
        // When setting Monthly while This Month is selected -> should adjust to Current FY
        assertEquals(
            TimePeriod.CURRENT_FY,
            resolveLeastDeviatedPeriod(TimePeriod.THIS_MONTH, null, TrendGranularity.MONTHLY)
        )
        // When setting Quarterly while Last Month is selected -> should adjust to Current FY
        assertEquals(
            TimePeriod.CURRENT_FY,
            resolveLeastDeviatedPeriod(TimePeriod.LAST_MONTH, null, TrendGranularity.QUARTERLY)
        )
        // When setting Yearly while This Month is selected -> should adjust to ALL
        assertEquals(
            TimePeriod.ALL,
            resolveLeastDeviatedPeriod(TimePeriod.THIS_MONTH, null, TrendGranularity.YEARLY)
        )
        // When setting Yearly while Current FY is selected -> should adjust to ALL
        assertEquals(
            TimePeriod.ALL,
            resolveLeastDeviatedPeriod(TimePeriod.CURRENT_FY, null, TrendGranularity.YEARLY)
        )
        // When setting Weekly while This Month is selected -> stays This Month
        assertEquals(
            TimePeriod.THIS_MONTH,
            resolveLeastDeviatedPeriod(TimePeriod.THIS_MONTH, null, TrendGranularity.WEEKLY)
        )
    }

    @Test
    fun `Category compatibility check resets incompatible categories when transaction types change`() {
        val expenseCat = CategoryEntity(name = "Groceries", color = "#FF0000", isIncome = false, isInvestment = false)
        val incomeCat = CategoryEntity(name = "Salary", color = "#00FF00", isIncome = true, isInvestment = false)
        val investmentCat = CategoryEntity(name = "Stocks", color = "#0000FF", isIncome = false, isInvestment = true)
        val allCats = listOf(expenseCat, incomeCat, investmentCat)

        fun checkIncompatible(selectedCats: Set<String>, activeTypes: Set<TransactionTypeFilter>): Boolean {
            if (selectedCats.isEmpty() || activeTypes.isEmpty() || TransactionTypeFilter.ALL in activeTypes) return false
            val compatible = allCats.filter { cat ->
                activeTypes.any { type -> isCategoryCompatibleWithType(cat, type) }
            }.map { it.name }.toSet()
            return selectedCats.any { it !in compatible && !it.equals("Others", ignoreCase = true) }
        }

        // Selected Salary, active types changed to EXPENSE -> incompatible!
        assertTrue(checkIncompatible(setOf("Salary"), setOf(TransactionTypeFilter.EXPENSE)))

        // Selected Groceries, active types changed to EXPENSE -> compatible
        assertFalse(checkIncompatible(setOf("Groceries"), setOf(TransactionTypeFilter.EXPENSE)))

        // Selected Groceries and Salary, active types changed to EXPENSE -> has incompatible, so true
        assertTrue(checkIncompatible(setOf("Groceries", "Salary"), setOf(TransactionTypeFilter.EXPENSE)))

        // Selected Others, active types changed to EXPENSE -> compatible ("Others" is allowed for all)
        assertFalse(checkIncompatible(setOf("Others"), setOf(TransactionTypeFilter.EXPENSE)))

        // Selected Stocks, active types changed to INVESTMENT -> compatible
        assertFalse(checkIncompatible(setOf("Stocks"), setOf(TransactionTypeFilter.INVESTMENT)))

        // Active types changed to ALL -> compatible
        assertFalse(checkIncompatible(setOf("Salary", "Stocks"), setOf(TransactionTypeFilter.ALL)))
    }

    @Test
    fun `Filter state active check behaves correctly against default types`() {
        val defaultTypes = setOf(TransactionTypeFilter.EXPENSE)
        val defaultPeriod = TimePeriod.THIS_MONTH

        // On fresh launch, typesFilter == defaultTypes and period == defaultPeriod -> inactive
        var currentTypes = setOf(TransactionTypeFilter.EXPENSE)
        var currentPeriod = TimePeriod.THIS_MONTH
        var customDateRange: Pair<LocalDate, LocalDate>? = null

        fun isActive(): Boolean =
            currentPeriod != defaultPeriod ||
            customDateRange != null ||
            currentTypes != defaultTypes

        assertFalse("Should be inactive on default launch", isActive())

        // User checks Credit as well -> active filter
        currentTypes = setOf(TransactionTypeFilter.EXPENSE, TransactionTypeFilter.CREDIT)
        assertTrue("Should be active when types change", isActive())

        // User resets filter -> returns to inactive
        currentTypes = defaultTypes
        assertFalse("Should be inactive after reset", isActive())
    }

    @Test
    fun `Categories, Accounts, and Tags defaults active check behaves correctly`() {
        val defaultCategories = setOf("Food")
        val defaultAccounts = emptySet<String>()
        val defaultTags = setOf("vacation")

        var categories: Set<String>? = setOf("Food")
        var accounts: Set<String>? = null
        var tags: Set<String>? = setOf("vacation")

        fun isActive(): Boolean =
            (categories ?: emptySet()) != defaultCategories ||
            (accounts ?: emptySet()) != defaultAccounts ||
            (tags ?: emptySet()) != defaultTags

        assertFalse("Matches defaults, so should be inactive", isActive())

        // Change account filter
        accounts = setOf("Bank_1234")
        assertTrue("Accounts changed from empty default, should be active", isActive())

        // Reset
        accounts = null
        assertFalse("Reset to default, should be inactive", isActive())

        // Change tag filter
        tags = setOf("work")
        assertTrue("Tags changed from vacation, should be active", isActive())
    }
}
