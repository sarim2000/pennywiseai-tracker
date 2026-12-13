package com.pennywiseai.tracker.domain.finbrain

import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.ceil

/**
 * Core pure-Kotlin Financial Brain orchestrator:
 * - Zero-filled continuous monthly timeline + trailing 24-month baseline
 * - Recurring vs one-time spike separation (one-time splurges stay debited in Wants Wallet
 *   without permanently distorting ongoing monthly forecasts)
 * - CapEx / Sinking-Fund monthly depreciation reserves & upcoming unpaid bills protection
 * - Wealth Compass (100 - Age equity split & 25x-30x FIRE milestones with 10% step-up SIP)
 */
object FinancialBrainEngine {

    fun evaluate(
        transactions: List<NormalizedTransaction>,
        profile: FinBrainProfile,
        currencyCode: String,
        inrPerCurrencyUnit: Double,
        countCreditCardAsExpense: Boolean,
        asOfDate: LocalDate = LocalDate.now(),
        upcomingBillsRemainingThisMonth: Double = 0.0,
        upcomingBillItems: List<UpcomingBillItem> = emptyList()
    ): FinBrainSnapshot {
        val rawMonthly = TransactionClassifier.aggregateByMonth(
            transactions = transactions,
            countCreditCardAsExpense = countCreditCardAsExpense,
            ceilingMapping = profile.ceilingMapping
        )

        val currentMonth = YearMonth.from(asOfDate)
        val latestTxnDate = transactions.maxOfOrNull { it.date }
        val timeline = buildContinuousTimeline(
            rawMonthly = rawMonthly,
            currentMonth = currentMonth
        )

        val baseline = computeTrailingBaseline(
            timeline = timeline,
            currentMonth = currentMonth,
            latestTxnDate = latestTxnDate
        )

        val monthlySinkingNeeds = profile.sinkingFunds
            .filter { it.bucket == ExpenseBucket.NEEDS }
            .sumOf { it.monthlyContribution }
        val monthlySinkingWants = profile.sinkingFunds
            .filter { it.bucket == ExpenseBucket.WANTS }
            .sumOf { it.monthlyContribution }

        val walletHistory = simulateWantsWalletHistory(
            timeline = timeline,
            profile = profile,
            inrPerCurrencyUnit = inrPerCurrencyUnit,
            asOfDate = asOfDate
        )

        val activeAge = profile.ageAt(asOfDate)
        val activeRatios = BudgetingModelCatalog.resolveRatios(
            modelId = profile.activeModel,
            age = activeAge,
            monthlyNetIncomeInr = baseline.avgIncome * inrPerCurrencyUnit,
            cityTier = profile.cityTier,
            cityColi = profile.cityCostSnapshot?.costOfLivingIndex
        )

        val baseNeedsTarget = baseline.avgIncome * activeRatios.needsRatio
        val baseWantsTarget = baseline.avgIncome * activeRatios.wantsRatio
        val baseInvestmentsTarget = baseline.avgIncome * activeRatios.investmentsRatio

        val effectiveNeedsObligation = baseline.avgNeeds + monthlySinkingNeeds
        val (effectiveWants50, effectiveWants70) = computeEffectiveWants(
            baseNeeds = baseNeedsTarget,
            baseWants = baseWantsTarget,
            actualNeeds = effectiveNeedsObligation
        )

        val committedWantsTotal = baseline.avgWants + monthlySinkingWants
        val netAccrual50 = effectiveWants50 - committedWantsTotal
        val netAccrual70 = effectiveWants70 - committedWantsTotal

        val liquidCash = (profile.liquidCash ?: 0.0).coerceAtLeast(0.0)
        val safeUpcomingBills = upcomingBillsRemainingThisMonth.coerceAtLeast(0.0)
        val spendableLiquidCash = (liquidCash - safeUpcomingBills).coerceAtLeast(0.0)

        val health = evaluateHealthChecks(
            baseline = baseline,
            effectiveMonthlyNeeds = effectiveNeedsObligation,
            liquidCash = spendableLiquidCash,
            cityTier = profile.cityTier,
            effectiveWantsAllowance = effectiveWants50
        )

        val idleCash = computeIdleCash(
            avgIncome = baseline.avgIncome,
            effectiveMonthlyNeeds = effectiveNeedsObligation,
            liquidCash = liquidCash,
            currentWantsWallet = walletHistory.currentWallet,
            upcomingBillsRemaining = safeUpcomingBills,
            inrPerCurrencyUnit = inrPerCurrencyUnit
        )

        val debtRecovery = if (walletHistory.currentWallet < -0.01) {
            buildDebtRecoveryPlan(
                walletHistory = walletHistory,
                netAccrual50 = netAccrual50,
                netAccrual70 = netAccrual70,
                effectiveWants70 = effectiveWants70,
                currentMonth = currentMonth
            )
        } else {
            null
        }

        val currentMonthAggregate = rawMonthly[currentMonth] ?: MonthlyAggregate(currentMonth)
        val wealthCompass = computeWealthCompass(
            age = activeAge,
            avgMonthlyNeeds = effectiveNeedsObligation,
            avgMonthlyWants = baseline.avgWants + monthlySinkingWants,
            avgMonthlyInvestments = baseline.avgInvestments,
            baseInvestmentsTarget = baseInvestmentsTarget
        )

        return FinBrainSnapshot(
            asOfDate = asOfDate,
            currencyCode = currencyCode,
            inrPerCurrencyUnit = inrPerCurrencyUnit,
            profile = profile,
            baseline = baseline,
            activeRatios = activeRatios,
            baseNeedsTarget = baseNeedsTarget,
            baseWantsTarget = baseWantsTarget,
            baseInvestmentsTarget = baseInvestmentsTarget,
            effectiveWants50 = effectiveWants50,
            effectiveWants70 = effectiveWants70,
            netAccrual50 = netAccrual50,
            netAccrual70 = netAccrual70,
            walletHistory = walletHistory,
            health = health,
            idleCash = idleCash,
            debtRecovery = debtRecovery,
            currentMonthAggregate = currentMonthAggregate,
            upcomingBillsRemainingThisMonth = safeUpcomingBills,
            upcomingBillItems = upcomingBillItems,
            monthlySinkingNeeds = monthlySinkingNeeds,
            monthlySinkingWants = monthlySinkingWants,
            wealthCompass = wealthCompass
        )
    }

    internal fun buildContinuousTimeline(
        rawMonthly: Map<YearMonth, MonthlyAggregate>,
        currentMonth: YearMonth
    ): List<MonthlyAggregate> {
        if (rawMonthly.isEmpty()) {
            return listOf(MonthlyAggregate(currentMonth))
        }
        val firstMonth = minOf(rawMonthly.keys.first(), currentMonth)
        val lastMonth = maxOf(rawMonthly.keys.last(), currentMonth)
        val result = mutableListOf<MonthlyAggregate>()
        var cursor = firstMonth
        while (!cursor.isAfter(lastMonth)) {
            result += rawMonthly[cursor] ?: MonthlyAggregate(cursor)
            cursor = cursor.plusMonths(1)
        }
        return result
    }

    internal fun computeTrailingBaseline(
        timeline: List<MonthlyAggregate>,
        currentMonth: YearMonth,
        latestTxnDate: LocalDate?
    ): BaselineMetrics {
        if (timeline.isEmpty()) {
            return BaselineMetrics(0, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }

        val excludeCurrentPartial = timeline.size >= 2 &&
            timeline.last().month == currentMonth &&
            (latestTxnDate == null ||
                YearMonth.from(latestTxnDate) < currentMonth ||
                latestTxnDate.dayOfMonth < 28)

        val eligible = if (excludeCurrentPartial) timeline.dropLast(1) else timeline
        val window = eligible.takeLast(FinBrainConstants.TRAILING_MONTHS_BASELINE)
        val count = window.size.coerceAtLeast(1)

        val avgIncome = window.sumOf { it.income } / count
        val rawAvgNeeds = window.sumOf { it.needs } / count
        val rawAvgWants = window.sumOf { it.wants } / count
        val avgRecurringNeeds = window.sumOf { it.recurringNeeds } / count
        val avgRecurringWants = window.sumOf { it.recurringWants } / count

        val needsSpikeReduction = computeIsolatedSpikeAverage(
            windowSize = window.size,
            avgIncome = avgIncome,
            perMonthNonRecurringAmounts = window.map { it.nonRecurringNeedAmounts }
        )
        val wantsSpikeReduction = computeIsolatedSpikeAverage(
            windowSize = window.size,
            avgIncome = avgIncome,
            perMonthNonRecurringAmounts = window.map { it.nonRecurringWantAmounts }
        )

        val effectiveAvgNeeds = (rawAvgNeeds - needsSpikeReduction).coerceAtLeast(0.0)
        val effectiveAvgWants = (rawAvgWants - wantsSpikeReduction).coerceAtLeast(0.0)

        return BaselineMetrics(
            windowMonths = window.size,
            excludedPartialCurrentMonth = excludeCurrentPartial,
            avgIncome = avgIncome,
            avgNeeds = effectiveAvgNeeds,
            avgWants = effectiveAvgWants,
            avgInvestments = window.sumOf { it.investments } / count,
            avgFood = window.sumOf { it.food } / count,
            avgHousing = window.sumOf { it.housing } / count,
            avgDebtEmi = window.sumOf { it.debtEmi } / count,
            avgRecurringNeeds = avgRecurringNeeds,
            avgOneTimeNeeds = (effectiveAvgNeeds - avgRecurringNeeds).coerceAtLeast(0.0),
            avgRecurringWants = avgRecurringWants,
            avgOneTimeWants = (effectiveAvgWants - avgRecurringWants).coerceAtLeast(0.0),
            smoothedOneTimeNeedsSpikes = needsSpikeReduction,
            smoothedOneTimeWantsSpikes = wantsSpikeReduction,
            timelineIncomes = window.map { it.income }
        )
    }

    /**
     * Separates rare isolated one-time big purchases (e.g., an annual vacation or laptop) from the
     * ongoing monthly baseline when >= 4 completed months exist, so one-time spikes don't
     * permanently inflate monthly averages while routine non-recurring bills remain unaffected.
     */
    private fun computeIsolatedSpikeAverage(
        windowSize: Int,
        avgIncome: Double,
        perMonthNonRecurringAmounts: List<List<Double>>
    ): Double {
        if (windowSize < 4 || avgIncome <= 0.0) return 0.0
        val monthTotals = perMonthNonRecurringAmounts.map { it.sum() }.sorted()
        val medianNonRec = monthTotals[monthTotals.size / 2]
        val spikeFloor = maxOf(avgIncome * 0.35, medianNonRec * 2.5)
        val monthsWithLargeTx = perMonthNonRecurringAmounts.count { amounts ->
            amounts.any { it > spikeFloor }
        }
        // Only treat as one-time spikes when they happen infrequently (<= 25% of months).
        if (monthsWithLargeTx == 0 || monthsWithLargeTx * 4 > windowSize) return 0.0

        val totalSpikeAmount = perMonthNonRecurringAmounts.sumOf { amounts ->
            amounts.filter { it > spikeFloor }.sum()
        }
        return totalSpikeAmount / windowSize
    }

    internal fun simulateWantsWalletHistory(
        timeline: List<MonthlyAggregate>,
        profile: FinBrainProfile,
        inrPerCurrencyUnit: Double,
        asOfDate: LocalDate,
        monthlySinkingNeedsInr: Double = 0.0,
        monthlySinkingWantsInr: Double = 0.0
    ): WantsWalletHistory {
        var wallet = 0.0
        var deepestDebt = 0.0
        var deepestDebtMonth: YearMonth? = null
        var monthsInDebt = 0
        var lastDebtClearedMonth: YearMonth? = null
        var boost70MonthsUsed = 0
        var totalSwept = 0.0
        var latestWalletCap = 0.0

        val rollingIncomes = ArrayDeque<Double>(12)
        val rollingBaseWants = ArrayDeque<Double>(12)
        val timelineSoFarInr = mutableListOf<Double>()
        val steps = mutableListOf<MonthlyWalletStep>()
        val allWantDrivers = mutableListOf<WantDriver>()
        val latestYear = asOfDate.year
        val currentAge = profile.ageAt(asOfDate)

        for (m in timeline) {
            rollingIncomes.addLast(m.income)
            if (rollingIncomes.size > 12) rollingIncomes.removeFirst()
            val rolling12AvgIncome = rollingIncomes.average()
            timelineSoFarInr += m.income * inrPerCurrencyUnit

            val historicalAge = (currentAge - (latestYear - m.month.year)).coerceAtLeast(18)
            val ratios = BudgetingModelCatalog.resolveRatios(
                modelId = profile.activeModel,
                age = historicalAge,
                monthlyNetIncomeInr = rolling12AvgIncome * inrPerCurrencyUnit,
                cityTier = profile.cityTier,
                cityColi = profile.cityCostSnapshot?.costOfLivingIndex
            )

            val baseNeeds = m.income * ratios.needsRatio
            val baseWants = m.income * ratios.wantsRatio
            val baseInv = m.income * ratios.investmentsRatio

            rollingBaseWants.addLast(baseWants)
            if (rollingBaseWants.size > 12) rollingBaseWants.removeFirst()
            val rolling12AvgBaseWants = rollingBaseWants.average()
            val walletCap = FinBrainConstants.POSITIVE_WANTS_ROLLOVER_CAP_MONTHS * rolling12AvgBaseWants
            latestWalletCap = walletCap

            val previousWallet = wallet
            var usedBoost = false
            var effectiveWantsActual: Double
            val effectiveWantsNormal: Double

            if (m.needs <= baseNeeds) {
                val undershoot = baseNeeds - m.needs
                val normalWants = baseWants + 0.50 * undershoot
                effectiveWantsNormal = normalWants

                val normalEnding = wallet + (normalWants - m.wants)
                if (normalEnding < 0.0 && undershoot > 0.0) {
                    val shortfall = -normalEnding
                    val extraNeeded = minOf(0.20 * undershoot, shortfall)
                    effectiveWantsActual = normalWants + extraNeeded
                    if (extraNeeded > 0.01) {
                        usedBoost = true
                        boost70MonthsUsed++
                    }
                } else {
                    effectiveWantsActual = normalWants
                }
                wallet += (effectiveWantsActual - m.wants)
            } else {
                val overshoot = m.needs - baseNeeds
                val wantsReduction = minOf(baseWants, overshoot)
                val remainingOvershoot = overshoot - wantsReduction
                effectiveWantsNormal = baseWants - wantsReduction
                effectiveWantsActual = effectiveWantsNormal

                // Excess beyond Wants allowance cuts into Investments target first,
                // and any cash shock above income deducts directly from the Wants Wallet.
                val invReduction = minOf(baseInv, remainingOvershoot)
                val unfundedCashShock = (remainingOvershoot - invReduction).coerceAtLeast(0.0)
                wallet += (effectiveWantsActual - m.wants - unfundedCashShock)
            }

            var sweptThisMonth = 0.0
            if (walletCap > 0.0 && wallet > walletCap) {
                sweptThisMonth = wallet - walletCap
                wallet = walletCap
                totalSwept += sweptThisMonth
            } else if (walletCap <= 0.0 && wallet > 0.0) {
                sweptThisMonth = wallet
                wallet = 0.0
                totalSwept += sweptThisMonth
            }

            if (wallet < -0.01) {
                monthsInDebt++
                if (wallet < deepestDebt) {
                    deepestDebt = wallet
                    deepestDebtMonth = m.month
                }
            } else if (previousWallet < -0.01) {
                lastDebtClearedMonth = m.month
            }

            allWantDrivers += m.wantsTransactions
            steps += MonthlyWalletStep(
                month = m.month,
                ratios = ratios,
                baseNeeds = baseNeeds,
                baseWants = baseWants,
                baseInvestments = baseInv,
                effectiveWantsNormal = effectiveWantsNormal,
                effectiveWantsActual = effectiveWantsActual,
                usedBoost70 = usedBoost,
                endingWallet = wallet,
                sweptToInvestments = sweptThisMonth
            )
        }

        return WantsWalletHistory(
            currentWallet = wallet,
            currentWalletCap = latestWalletCap,
            deepestDebtAmount = if (deepestDebt < 0.0) -deepestDebt else 0.0,
            deepestDebtMonth = deepestDebtMonth,
            monthsInDebt = monthsInDebt,
            lastDebtClearedMonth = lastDebtClearedMonth,
            boost70MonthsUsed = boost70MonthsUsed,
            totalSweptToInvestments = totalSwept,
            topWantDrivers = allWantDrivers.sortedByDescending { it.amount }.take(10),
            monthlySteps = steps
        )
    }

    internal fun computeEffectiveWants(
        baseNeeds: Double,
        baseWants: Double,
        actualNeeds: Double
    ): Pair<Double, Double> {
        return if (actualNeeds <= baseNeeds) {
            val undershoot = baseNeeds - actualNeeds
            (baseWants + 0.50 * undershoot) to (baseWants + 0.70 * undershoot)
        } else {
            val overshoot = actualNeeds - baseNeeds
            val reduced = (baseWants - overshoot).coerceAtLeast(0.0)
            reduced to reduced
        }
    }

    internal fun evaluateHealthChecks(
        baseline: BaselineMetrics,
        effectiveMonthlyNeeds: Double = baseline.avgNeeds,
        liquidCash: Double,
        cityTier: CityTier,
        effectiveWantsAllowance: Double
    ): HealthCheckReport {
        val income = baseline.avgIncome
        val fixedRatio = if (income > 0.0) effectiveMonthlyNeeds / income else if (effectiveMonthlyNeeds > 0.0) 1.0 else 0.0
        val fixedSeverity = when {
            fixedRatio > FinBrainConstants.FIXED_COST_WARNING_MAX -> HealthSeverity.CRITICAL
            fixedRatio > FinBrainConstants.FIXED_COST_HEALTHY_MAX -> HealthSeverity.WARNING
            else -> HealthSeverity.HEALTHY
        }

        val surplusRate = if (income > 0.0) (income - effectiveMonthlyNeeds - baseline.avgWants) / income else 0.0
        val surplusSeverity = when {
            surplusRate < FinBrainConstants.SURPLUS_WARNING_MIN -> HealthSeverity.CRITICAL
            surplusRate < FinBrainConstants.SURPLUS_HEALTHY_MIN -> HealthSeverity.WARNING
            else -> HealthSeverity.HEALTHY
        }

        val requiredEF = FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS * effectiveMonthlyNeeds
        val runwayMonths = when {
            effectiveMonthlyNeeds > 0.0 -> liquidCash / effectiveMonthlyNeeds
            liquidCash > 0.0 -> FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS
            else -> 0.0
        }
        val runwaySeverity = when {
            runwayMonths < FinBrainConstants.EMERGENCY_RUNWAY_CRITICAL_MONTHS -> HealthSeverity.CRITICAL
            runwayMonths < FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS -> HealthSeverity.WARNING
            else -> HealthSeverity.HEALTHY
        }

        return HealthCheckReport(
            fixedCostRatio = fixedRatio,
            fixedCostSeverity = fixedSeverity,
            surplusRate = surplusRate,
            surplusSeverity = surplusSeverity,
            emergencyRunwayMonths = runwayMonths,
            emergencyRunwaySeverity = runwaySeverity,
            requiredEmergencyFund = requiredEF,
            ceilings = emptyList()
        )
    }

    internal fun computeIdleCash(
        avgIncome: Double,
        effectiveMonthlyNeeds: Double,
        liquidCash: Double,
        currentWantsWallet: Double,
        upcomingBillsRemaining: Double = 0.0,
        inrPerCurrencyUnit: Double
    ): IdleCashReport {
        val reservedCash = (FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS * effectiveMonthlyNeeds) +
            currentWantsWallet.coerceAtLeast(0.0) +
            upcomingBillsRemaining.coerceAtLeast(0.0)
        val idleCash = (liquidCash - reservedCash).coerceAtLeast(0.0)
        val floorInWorkingCurrency = if (inrPerCurrencyUnit > 0.0) {
            FinBrainConstants.IDLE_CASH_FLOOR_INR / inrPerCurrencyUnit
        } else {
            FinBrainConstants.IDLE_CASH_FLOOR_INR
        }
        val threshold = maxOf(floorInWorkingCurrency, FinBrainConstants.IDLE_CASH_INCOME_RATIO * avgIncome)
        return IdleCashReport(
            reservedCash = reservedCash,
            idleCash = idleCash,
            thresholdAmount = threshold,
            shouldAlert = idleCash >= threshold
        )
    }

    private fun computeWealthCompass(
        age: Int,
        avgMonthlyNeeds: Double,
        avgMonthlyWants: Double,
        avgMonthlyInvestments: Double,
        baseInvestmentsTarget: Double
    ): WealthCompassReport {
        val equityPct = (100 - age).coerceIn(10, 85)
        val debtPct = 100 - equityPct
        val annualExpenses = (avgMonthlyNeeds + avgMonthlyWants).coerceAtLeast(0.0) * 12.0
        val fire25x = annualExpenses * 25.0
        val fire30x = annualExpenses * 30.0
        val monthlyInvest = maxOf(avgMonthlyInvestments, baseInvestmentsTarget).coerceAtLeast(0.0)

        fun yearsToReach(target: Double, initialMonthlySip: Double, annualStepUp: Double): Int? {
            if (target <= 0.0 || initialMonthlySip <= 0.0) return null
            // Conservative 7% real return (~11% nominal minus 4% inflation).
            val monthlyRealRate = 0.07 / 12.0
            var corpus = 0.0
            var monthlySip = initialMonthlySip
            for (year in 1..60) {
                repeat(12) {
                    corpus = (corpus + monthlySip) * (1.0 + monthlyRealRate)
                }
                if (corpus >= target) return year
                monthlySip *= (1.0 + annualStepUp)
            }
            return null
        }

        return WealthCompassReport(
            ageUsed = age,
            equityPct = equityPct,
            debtPct = debtPct,
            annualExpenses = annualExpenses,
            fireTarget25x = fire25x,
            fireTarget30x = fire30x,
            currentMonthlyInvest = monthlyInvest,
            flatSipYearsTo25x = yearsToReach(fire25x, monthlyInvest, annualStepUp = 0.0),
            stepUp10SipYearsTo25x = yearsToReach(fire25x, monthlyInvest, annualStepUp = 0.10)
        )
    }

    fun computeDebtPaydownCap(
        debtAmount: Double,
        effectiveWants70: Double,
        targetMonths: Int
    ): Double {
        val months = targetMonths.coerceAtLeast(1)
        return (effectiveWants70 - (debtAmount / months.toDouble())).coerceAtLeast(0.0)
    }

    private fun buildDebtRecoveryPlan(
        walletHistory: WantsWalletHistory,
        netAccrual50: Double,
        netAccrual70: Double,
        effectiveWants70: Double,
        currentMonth: YearMonth
    ): DebtRecoveryPlan {
        val debt = (-walletHistory.currentWallet).coerceAtLeast(0.0)
        val months50 = if (netAccrual50 > 0.0) ceil(debt / netAccrual50).toInt() else null
        val months70 = if (netAccrual70 > 0.0) ceil(debt / netAccrual70).toInt() else null
        val defaultMonths = 12
        return DebtRecoveryPlan(
            debtAmount = debt,
            deepestDebtAmount = walletHistory.deepestDebtAmount,
            deepestDebtMonth = walletHistory.deepestDebtMonth,
            monthsAtNormal50 = months50,
            monthsAtAccelerated70 = months70,
            projectedClearMonth50 = months50?.let { currentMonth.plusMonths(it.toLong()) },
            projectedClearMonth70 = months70?.let { currentMonth.plusMonths(it.toLong()) },
            topDrivers = walletHistory.topWantDrivers,
            defaultPaydownMonths = defaultMonths,
            recommendedMonthlyWantsCap = computeDebtPaydownCap(debt, effectiveWants70, defaultMonths)
        )
    }
}
