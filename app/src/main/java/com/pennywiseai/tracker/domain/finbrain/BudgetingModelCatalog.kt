package com.pennywiseai.tracker.domain.finbrain

import kotlin.math.ln
import kotlin.math.roundToInt

data class BudgetingModelSpec(
    val id: BudgetingModelId,
    val title: String,
    val subtitle: String,
    val description: String,
    val bestFor: String,
    val fixedNeedsRatio: Double? = null,
    val fixedWantsRatio: Double? = null,
    val fixedInvestmentsRatio: Double? = null
)

object BudgetingModelCatalog {

    val MODELS: List<BudgetingModelSpec> = listOf(
        BudgetingModelSpec(
            id = BudgetingModelId.AUTO_ADAPTIVE,
            title = "Auto-Adaptive (Life-Cycle + Cost of Living)",
            subtitle = "Recommended · Dynamic Needs / Wants / Investments",
            description = "Adapts automatically with Modigliani's Life-Cycle Hypothesis (age stage), a smooth City-Cost-adjusted Engel's Law income curve, and your living cost tier.",
            bestFor = "Anyone whose income, city costs, or life stage evolves over time."
        ),
        BudgetingModelSpec(
            id = BudgetingModelId.FIRE_50_20_30,
            title = "50/20/30 Aggressive Wealth / FIRE",
            subtitle = "Wealth-First Split · 50% / 20% / 30%",
            description = "Inverts Wants and Investments: keeps Needs at 50%, caps discretionary Wants at 20%, and channels 30% straight into compounding wealth.",
            bestFor = "Disciplined earners accelerating financial independence and SIP milestones.",
            fixedNeedsRatio = 0.50,
            fixedWantsRatio = 0.20,
            fixedInvestmentsRatio = 0.30
        ),
        BudgetingModelSpec(
            id = BudgetingModelId.SIXTY_PCT_SOLUTION_60_20_20,
            title = "The 60% Solution (60/20/20) — Richard Jenkins' Framework",
            subtitle = "High Fixed-Cost Realism · 60% / 20% / 20%",
            description = "Allows up to 60% for committed essentials (EMIs, rent, family bills) while protecting a full 20% investment rate by holding Wants to 20%.",
            bestFor = "Households in expensive metros where essentials naturally exceed 50%.",
            fixedNeedsRatio = 0.60,
            fixedWantsRatio = 0.20,
            fixedInvestmentsRatio = 0.20
        ),
        BudgetingModelSpec(
            id = BudgetingModelId.CONSCIOUS_SPENDING_55_25_20,
            title = "55/25/20 Ramit Sethi's Conscious Spending Plan",
            subtitle = "Conscious Priorities · 55% / 25% / 20%",
            description = "Gives fixed costs 55% breathing room while locking in 20% for wealth building and leaving 25% for guilt-free spending on things you love.",
            bestFor = "Balanced spenders who automate investing first and spend freely on priorities.",
            fixedNeedsRatio = 0.55,
            fixedWantsRatio = 0.25,
            fixedInvestmentsRatio = 0.20
        ),
        BudgetingModelSpec(
            id = BudgetingModelId.BALANCED_50_30_20,
            title = "50/30/20 Balanced Money Formula",
            subtitle = "Classic Fixed Benchmark · 50% / 30% / 20%",
            description = "Timeless balanced split allocating half to essentials, 30% to guilt-free lifestyle Wants, and 20% to long-term savings and investments.",
            bestFor = "Users who prefer one steady, predictable rule across all months.",
            fixedNeedsRatio = 0.50,
            fixedWantsRatio = 0.30,
            fixedInvestmentsRatio = 0.20
        )
    )

    fun specFor(id: BudgetingModelId): BudgetingModelSpec =
        MODELS.firstOrNull { it.id == id } ?: MODELS.first()

    fun resolveRatios(
        modelId: BudgetingModelId,
        age: Int,
        monthlyNetIncomeInr: Double,
        cityTier: CityTier,
        cityColi: Double? = null
    ): RatioBreakdown {
        val spec = specFor(modelId)
        if (spec.fixedNeedsRatio != null && spec.fixedWantsRatio != null && spec.fixedInvestmentsRatio != null) {
            return RatioBreakdown(
                needsRatio = spec.fixedNeedsRatio,
                wantsRatio = spec.fixedWantsRatio,
                investmentsRatio = spec.fixedInvestmentsRatio
            )
        }
        return AutoAdaptiveRatioCalculator.compute(
            age = age,
            monthlyNetIncomeInr = monthlyNetIncomeInr,
            cityTier = cityTier,
            cityColi = cityColi
        )
    }

    /** Maps Numbeo Cost-of-Living Index / Rent Index into Tier 1 / 2 / 3. */
    fun tierFromNumbeoIndices(
        country: String?,
        costOfLivingIndex: Double?,
        rentIndex: Double?
    ): CityTier {
        val coli = costOfLivingIndex ?: 0.0
        val rent = rentIndex ?: 0.0
        val isIndia = country.equals("India", ignoreCase = true) || country.equals("IN", ignoreCase = true)
        return if (isIndia) {
            when {
                coli >= 27.0 || rent >= 11.0 -> CityTier.TIER_1
                coli >= 21.0 || rent >= 6.0 -> CityTier.TIER_2
                else -> CityTier.TIER_3
            }
        } else {
            when {
                coli >= 65.0 || rent >= 32.0 -> CityTier.TIER_1
                coli >= 40.0 || rent >= 15.0 -> CityTier.TIER_2
                else -> CityTier.TIER_3
            }
        }
    }
}

/**
 * Combines three well-established economic principles into 3-bucket allocations:
 * 1. Smooth Cost-of-Living-adjusted Engel's Law (continuous log curve, no step cliffs)
 * 2. Franco Modigliani's Life-Cycle Hypothesis (age accumulation -> peak savings -> drawdown)
 * 3. Structural City Living Cost Tier
 */
object AutoAdaptiveRatioCalculator {

    private const val BASE_NEEDS = 0.50
    private const val BASE_WANTS = 0.30
    private const val BASE_INV = 0.20

    private const val MIN_NEEDS = 0.28
    private const val MAX_NEEDS = 0.72
    private const val MIN_WANTS = 0.10
    private const val MAX_WANTS = 0.38
    private const val MIN_INV = 0.12
    private const val MAX_INV = 0.58

    private const val ENGEL_LOW_INR = 15_000.0
    private const val ENGEL_HIGH_INR = 600_000.0

    fun compute(
        age: Int,
        monthlyNetIncomeInr: Double,
        cityTier: CityTier,
        cityColi: Double? = null
    ): RatioBreakdown {
        val adjustments = mutableListOf<RatioAdjustment>()
        var needs = BASE_NEEDS
        var wants = BASE_WANTS
        var inv = BASE_INV

        // 1. City Cost Tier structural offset
        val cityAdj = when (cityTier) {
            CityTier.TIER_1 -> RatioAdjustment("City Tier 1 (High-Cost Metro)", +0.04, -0.03, -0.01)
            CityTier.TIER_2 -> RatioAdjustment("City Tier 2 (Mid-Cost City)", 0.0, 0.0, 0.0)
            CityTier.TIER_3 -> RatioAdjustment("City Tier 3 (Low-Cost City/Town)", -0.04, +0.01, +0.03)
        }
        adjustments += cityAdj

        // 2. Franco Modigliani's Life-Cycle Hypothesis (LCH):
        // Young adults ramp savings slowly; mid-career carries peak household obligations;
        // peak earners (45-59) surge retirement savings (+10% Inv); 60+ transitions toward leisure/drawdown.
        val ageAdj = when {
            age < 25 -> RatioAdjustment("Age <25 (Early Career · LCH)", +0.02, +0.03, -0.05)
            age in 25..29 -> RatioAdjustment("Age 25–29 (Career Growth · LCH)", 0.0, +0.02, -0.02)
            age in 30..44 -> RatioAdjustment("Age 30–44 (Household Peak · LCH)", +0.05, -0.05, 0.0)
            age in 45..59 -> RatioAdjustment("Age 45–59 (Peak Wealth Surge · LCH)", -0.05, -0.05, +0.10)
            else -> RatioAdjustment("Age 60+ (Retirement Comfort · LCH)", -0.05, +0.15, -0.10)
        }
        adjustments += ageAdj

        // 3. Smooth Purchasing-Power-Adjusted Engel's Law curve:
        // Adjust nominal income for local cost of living before evaluating subsistence share.
        val pppMultiplier = if (cityColi != null && cityColi > 0.0) {
            val referenceColi = when (cityTier) {
                CityTier.TIER_1 -> 30.0
                CityTier.TIER_2 -> 24.0
                CityTier.TIER_3 -> 19.0
            }
            (referenceColi / cityColi).coerceIn(0.65, 1.35)
        } else {
            when (cityTier) {
                CityTier.TIER_1 -> 0.80
                CityTier.TIER_2 -> 1.00
                CityTier.TIER_3 -> 1.20
            }
        }
        val realIncomeInr = (monthlyNetIncomeInr.coerceAtLeast(1.0) * pppMultiplier)
            .coerceIn(ENGEL_LOW_INR, ENGEL_HIGH_INR)

        val logPos = (ln(realIncomeInr / ENGEL_LOW_INR) / ln(ENGEL_HIGH_INR / ENGEL_LOW_INR))
            .coerceIn(0.0, 1.0)

        // Needs falls monotonically (+14% at ₹15k real -> -15% at ₹6L real).
        val engelNeedsDelta = 0.14 * (1.0 - logPos) - 0.15 * logPos
        // Wants expands slightly in mid-incomes, then tapers as luxuries saturate high income.
        val engelWantsDelta = -0.08 * (1.0 - logPos) + 0.04 * (4.0 * logPos * (1.0 - logPos)) - 0.10 * logPos
        val engelInvDelta = -(engelNeedsDelta + engelWantsDelta)

        val bandLabel = when {
            realIncomeInr < 50_000.0 -> "Starter Purchasing Power"
            realIncomeInr < 120_000.0 -> "Core Middle Band"
            realIncomeInr < 300_000.0 -> "Affluent Surplus Band"
            else -> "High Surplus Band"
        }
        adjustments += RatioAdjustment(
            label = "Engel Curve ($bandLabel)",
            needsDelta = engelNeedsDelta,
            wantsDelta = engelWantsDelta,
            investmentsDelta = engelInvDelta
        )

        for (adj in adjustments) {
            needs += adj.needsDelta
            wants += adj.wantsDelta
            inv += adj.investmentsDelta
        }

        val clampedNeeds = needs.coerceIn(MIN_NEEDS, MAX_NEEDS)
        val clampedWants = wants.coerceIn(MIN_WANTS, MAX_WANTS)
        val clampedInv = inv.coerceIn(MIN_INV, MAX_INV)

        val total = clampedNeeds + clampedWants + clampedInv
        var normNeeds = clampedNeeds / total
        var normWants = clampedWants / total
        var normInv = 1.0 - normNeeds - normWants
        if (normInv < MIN_INV) {
            val deficit = MIN_INV - normInv
            val nwSum = (normNeeds + normWants).coerceAtLeast(1e-6)
            normNeeds = (normNeeds - deficit * (normNeeds / nwSum)).coerceIn(MIN_NEEDS, MAX_NEEDS)
            normWants = (normWants - deficit * (normWants / nwSum)).coerceIn(MIN_WANTS, MAX_WANTS)
            normInv = 1.0 - normNeeds - normWants
        }

        return RatioBreakdown(
            needsRatio = normNeeds,
            wantsRatio = normWants,
            investmentsRatio = normInv,
            ageUsed = age,
            incomeBandLabel = bandLabel,
            cityTierUsed = cityTier,
            adjustments = adjustments
        )
    }

    fun formatPct(ratio: Double): Int = (ratio * 100.0).roundToInt()
}
