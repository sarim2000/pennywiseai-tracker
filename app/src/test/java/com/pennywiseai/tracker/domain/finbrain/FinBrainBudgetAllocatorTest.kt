package com.pennywiseai.tracker.domain.finbrain

import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FinBrainBudgetAllocatorTest {

    private fun buildTransactions(asOf: LocalDate): List<NormalizedTransaction> {
        val list = mutableListOf<NormalizedTransaction>()
        var id = 1L
        for (m in 0..3) {
            val monthDate = asOf.minusMonths(m.toLong()).withDayOfMonth(5)
            list += NormalizedTransaction(
                id = id++,
                amount = 100_000.0,
                merchantName = "Employer",
                category = "Salary",
                type = NormalizedTxnType.INCOME,
                date = monthDate
            )
            list += NormalizedTransaction(
                id = id++,
                amount = 12_000.0,
                merchantName = "Landlord",
                category = "Bills & Utilities",
                categoryDefaultTag = "NEEDS",
                type = NormalizedTxnType.EXPENSE,
                date = monthDate.plusDays(1),
                isRecurring = true
            )
            list += NormalizedTransaction(
                id = id++,
                amount = 10_000.0,
                merchantName = "Zomato",
                category = "Food & Dining",
                categoryDefaultTag = "WANTS",
                type = NormalizedTxnType.EXPENSE,
                date = monthDate.plusDays(2)
            )
            list += NormalizedTransaction(
                id = id++,
                amount = 8_000.0,
                merchantName = "BigBasket",
                category = "Groceries",
                categoryDefaultTag = "NEEDS",
                type = NormalizedTxnType.EXPENSE,
                date = monthDate.plusDays(3)
            )
        }
        return list
    }

    @Test
    fun `respects chosen Financial Brain model and yields higher investments on FIRE vs Balanced`() {
        val asOf = LocalDate.of(2026, 12, 6)
        val txns = buildTransactions(asOf)

        val fireProfile = FinBrainProfile(
            enabled = true,
            birthdate = LocalDate.of(1995, 7, 15),
            cityTier = CityTier.TIER_1,
            liquidCash = 400_000.0,
            activeModel = BudgetingModelId.FIRE_50_20_30
        )
        val balancedProfile = fireProfile.copy(activeModel = BudgetingModelId.BALANCED_50_30_20)

        val fireSnapshot = FinancialBrainEngine.evaluate(txns, fireProfile, "INR", 1.0, false, asOf)
        val balancedSnapshot = FinancialBrainEngine.evaluate(txns, balancedProfile, "INR", 1.0, false, asOf)

        val firePlan = FinBrainBudgetAllocator.allocate(
            fireSnapshot, txns, listOf("Food & Dining", "Groceries", "Bills & Utilities", "Shopping"), false
        )
        val balancedPlan = FinBrainBudgetAllocator.allocate(
            balancedSnapshot, txns, listOf("Food & Dining", "Groceries", "Bills & Utilities", "Shopping"), false
        )

        assertTrue(firePlan.investmentsTarget > balancedPlan.investmentsTarget)
        assertTrue(firePlan.spendingAllocations.sumOf { it.second } < balancedPlan.spendingAllocations.sumOf { it.second })
        assertTrue(firePlan.spendingAllocations.all { it.second >= 100.0 })
        assertTrue(firePlan.fixedCostAllocations.any { it.first == "Bills & Utilities" && it.second >= 12_000.0 })
    }

    @Test
    fun `allocates sane Bayesian prior limits even when user has zero historical transactions`() {
        val asOf = LocalDate.of(2026, 12, 6)
        val profile = FinBrainProfile(
            enabled = true,
            birthdate = LocalDate.of(1998, 4, 10),
            cityTier = CityTier.TIER_2,
            liquidCash = 150_000.0,
            activeModel = BudgetingModelId.AUTO_ADAPTIVE
        )
        val snapshot = FinancialBrainEngine.evaluate(emptyList(), profile, "INR", 1.0, false, asOf)
        val plan = FinBrainBudgetAllocator.allocate(snapshot, emptyList(), emptyList(), false)

        assertTrue(plan.spendingAllocations.isNotEmpty())
        assertTrue(plan.fixedCostAllocations.isNotEmpty())
        assertTrue(plan.investmentsTarget > 0.0)
    }
}
