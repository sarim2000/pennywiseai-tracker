package com.pennywiseai.tracker.domain.finbrain

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth

/** Hardcoded algorithmic guardrails — intentionally not user-editable. */
object FinBrainConstants {
    const val TRAILING_MONTHS_BASELINE: Int = 24
    const val EMERGENCY_RUNWAY_TARGET_MONTHS: Double = 7.0
    const val EMERGENCY_RUNWAY_CRITICAL_MONTHS: Double = 3.0
    const val POSITIVE_WANTS_ROLLOVER_CAP_MONTHS: Int = 30
    const val IDLE_CASH_FLOOR_INR: Double = 10_000.0
    const val IDLE_CASH_INCOME_RATIO: Double = 0.15

    const val FIXED_COST_HEALTHY_MAX: Double = 0.55
    const val FIXED_COST_WARNING_MAX: Double = 0.65
    const val SURPLUS_HEALTHY_MIN: Double = 0.20
    const val SURPLUS_WARNING_MIN: Double = 0.10

    const val CEILING_HOUSING_STANDARD: Double = 0.30
    const val CEILING_HOUSING_TIER1: Double = 0.35
    const val CEILING_DEBT_EMI: Double = 0.36
    const val CEILING_FOOD: Double = 0.15
    const val CEILING_WANTS: Double = 0.30
}

enum class BudgetingModelId {
    AUTO_ADAPTIVE,
    FIRE_50_20_30,
    SIXTY_PCT_SOLUTION_60_20_20,
    CONSCIOUS_SPENDING_55_25_20,
    BALANCED_50_30_20
}

@Serializable
enum class ExpenseBucket {
    NEEDS,
    WANTS
}

@Serializable
data class SinkingFundItem(
    val id: String,
    val name: String,
    val replacementCost: Double,
    val lifespanMonths: Int,
    val bucket: ExpenseBucket = ExpenseBucket.WANTS
) {
    val monthlyContribution: Double
        get() = if (lifespanMonths > 0) replacementCost.coerceAtLeast(0.0) / lifespanMonths else 0.0
}

enum class CityTier(val level: Int) {
    TIER_1(1),
    TIER_2(2),
    TIER_3(3);

    companion object {
        fun fromLevel(level: Int): CityTier = when (level) {
            1 -> TIER_1
            3 -> TIER_3
            else -> TIER_2
        }
    }
}

enum class CityCostSource {
    BUNDLED,
    NUMBEO_LIVE,
    MANUAL
}

data class CityCostSnapshot(
    val cityName: String,
    val country: String,
    val tier: CityTier,
    val costOfLivingIndex: Double? = null,
    val rentIndex: Double? = null,
    val groceriesIndex: Double? = null,
    val restaurantIndex: Double? = null,
    val source: CityCostSource = CityCostSource.BUNDLED,
    val updatedAtEpochMs: Long = 0L
)

data class CeilingCategoryMapping(
    val housingCategories: Set<String> = emptySet(),
    val debtEmiCategories: Set<String> = emptySet()
)

data class AlertToggles(
    val criticalEnabled: Boolean = true,
    val midMonthEnabled: Boolean = true,
    val idleCashEnabled: Boolean = true,
    val positiveEnabled: Boolean = true,
    val scorecardEnabled: Boolean = true
)

data class FinBrainProfile(
    val enabled: Boolean = false,
    val onlineEnrichmentEnabled: Boolean = true,
    val birthdate: LocalDate? = null,
    val cityName: String? = null,
    val cityCountry: String? = null,
    val cityTier: CityTier = CityTier.TIER_2,
    val isManualTier: Boolean = false,
    val cityCostSnapshot: CityCostSnapshot? = null,
    val liquidCash: Double? = null,
    val liquidCashUpdatedAtEpochMs: Long? = null,
    val activeModel: BudgetingModelId = BudgetingModelId.AUTO_ADAPTIVE,
    val ceilingMapping: CeilingCategoryMapping = CeilingCategoryMapping(),
    val alerts: AlertToggles = AlertToggles(),
    val sinkingFunds: List<SinkingFundItem> = emptyList()
) {
    val isProfileComplete: Boolean
        get() = birthdate != null && liquidCash != null && (isManualTier || !cityName.isNullOrBlank())

    fun ageAt(date: LocalDate): Int {
        val dob = birthdate ?: return 27
        var age = date.year - dob.year
        if (date.dayOfYear < dob.dayOfYear) age -= 1
        return age.coerceAtLeast(18)
    }
}

enum class NormalizedTxnType {
    INCOME,
    EXPENSE,
    CREDIT,
    TRANSFER,
    INVESTMENT
}

data class NormalizedSplit(
    val category: String,
    val builtinKey: String? = null,
    val parentCategory: String? = null,
    val parentBuiltinKey: String? = null,
    val amount: Double
)

data class NormalizedTransaction(
    val id: Long,
    val amount: Double,
    val merchantName: String,
    val description: String? = null,
    val category: String,
    val categoryBuiltinKey: String? = null,
    val parentCategory: String? = null,
    val parentBuiltinKey: String? = null,
    val categoryDefaultTag: String? = null,
    val type: NormalizedTxnType,
    val date: LocalDate,
    val tags: Set<String> = emptySet(),
    val splits: List<NormalizedSplit> = emptyList(),
    val linkedExpenseOffset: Double = 0.0,
    val linkedIncomeOffset: Double = 0.0,
    val deductSpent: Boolean = false,
    val isLoanAccount: Boolean = false,
    val isInvestmentCategory: Boolean = false,
    val isRecurring: Boolean = false
)

data class WantDriver(
    val transactionId: Long,
    val merchantName: String,
    val category: String,
    val date: LocalDate,
    val amount: Double
)

data class MonthlyAggregate(
    val month: YearMonth,
    val income: Double = 0.0,
    val needs: Double = 0.0,
    val wants: Double = 0.0,
    val investments: Double = 0.0,
    val food: Double = 0.0,
    val housing: Double = 0.0,
    val debtEmi: Double = 0.0,
    val wantsTransactions: List<WantDriver> = emptyList(),
    val recurringNeeds: Double = 0.0,
    val recurringWants: Double = 0.0,
    val nonRecurringNeedAmounts: List<Double> = emptyList(),
    val nonRecurringWantAmounts: List<Double> = emptyList()
)

data class RatioAdjustment(
    val label: String,
    val needsDelta: Double,
    val wantsDelta: Double,
    val investmentsDelta: Double
)

data class RatioBreakdown(
    val needsRatio: Double,
    val wantsRatio: Double,
    val investmentsRatio: Double,
    val ageUsed: Int? = null,
    val incomeBandLabel: String? = null,
    val cityTierUsed: CityTier? = null,
    val adjustments: List<RatioAdjustment> = emptyList()
)

data class MonthlyWalletStep(
    val month: YearMonth,
    val ratios: RatioBreakdown,
    val baseNeeds: Double,
    val baseWants: Double,
    val baseInvestments: Double,
    val effectiveWantsNormal: Double,
    val effectiveWantsActual: Double,
    val usedBoost70: Boolean,
    val endingWallet: Double,
    val sweptToInvestments: Double
)

data class WantsWalletHistory(
    val currentWallet: Double,
    val currentWalletCap: Double,
    val deepestDebtAmount: Double,
    val deepestDebtMonth: YearMonth?,
    val monthsInDebt: Int,
    val lastDebtClearedMonth: YearMonth?,
    val boost70MonthsUsed: Int,
    val totalSweptToInvestments: Double,
    val topWantDrivers: List<WantDriver>,
    val monthlySteps: List<MonthlyWalletStep>
)

enum class HealthSeverity {
    HEALTHY,
    WARNING,
    CRITICAL
}

data class CeilingCheck(
    val key: String,
    val label: String,
    val actualAmount: Double,
    val actualRatio: Double,
    val ceilingRatio: Double,
    val isBreached: Boolean
)

data class HealthCheckReport(
    val fixedCostRatio: Double,
    val fixedCostSeverity: HealthSeverity,
    val surplusRate: Double,
    val surplusSeverity: HealthSeverity,
    val emergencyRunwayMonths: Double,
    val emergencyRunwaySeverity: HealthSeverity,
    val requiredEmergencyFund: Double,
    val ceilings: List<CeilingCheck>
)

data class BaselineMetrics(
    val windowMonths: Int,
    val excludedPartialCurrentMonth: Boolean,
    val avgIncome: Double,
    val avgNeeds: Double,
    val avgWants: Double,
    val avgInvestments: Double,
    val avgFood: Double,
    val avgHousing: Double,
    val avgDebtEmi: Double,
    val avgRecurringNeeds: Double = 0.0,
    val avgOneTimeNeeds: Double = 0.0,
    val avgRecurringWants: Double = 0.0,
    val avgOneTimeWants: Double = 0.0,
    val smoothedOneTimeNeedsSpikes: Double = 0.0,
    val smoothedOneTimeWantsSpikes: Double = 0.0,
    val timelineIncomes: List<Double> = emptyList()
)

data class UpcomingBillItem(
    val name: String,
    val amount: Double,
    val dueDate: LocalDate
)

data class IdleCashReport(
    val reservedCash: Double,
    val idleCash: Double,
    val thresholdAmount: Double,
    val shouldAlert: Boolean
)

data class DebtRecoveryPlan(
    val debtAmount: Double,
    val deepestDebtAmount: Double,
    val deepestDebtMonth: YearMonth?,
    val monthsAtNormal50: Int?,
    val monthsAtAccelerated70: Int?,
    val projectedClearMonth50: YearMonth?,
    val projectedClearMonth70: YearMonth?,
    val topDrivers: List<WantDriver>,
    val defaultPaydownMonths: Int = 12,
    val recommendedMonthlyWantsCap: Double
)

enum class PurchaseKind {
    WANT_GENERAL,
    VEHICLE,
    HOME,
    ESSENTIAL_NEED
}

data class RuleCheckLine(
    val label: String,
    val passed: Boolean,
    val detail: String
)

data class SpecializedPurchaseAdvice(
    val kind: PurchaseKind,
    val headline: String,
    val summary: String,
    val checks: List<RuleCheckLine> = emptyList(),
    val maxSafeBudget: Double? = null,
    val isSafeNow: Boolean
)

data class WealthCompassReport(
    val ageUsed: Int,
    val equityPct: Int,
    val debtPct: Int,
    val annualExpenses: Double,
    val fireTarget25x: Double,
    val fireTarget30x: Double,
    val currentMonthlyInvest: Double,
    val flatSipYearsTo25x: Int?,
    val stepUp10SipYearsTo25x: Int?
)

enum class EligibilityStatus {
    ELIGIBLE_NOW,
    WAIT,
    BLOCKED
}

enum class EligibilityBottleneck {
    NONE,
    WANTS_WALLET,
    CASH_RUNWAY,
    BOTH,
    BLOCKED_NO_SURPLUS
}

data class GateBreakdown(
    val shortfall: Double,
    val waitMonthsNormal: Int?,
    val waitMonthsStretched: Int?,
    val rebuildMonthsNormal: Int? = null,
    val rebuildMonthsStretched: Int? = null,
    val cashAccumMonthsNormal: Int? = null,
    val cashAccumMonthsStretched: Int? = null
)

data class EligibilityResult(
    val purchaseAmount: Double,
    val status: EligibilityStatus,
    val bottleneck: EligibilityBottleneck,
    val gateA: GateBreakdown,
    val gateB: GateBreakdown,
    val finalWaitMonthsNormal: Int?,
    val finalWaitMonthsStretched: Int?,
    val unlockMonthNormal: YearMonth?,
    val unlockMonthStretched: YearMonth?,
    val exceedsWalletCap: Boolean,
    val currentWalletCap: Double,
    val minimumMonthlyWantsCutToUnblock: Double?,
    val purchaseKind: PurchaseKind = PurchaseKind.WANT_GENERAL,
    val workDaysCost: Double? = null,
    val specializedAdvice: SpecializedPurchaseAdvice? = null
)

data class WhatIfParams(
    val purchaseAmount: Double,
    val useAccelerated70: Boolean = false,
    val monthlyWantsCut: Double = 0.0,
    val targetMonths: Int? = null,
    val purchaseKind: PurchaseKind = PurchaseKind.WANT_GENERAL
)

data class WhatIfResult(
    val adjustedEligibility: EligibilityResult,
    val activeWaitMonths: Int?,
    val activeUnlockMonth: YearMonth?,
    val monthsSavedVsNormal: Int?,
    val monthlyInvestmentTradeOff: Double,
    val requiredCutForTargetMonths: Double?,
    val extraCashNeededForTargetMonths: Double?,
    val minEffectiveTargetMonths: Int? = null,
    val minTargetMonthsEffectReason: String? = null
)

data class FinBrainSnapshot(
    val asOfDate: LocalDate,
    val currencyCode: String,
    val inrPerCurrencyUnit: Double,
    val profile: FinBrainProfile,
    val baseline: BaselineMetrics,
    val activeRatios: RatioBreakdown,
    val baseNeedsTarget: Double,
    val baseWantsTarget: Double,
    val baseInvestmentsTarget: Double,
    val effectiveWants50: Double,
    val effectiveWants70: Double,
    val netAccrual50: Double,
    val netAccrual70: Double,
    val walletHistory: WantsWalletHistory,
    val health: HealthCheckReport,
    val idleCash: IdleCashReport,
    val debtRecovery: DebtRecoveryPlan?,
    val currentMonthAggregate: MonthlyAggregate,
    val upcomingBillsRemainingThisMonth: Double = 0.0,
    val upcomingBillItems: List<UpcomingBillItem> = emptyList(),
    val monthlySinkingNeeds: Double = 0.0,
    val monthlySinkingWants: Double = 0.0,
    val wealthCompass: WealthCompassReport? = null
)
