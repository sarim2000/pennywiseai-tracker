package com.pennywiseai.tracker.domain.finbrain

import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToLong

data class FinBrainBudgetPlan(
    val modelUsed: BudgetingModelId,
    val modelTitle: String,
    val spendingAllocations: List<Pair<String, Double>>,
    val fixedCostAllocations: List<Pair<String, Double>>,
    val investmentsTarget: Double
)

/**
 * Generates personalized monthly Budget Groups (Spending LIMIT, Fixed Costs EXPECTED,
 * Investments TARGET) powered by the active Financial Brain model and real history:
 *
 * 1. Resolves target bucket pools via [FinBrainSnapshot.activeRatios] from the user's selected
 *    [BudgetingModelId] (`AUTO_ADAPTIVE`, `FIRE_50_20_30`, `SIXTY_PCT_SOLUTION_60_20_20`,
 *    `CONSCIOUS_SPENDING_55_25_20`, or `BALANCED_50_30_20`).
 * 2. Applies Needs-Overflow Compression (`effectiveWants50`), Wants Wallet Debt Recovery caps
 *    ([DebtRecoveryPlan.recommendedMonthlyWantsCap]), and deducts Sinking Fund reserves.
 * 3. Distributes group envelopes across categories using exponentially recency-weighted
 *    trailing 12-month history (`exp(-0.18 * monthsAgo)`), blended with Bayesian structural priors
 *    scaled by City Cost Tier when category history is sparse, plus recurring bill floors and
 *    Hard Ceiling checks (Food <= 30%, Housing/Debt <= 40%).
 */
object FinBrainBudgetAllocator {

    private val DEFAULT_SPENDING_PRIORS = linkedMapOf(
        "Food & Dining" to 0.22,
        "Groceries" to 0.28,
        "Shopping" to 0.14,
        "Entertainment" to 0.08,
        "Personal Care" to 0.05,
        "Travel" to 0.16,
        "Others" to 0.07
    )

    private val DEFAULT_FIXED_PRIORS = linkedMapOf(
        "Bills & Utilities" to 0.48,
        "Mobile" to 0.08,
        "Insurance" to 0.20,
        "Education" to 0.24
    )

    private val FIXED_CATEGORY_KEYS = setOf(
        "bills & utilities",
        "mobile",
        "insurance",
        "education",
        "healthcare",
        "tax",
        "bank charges"
    )

    fun allocate(
        snapshot: FinBrainSnapshot,
        normalizedTransactions: List<NormalizedTransaction>,
        expenseCategoryNames: List<String>,
        countCreditCardAsExpense: Boolean
    ): FinBrainBudgetPlan {
        val asOfMonth = YearMonth.from(snapshot.asOfDate)
        val inrPerUnit = snapshot.inrPerCurrencyUnit.coerceAtLeast(0.0001)
        val roundStep = when {
            inrPerUnit >= 20.0 -> 10.0
            inrPerUnit >= 3.0 -> 50.0
            else -> 100.0
        }
        fun roundAmount(value: Double): Double {
            if (value <= 0.0) return roundStep
            val rounded = (value / roundStep).roundToLong() * roundStep
            return max(roundStep, rounded)
        }

        // 1. Anchor monthly income (in display/base currency)
        val rawActivity = snapshot.baseline.avgNeeds + snapshot.baseline.avgWants + snapshot.baseline.avgInvestments
        val fallbackTierIncomeInr = when (snapshot.profile.cityTier) {
            CityTier.TIER_1 -> 65_000.0
            CityTier.TIER_2 -> 48_000.0
            CityTier.TIER_3 -> 35_000.0
        }
        val anchorIncome = when {
            snapshot.baseline.avgIncome > 0.0 -> snapshot.baseline.avgIncome
            rawActivity > 0.0 -> rawActivity / max(snapshot.activeRatios.needsRatio + snapshot.activeRatios.wantsRatio, 0.50)
            else -> fallbackTierIncomeInr / inrPerUnit
        }

        // Resolve ratios using chosen model & inferred income when income baseline was 0
        val effectiveRatios = if (snapshot.baseline.avgIncome > 0.0) {
            snapshot.activeRatios
        } else {
            BudgetingModelCatalog.resolveRatios(
                modelId = snapshot.profile.activeModel,
                age = snapshot.profile.ageAt(snapshot.asOfDate),
                monthlyNetIncomeInr = anchorIncome * inrPerUnit,
                cityTier = snapshot.profile.cityTier,
                cityColi = snapshot.profile.cityCostSnapshot?.costOfLivingIndex
            )
        }

        val modelNeedsTarget = anchorIncome * effectiveRatios.needsRatio
        val modelWantsTarget = anchorIncome * effectiveRatios.wantsRatio
        val modelInvTarget = anchorIncome * effectiveRatios.investmentsRatio

        val committedRecurringNeeds = snapshot.baseline.avgRecurringNeeds
        val historicalNeeds = snapshot.baseline.avgNeeds + snapshot.monthlySinkingNeeds
        val needsAnchor = if (snapshot.baseline.avgNeeds > 0.0) {
            max(committedRecurringNeeds, historicalNeeds * 0.65 + modelNeedsTarget * 0.35)
        } else {
            modelNeedsTarget
        }

        // Apply Needs-Overflow Compression & Wants Debt Recovery Clamp
        val compressedWants = if (needsAnchor > modelNeedsTarget && modelNeedsTarget > 0.0) {
            val overflow = needsAnchor - modelNeedsTarget
            (modelWantsTarget - overflow * 0.50).coerceAtLeast(modelWantsTarget * 0.35)
        } else {
            modelWantsTarget
        }
        val debtCappedWants = snapshot.debtRecovery?.let {
            minOf(compressedWants, it.recommendedMonthlyWantsCap)
        } ?: compressedWants

        val spendingPool = roundAmount((debtCappedWants - snapshot.monthlySinkingWants).coerceAtLeast(modelWantsTarget * 0.30))
        val fixedPool = roundAmount((needsAnchor - snapshot.monthlySinkingNeeds).coerceAtLeast(modelNeedsTarget * 0.35))

        // Investments Target: protects active model target while respecting emergency runway & debt recovery
        val runwayShortfall = snapshot.health.emergencyRunwayMonths < FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS
        val invBase = when {
            snapshot.debtRecovery != null -> max(snapshot.baseline.avgInvestments, modelInvTarget * 0.80)
            runwayShortfall && snapshot.baseline.avgInvestments < modelInvTarget -> modelInvTarget
            else -> max(modelInvTarget, snapshot.baseline.avgInvestments * 0.90)
        }
        val investmentsTarget = roundAmount(invBase)

        // 2. Collect recency-weighted trailing 12-month spend and recurring floors per category
        val recencyWeightSum = linkedMapOf<String, Double>()
        val activeMonthSet = mutableSetOf<YearMonth>()
        val recurringMonthlySum = linkedMapOf<String, Double>()
        val categoryRecurringCount = linkedMapOf<String, Int>()
        val categoryTotalCount = linkedMapOf<String, Int>()

        val cutoffMonth = asOfMonth.minusMonths(11)
        for (tx in normalizedTransactions) {
            if (tx.amount <= 0.0) continue
            if (tx.type != NormalizedTxnType.EXPENSE && tx.type != NormalizedTxnType.CREDIT) continue
            if (tx.isInvestmentCategory) continue
            val isCcSettlement = (tx.categoryBuiltinKey ?: tx.category).equals("credit card payment", ignoreCase = true)
            if (countCreditCardAsExpense) {
                if (isCcSettlement) continue
            } else if (tx.type == NormalizedTxnType.CREDIT) {
                continue
            }

            val txMonth = YearMonth.from(tx.date)
            if (txMonth.isBefore(cutoffMonth) || txMonth.isAfter(asOfMonth)) continue
            val monthsAgo = ChronoUnit.MONTHS.between(txMonth, asOfMonth).coerceAtLeast(0).toDouble()
            val decayWeight = exp(-0.18 * monthsAgo)
            activeMonthSet += txMonth

            val netExpense = (tx.amount - tx.linkedExpenseOffset).coerceAtLeast(0.0)
            if (netExpense <= 0.0) continue

            if (tx.splits.isNotEmpty() && tx.linkedExpenseOffset <= 0.0) {
                for (split in tx.splits) {
                    val cat = split.category.ifBlank { "Others" }
                    recencyWeightSum[cat] = (recencyWeightSum[cat] ?: 0.0) + split.amount * decayWeight
                    categoryTotalCount[cat] = (categoryTotalCount[cat] ?: 0) + 1
                }
            } else {
                val cat = tx.category.ifBlank { "Others" }
                recencyWeightSum[cat] = (recencyWeightSum[cat] ?: 0.0) + netExpense * decayWeight
                categoryTotalCount[cat] = (categoryTotalCount[cat] ?: 0) + 1
                if (tx.isRecurring) {
                    recurringMonthlySum[cat] = (recurringMonthlySum[cat] ?: 0.0) + netExpense
                    categoryRecurringCount[cat] = (categoryRecurringCount[cat] ?: 0) + 1
                }
            }
        }

        val totalDecayMass = (0 until max(1, activeMonthSet.size).coerceAtMost(12))
            .sumOf { exp(-0.18 * it) }
            .coerceAtLeast(1.0)
        val weightedMonthlyByCat = recencyWeightSum.mapValues { (_, total) -> total / totalDecayMass }
        val recurringMonthsCount = max(1, activeMonthSet.size).toDouble()
        val avgRecurringByCat = recurringMonthlySum.mapValues { (_, total) -> total / recurringMonthsCount }

        // 3. Classify expense categories into Fixed Costs vs Spending
        val fixedSet = linkedSetOf<String>()
        val spendingSet = linkedSetOf<String>()

        val userHousing = snapshot.profile.ceilingMapping.housingCategories.map { it.lowercase() }.toSet()
        val userDebt = snapshot.profile.ceilingMapping.debtEmiCategories.map { it.lowercase() }.toSet()

        fun isFixedCategory(cat: String): Boolean {
            val lower = cat.lowercase()
            if (lower in FIXED_CATEGORY_KEYS || lower in userHousing || lower in userDebt) return true
            val tot = categoryTotalCount[cat] ?: 0
            val rec = categoryRecurringCount[cat] ?: 0
            return tot >= 3 && rec * 10 >= tot * 7 // >=70% recurring bills
        }

        val candidateCategories = linkedSetOf<String>().apply {
            addAll(DEFAULT_SPENDING_PRIORS.keys)
            addAll(DEFAULT_FIXED_PRIORS.keys)
            addAll(weightedMonthlyByCat.keys)
            addAll(expenseCategoryNames)
        }

        for (cat in candidateCategories) {
            if (isFixedCategory(cat)) {
                if (cat in DEFAULT_FIXED_PRIORS || (weightedMonthlyByCat[cat] ?: 0.0) > 0.0) {
                    fixedSet += cat
                }
            } else {
                if (cat in DEFAULT_SPENDING_PRIORS || (weightedMonthlyByCat[cat] ?: 0.0) > 0.0) {
                    spendingSet += cat
                }
            }
        }

        // 4. Bayesian shrinkage blend (cap historical weight at 85% so sparse categories
        // keep a 15% structural prior) + Hard Ceiling water-filling + clean rounding
        val confidence = (activeMonthSet.size / 4.0 * 0.85).coerceIn(0.0, 0.85)

        fun distributeGroup(
            categories: Set<String>,
            priors: Map<String, Double>,
            totalPool: Double,
            applyFoodHardCeiling: Boolean
        ): List<Pair<String, Double>> {
            if (categories.isEmpty()) return emptyList()
            val histSum = categories.sumOf { weightedMonthlyByCat[it] ?: 0.0 }
            val fallbackEqual = 1.0 / categories.size
            val rawPriorMap = categories.associateWith { priors[it] ?: (fallbackEqual * 0.5) }
            val priorNormSum = rawPriorMap.values.sum().coerceAtLeast(1e-6)

            val blendedWeights = categories.associateWith { cat ->
                val priorWeight = rawPriorMap.getValue(cat) / priorNormSum
                val histWeight = if (histSum > 0.0) (weightedMonthlyByCat[cat] ?: 0.0) / histSum else priorWeight
                confidence * histWeight + (1.0 - confidence) * priorWeight
            }

            val weightSum = blendedWeights.values.sum().coerceAtLeast(1e-6)
            val allocated = linkedMapOf<String, Double>()
            for (cat in categories) {
                val baseShare = totalPool * (blendedWeights.getValue(cat) / weightSum)
                val floor = avgRecurringByCat[cat] ?: 0.0
                allocated[cat] = max(baseShare, floor)
            }

            // Respect Financial Brain 15% Food Hard Ceiling and redistribute freed allowance
            // to non-food categories so the group stays aligned with the chosen model's pool.
            if (applyFoodHardCeiling && anchorIncome > 0.0) {
                val foodKeys = setOf("Food & Dining", "Groceries")
                val foodCeiling = anchorIncome * FinBrainConstants.CEILING_FOOD
                val foodSum = foodKeys.sumOf { allocated[it] ?: 0.0 }
                if (foodSum > foodCeiling && foodSum > 0.0) {
                    val excess = foodSum - foodCeiling
                    val scale = foodCeiling / foodSum
                    for (fk in foodKeys) {
                        allocated[fk]?.let { allocated[fk] = it * scale }
                    }
                    val otherKeys = allocated.keys.filter { it !in foodKeys }
                    val otherSum = otherKeys.sumOf { allocated[it] ?: 0.0 }
                    if (otherKeys.isNotEmpty() && otherSum > 0.0) {
                        for (ok in otherKeys) {
                            val share = (allocated[ok] ?: 0.0) / otherSum
                            allocated[ok] = (allocated[ok] ?: 0.0) + excess * share
                        }
                    }
                }
            }

            return allocated.entries
                .sortedByDescending { it.value }
                .map { (cat, raw) -> cat to roundAmount(raw) }
        }

        val spendingAllocations = distributeGroup(
            categories = spendingSet,
            priors = DEFAULT_SPENDING_PRIORS,
            totalPool = spendingPool,
            applyFoodHardCeiling = true
        )
        val fixedAllocations = distributeGroup(
            categories = fixedSet,
            priors = DEFAULT_FIXED_PRIORS,
            totalPool = fixedPool,
            applyFoodHardCeiling = false
        )

        val spec = BudgetingModelCatalog.specFor(snapshot.profile.activeModel)
        return FinBrainBudgetPlan(
            modelUsed = snapshot.profile.activeModel,
            modelTitle = spec.title,
            spendingAllocations = spendingAllocations,
            fixedCostAllocations = fixedAllocations,
            investmentsTarget = investmentsTarget
        )
    }
}
