package com.pennywiseai.tracker.domain.finbrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BudgetingModelCatalogTest {

    @Test
    fun `fixed budgeting models sum to 1 and match textbook ratios in catalog order`() {
        assertEquals(
            listOf(
                BudgetingModelId.AUTO_ADAPTIVE,
                BudgetingModelId.FIRE_50_20_30,
                BudgetingModelId.SIXTY_PCT_SOLUTION_60_20_20,
                BudgetingModelId.CONSCIOUS_SPENDING_55_25_20,
                BudgetingModelId.BALANCED_50_30_20
            ),
            BudgetingModelCatalog.MODELS.map { it.id }
        )

        val fire = BudgetingModelCatalog.resolveRatios(BudgetingModelId.FIRE_50_20_30, 30, 100_000.0, CityTier.TIER_2)
        assertEquals(0.50, fire.needsRatio, 1e-6)
        assertEquals(0.20, fire.wantsRatio, 1e-6)
        assertEquals(0.30, fire.investmentsRatio, 1e-6)

        val sixty = BudgetingModelCatalog.resolveRatios(BudgetingModelId.SIXTY_PCT_SOLUTION_60_20_20, 30, 100_000.0, CityTier.TIER_2)
        assertEquals(0.60, sixty.needsRatio, 1e-6)
        assertEquals(0.20, sixty.wantsRatio, 1e-6)
        assertEquals(0.20, sixty.investmentsRatio, 1e-6)

        val conscious = BudgetingModelCatalog.resolveRatios(BudgetingModelId.CONSCIOUS_SPENDING_55_25_20, 30, 100_000.0, CityTier.TIER_2)
        assertEquals(0.55, conscious.needsRatio, 1e-6)
        assertEquals(0.25, conscious.wantsRatio, 1e-6)
        assertEquals(0.20, conscious.investmentsRatio, 1e-6)

        val balanced = BudgetingModelCatalog.resolveRatios(BudgetingModelId.BALANCED_50_30_20, 30, 100_000.0, CityTier.TIER_2)
        assertEquals(0.50, balanced.needsRatio, 1e-6)
        assertEquals(0.30, balanced.wantsRatio, 1e-6)
        assertEquals(0.20, balanced.investmentsRatio, 1e-6)
    }

    @Test
    fun `auto adaptive shifts ratios across age city tier and engels law income bands`() {
        val tiers = CityTier.entries
        val ages = listOf(22, 27, 35, 49, 58)
        val incomes = listOf(35_000.0, 75_000.0, 150_000.0, 350_000.0, 650_000.0)

        for (tier in tiers) {
            for (age in ages) {
                for (income in incomes) {
                    val res = AutoAdaptiveRatioCalculator.compute(age, income, tier)
                    val sum = res.needsRatio + res.wantsRatio + res.investmentsRatio
                    assertEquals("Sum should equal 1.0 for ($tier, $age, $income)", 1.0, sum, 1e-6)
                    assertTrue(res.needsRatio in 0.25..0.75)
                    assertTrue(res.wantsRatio in 0.08..0.40)
                    assertTrue(res.investmentsRatio in 0.12..0.60)
                    assertEquals(3, res.adjustments.size)
                }
            }
        }

        val lowEarnerMetro = AutoAdaptiveRatioCalculator.compute(27, 40_000.0, CityTier.TIER_1)
        val highEarnerTown = AutoAdaptiveRatioCalculator.compute(27, 600_000.0, CityTier.TIER_3)
        assertTrue(lowEarnerMetro.needsRatio > highEarnerTown.needsRatio)
        assertTrue(highEarnerTown.investmentsRatio > lowEarnerMetro.investmentsRatio)
    }

    @Test
    fun `numbeo indices map India and international cities into expected tiers`() {
        assertEquals(CityTier.TIER_1, BudgetingModelCatalog.tierFromNumbeoIndices("India", 31.5, 13.0))
        assertEquals(CityTier.TIER_2, BudgetingModelCatalog.tierFromNumbeoIndices("India", 24.0, 7.0))
        assertEquals(CityTier.TIER_3, BudgetingModelCatalog.tierFromNumbeoIndices("India", 18.0, 4.0))

        assertEquals(CityTier.TIER_1, BudgetingModelCatalog.tierFromNumbeoIndices("United States", 78.0, 55.0))
        assertEquals(CityTier.TIER_2, BudgetingModelCatalog.tierFromNumbeoIndices("Germany", 52.0, 22.0))
        assertEquals(CityTier.TIER_3, BudgetingModelCatalog.tierFromNumbeoIndices("Thailand", 32.0, 11.0))
    }

    @Test
    fun `engel curve is smooth without step cliffs and adjusts with life-cycle hypothesis`() {
        val below50 = AutoAdaptiveRatioCalculator.compute(30, 49_999.0, CityTier.TIER_2)
        val above50 = AutoAdaptiveRatioCalculator.compute(30, 50_001.0, CityTier.TIER_2)
        assertTrue("Expected smooth transition without cliffs", kotlin.math.abs(below50.needsRatio - above50.needsRatio) < 0.01)

        val peakSaverAge50 = AutoAdaptiveRatioCalculator.compute(50, 150_000.0, CityTier.TIER_2)
        val retirementAge65 = AutoAdaptiveRatioCalculator.compute(65, 150_000.0, CityTier.TIER_2)
        assertTrue(peakSaverAge50.investmentsRatio > retirementAge65.investmentsRatio)
        assertTrue(retirementAge65.wantsRatio > peakSaverAge50.wantsRatio)
    }
}
