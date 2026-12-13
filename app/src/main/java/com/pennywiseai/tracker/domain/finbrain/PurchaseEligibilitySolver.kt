package com.pennywiseai.tracker.domain.finbrain

import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.YearMonth
import kotlin.math.ceil
import kotlin.math.pow

object PurchaseEligibilitySolver {

    fun evaluate(
        snapshot: FinBrainSnapshot,
        purchaseAmount: Double,
        monthlyWantsCut: Double = 0.0,
        purchaseKind: PurchaseKind = PurchaseKind.WANT_GENERAL
    ): EligibilityResult {
        val currentMonth = YearMonth.from(snapshot.asOfDate)
        val amount = purchaseAmount.coerceAtLeast(0.0)
        val cut = monthlyWantsCut.coerceIn(0.0, snapshot.baseline.avgWants.coerceAtLeast(0.0))

        val effectiveNeeds = snapshot.baseline.avgNeeds + snapshot.monthlySinkingNeeds
        val adjustedAvgWants = (snapshot.baseline.avgWants - cut).coerceAtLeast(0.0)
        val adjustedSurplus = snapshot.baseline.avgIncome - effectiveNeeds - adjustedAvgWants - snapshot.monthlySinkingWants
        val committedWants = adjustedAvgWants + snapshot.monthlySinkingWants
        val netAccrual50 = snapshot.effectiveWants50 - committedWants
        val netAccrual70 = snapshot.effectiveWants70 - committedWants

        val liquidCash = (snapshot.profile.liquidCash ?: 0.0).coerceAtLeast(0.0)
        val upcomingBills = snapshot.upcomingBillsRemainingThisMonth.coerceAtLeast(0.0)
        val spendableLiquidCash = (liquidCash - upcomingBills).coerceAtLeast(0.0)
        val requiredEF = snapshot.health.requiredEmergencyFund
        val workDaysCost = if (snapshot.baseline.avgIncome > 0.0 && amount > 0.0) {
            amount / (snapshot.baseline.avgIncome / 30.0)
        } else {
            null
        }

        return when (purchaseKind) {
            PurchaseKind.VEHICLE -> evaluateVehicle20_4_10(
                purchaseAmount = amount,
                currentMonth = currentMonth,
                avgIncome = snapshot.baseline.avgIncome,
                spendableLiquidCash = spendableLiquidCash,
                requiredEF = requiredEF,
                totalMonthlySurplus = adjustedSurplus,
                netAccrual50 = netAccrual50,
                netAccrual70 = netAccrual70,
                currentWalletCap = snapshot.walletHistory.currentWalletCap,
                currencyCode = snapshot.currencyCode,
                workDaysCost = workDaysCost
            )
            PurchaseKind.HOME -> evaluateHome30_30_3(
                purchaseAmount = amount,
                currentMonth = currentMonth,
                avgIncome = snapshot.baseline.avgIncome,
                spendableLiquidCash = spendableLiquidCash,
                requiredEF = requiredEF,
                totalMonthlySurplus = adjustedSurplus,
                netAccrual50 = netAccrual50,
                netAccrual70 = netAccrual70,
                currentWalletCap = snapshot.walletHistory.currentWalletCap,
                currencyCode = snapshot.currencyCode,
                workDaysCost = workDaysCost
            )
            PurchaseKind.ESSENTIAL_NEED -> evaluateEssentialNeed(
                purchaseAmount = amount,
                currentMonth = currentMonth,
                effectiveMonthlyNeeds = effectiveNeeds,
                spendableLiquidCash = spendableLiquidCash,
                requiredEF = requiredEF,
                totalMonthlySurplus = adjustedSurplus,
                netAccrual50 = netAccrual50,
                netAccrual70 = netAccrual70,
                currentWalletCap = snapshot.walletHistory.currentWalletCap,
                currencyCode = snapshot.currencyCode,
                workDaysCost = workDaysCost
            )
            PurchaseKind.WANT_GENERAL -> evaluateCore(
                purchaseAmount = amount,
                currentMonth = currentMonth,
                currentWantsWallet = snapshot.walletHistory.currentWallet,
                currentWalletCap = snapshot.walletHistory.currentWalletCap,
                liquidCash = spendableLiquidCash,
                requiredEF = requiredEF,
                netAccrual50 = netAccrual50,
                netAccrual70 = netAccrual70,
                totalMonthlySurplus = adjustedSurplus,
                purchaseKind = purchaseKind,
                workDaysCost = workDaysCost
            )
        }
    }

    fun evaluateWhatIf(
        snapshot: FinBrainSnapshot,
        params: WhatIfParams
    ): WhatIfResult {
        val baseEligibility = evaluate(
            snapshot = snapshot,
            purchaseAmount = params.purchaseAmount,
            monthlyWantsCut = 0.0,
            purchaseKind = params.purchaseKind
        )
        val cutEligibility = evaluate(
            snapshot = snapshot,
            purchaseAmount = params.purchaseAmount,
            monthlyWantsCut = params.monthlyWantsCut,
            purchaseKind = params.purchaseKind
        )

        val activeWait = if (params.useAccelerated70) {
            cutEligibility.finalWaitMonthsStretched
        } else {
            cutEligibility.finalWaitMonthsNormal
        }
        val activeUnlock = if (params.useAccelerated70) {
            cutEligibility.unlockMonthStretched
        } else {
            cutEligibility.unlockMonthNormal
        }

        val normalWait = baseEligibility.finalWaitMonthsNormal
        val monthsSaved = if (normalWait != null && activeWait != null) {
            (normalWait - activeWait).coerceAtLeast(0)
        } else {
            null
        }

        // Investment trade-off per month when using boost (20% of Needs undershoot redirected).
        val effectiveNeeds = snapshot.baseline.avgNeeds + snapshot.monthlySinkingNeeds
        val undershoot = (snapshot.baseNeedsTarget - effectiveNeeds).coerceAtLeast(0.0)
        val investmentTradeOff = if (params.useAccelerated70) 0.20 * undershoot else 0.0

        val (reqCut, extraCash) = if (params.purchaseKind == PurchaseKind.WANT_GENERAL) {
            params.targetMonths?.let { targetK ->
                solveForTargetMonths(
                    snapshot = snapshot,
                    purchaseAmount = params.purchaseAmount,
                    targetMonths = targetK.coerceAtLeast(1),
                    useAccelerated70 = params.useAccelerated70
                )
            } ?: (null to null)
        } else {
            null to null
        }

        val (minEffectiveMonths, minMonthsReason) = if (params.purchaseKind == PurchaseKind.WANT_GENERAL) {
            computeTargetMonthsThreshold(
                snapshot = snapshot,
                purchaseAmount = params.purchaseAmount,
                useAccelerated70 = params.useAccelerated70
            )
        } else {
            null to null
        }

        return WhatIfResult(
            adjustedEligibility = cutEligibility,
            activeWaitMonths = activeWait,
            activeUnlockMonth = activeUnlock,
            monthsSavedVsNormal = monthsSaved,
            monthlyInvestmentTradeOff = investmentTradeOff,
            requiredCutForTargetMonths = reqCut,
            extraCashNeededForTargetMonths = extraCash,
            minEffectiveTargetMonths = minEffectiveMonths,
            minTargetMonthsEffectReason = minMonthsReason
        )
    }

    private fun evaluateVehicle20_4_10(
        purchaseAmount: Double,
        currentMonth: YearMonth,
        avgIncome: Double,
        spendableLiquidCash: Double,
        requiredEF: Double,
        totalMonthlySurplus: Double,
        netAccrual50: Double,
        netAccrual70: Double,
        currentWalletCap: Double,
        currencyCode: String,
        workDaysCost: Double?
    ): EligibilityResult {
        val downPayment20 = purchaseAmount * 0.20
        val loan80 = purchaseAmount * 0.80
        val emi4Years = monthlyLoanEmi(principal = loan80, annualRatePct = 9.5, months = 48)
        val runningMonthly = (purchaseAmount * 0.025) / 12.0
        val totalMonthlyCost = emi4Years + runningMonthly
        val monthlyCap10 = avgIncome * 0.10

        val freeCashAboveEF = (spendableLiquidCash - requiredEF).coerceAtLeast(0.0)
        val efDeficit = (requiredEF - spendableLiquidCash).coerceAtLeast(0.0)
        val downShortfall = (downPayment20 - freeCashAboveEF).coerceAtLeast(0.0)

        val downOk = downShortfall <= 0.0 && efDeficit <= 0.0
        val monthlyOk = avgIncome > 0.0 && totalMonthlyCost <= monthlyCap10

        // Max price under 20-4-10 rule: bounded by free cash (20% down) & 10% income monthly cost.
        val monthlyFactorPerUnit = monthlyLoanEmi(0.80, 9.5, 48) + (0.025 / 12.0)
        val maxByIncome = if (avgIncome > 0.0 && monthlyFactorPerUnit > 0.0) monthlyCap10 / monthlyFactorPerUnit else 0.0
        val maxByCash = freeCashAboveEF / 0.20
        val maxSafe = minOf(maxByIncome, maxByCash).coerceAtLeast(0.0)

        val (gateBWait50, rebuild50, cashAccum50) = computeGateB(
            efDeficit = efDeficit,
            cashShortfall = downShortfall,
            totalMonthlySurplus = totalMonthlySurplus,
            netAccrual = netAccrual50.coerceAtLeast(totalMonthlySurplus.coerceAtLeast(0.0) * 0.5)
        )
        val (gateBWait70, rebuild70, cashAccum70) = computeGateB(
            efDeficit = efDeficit,
            cashShortfall = downShortfall,
            totalMonthlySurplus = totalMonthlySurplus,
            netAccrual = netAccrual70.coerceAtLeast(totalMonthlySurplus.coerceAtLeast(0.0) * 0.5)
        )

        val status = when {
            downOk && monthlyOk -> EligibilityStatus.ELIGIBLE_NOW
            !monthlyOk -> EligibilityStatus.BLOCKED
            gateBWait50 == null && gateBWait70 == null -> EligibilityStatus.BLOCKED
            else -> EligibilityStatus.WAIT
        }

        val checks = listOf(
            RuleCheckLine(
                label = "20% Down Payment Ready",
                passed = downOk,
                detail = if (downOk) {
                    "Requires ${fmtMoney(downPayment20, currencyCode)} upfront (keeps safety fund intact)."
                } else {
                    "Need ${fmtMoney(downPayment20, currencyCode)} upfront — short by ${fmtMoney(downShortfall + efDeficit, currencyCode)}."
                }
            ),
            RuleCheckLine(
                label = "Max 4-Year Loan Tenure",
                passed = true,
                detail = "48-month EMI estimate on 80% loan: ${fmtMoney(emi4Years, currencyCode)}/mo."
            ),
            RuleCheckLine(
                label = "Total Monthly Cost ≤ 10% Income",
                passed = monthlyOk,
                detail = "EMI + est. fuel/insurance = ${fmtMoney(totalMonthlyCost, currencyCode)}/mo vs ${fmtMoney(monthlyCap10, currencyCode)} limit."
            )
        )

        val advice = SpecializedPurchaseAdvice(
            kind = PurchaseKind.VEHICLE,
            headline = when (status) {
                EligibilityStatus.ELIGIBLE_NOW -> "PASSES 20-4-10 VEHICLE RULE"
                EligibilityStatus.WAIT -> "WAIT FOR 20% DOWN PAYMENT"
                EligibilityStatus.BLOCKED -> "OVER 20-4-10 COMFORT LIMIT"
            },
            summary = if (status == EligibilityStatus.ELIGIBLE_NOW) {
                "Fits your 10% monthly transport budget while protecting your 7-month safety fund."
            } else {
                "Safe vehicle budget right now under 20-4-10: up to ${fmtMoney(maxSafe, currencyCode)}."
            },
            checks = checks,
            maxSafeBudget = maxSafe,
            isSafeNow = status == EligibilityStatus.ELIGIBLE_NOW
        )

        return EligibilityResult(
            purchaseAmount = purchaseAmount,
            status = status,
            bottleneck = if (status == EligibilityStatus.ELIGIBLE_NOW) EligibilityBottleneck.NONE else EligibilityBottleneck.CASH_RUNWAY,
            gateA = GateBreakdown(0.0, 0, 0),
            gateB = GateBreakdown(downShortfall + efDeficit, gateBWait50, gateBWait70, rebuild50, rebuild70, cashAccum50, cashAccum70),
            finalWaitMonthsNormal = if (monthlyOk) gateBWait50 else null,
            finalWaitMonthsStretched = if (monthlyOk) gateBWait70 else null,
            unlockMonthNormal = if (monthlyOk) gateBWait50?.let { currentMonth.plusMonths(it.toLong()) } else null,
            unlockMonthStretched = if (monthlyOk) gateBWait70?.let { currentMonth.plusMonths(it.toLong()) } else null,
            exceedsWalletCap = false,
            currentWalletCap = currentWalletCap,
            minimumMonthlyWantsCutToUnblock = null,
            purchaseKind = PurchaseKind.VEHICLE,
            workDaysCost = workDaysCost,
            specializedAdvice = advice
        )
    }

    private fun evaluateHome30_30_3(
        purchaseAmount: Double,
        currentMonth: YearMonth,
        avgIncome: Double,
        spendableLiquidCash: Double,
        requiredEF: Double,
        totalMonthlySurplus: Double,
        netAccrual50: Double,
        netAccrual70: Double,
        currentWalletCap: Double,
        currencyCode: String,
        workDaysCost: Double?
    ): EligibilityResult {
        val annualIncome = avgIncome * 12.0
        val maxPrice3x = annualIncome * 3.0
        val upfrontCash30 = purchaseAmount * 0.30 // 20% down + 10% registration/interiors/buffer
        val loan80 = purchaseAmount * 0.80
        val emi20Yr = monthlyLoanEmi(principal = loan80, annualRatePct = 8.5, months = 240)
        val emiCap30 = avgIncome * 0.30

        val freeCashAboveEF = (spendableLiquidCash - requiredEF).coerceAtLeast(0.0)
        val efDeficit = (requiredEF - spendableLiquidCash).coerceAtLeast(0.0)
        val upfrontShortfall = (upfrontCash30 - freeCashAboveEF).coerceAtLeast(0.0)

        val priceCapOk = avgIncome > 0.0 && purchaseAmount <= maxPrice3x
        val upfrontOk = upfrontShortfall <= 0.0 && efDeficit <= 0.0
        val emiOk = avgIncome > 0.0 && emi20Yr <= emiCap30

        val emiFactorPerUnit = monthlyLoanEmi(0.80, 8.5, 240)
        val maxByEmi = if (avgIncome > 0.0 && emiFactorPerUnit > 0.0) emiCap30 / emiFactorPerUnit else 0.0
        val maxByCash = freeCashAboveEF / 0.30
        val maxSafe = minOf(maxPrice3x, maxByEmi, maxByCash).coerceAtLeast(0.0)

        val (gateBWait50, rebuild50, cashAccum50) = computeGateB(
            efDeficit = efDeficit,
            cashShortfall = upfrontShortfall,
            totalMonthlySurplus = totalMonthlySurplus,
            netAccrual = totalMonthlySurplus.coerceAtLeast(0.0).coerceAtLeast(netAccrual50)
        )
        val (gateBWait70, rebuild70, cashAccum70) = computeGateB(
            efDeficit = efDeficit,
            cashShortfall = upfrontShortfall,
            totalMonthlySurplus = totalMonthlySurplus,
            netAccrual = totalMonthlySurplus.coerceAtLeast(0.0).coerceAtLeast(netAccrual70)
        )

        val status = when {
            priceCapOk && upfrontOk && emiOk -> EligibilityStatus.ELIGIBLE_NOW
            !priceCapOk || !emiOk -> EligibilityStatus.BLOCKED
            gateBWait50 == null -> EligibilityStatus.BLOCKED
            else -> EligibilityStatus.WAIT
        }

        val checks = listOf(
            RuleCheckLine(
                label = "Property Price ≤ 3× Annual Income",
                passed = priceCapOk,
                detail = if (priceCapOk) {
                    "Within 3× annual limit (${fmtMoney(maxPrice3x, currencyCode)})."
                } else {
                    "Exceeds 3× annual income ceiling of ${fmtMoney(maxPrice3x, currencyCode)}."
                }
            ),
            RuleCheckLine(
                label = "Home EMI ≤ 30% Monthly Take-Home",
                passed = emiOk,
                detail = "Est. 20-yr EMI (80% loan): ${fmtMoney(emi20Yr, currencyCode)}/mo vs ${fmtMoney(emiCap30, currencyCode)} limit."
            ),
            RuleCheckLine(
                label = "30% Upfront Cash (20% Down + 10% Buffer)",
                passed = upfrontOk,
                detail = if (upfrontOk) {
                    "Requires ${fmtMoney(upfrontCash30, currencyCode)} ready without touching safety fund."
                } else {
                    "Need ${fmtMoney(upfrontCash30, currencyCode)} upfront — short by ${fmtMoney(upfrontShortfall + efDeficit, currencyCode)}."
                }
            )
        )

        val advice = SpecializedPurchaseAdvice(
            kind = PurchaseKind.HOME,
            headline = when (status) {
                EligibilityStatus.ELIGIBLE_NOW -> "PASSES 30-30-3 HOME RULE"
                EligibilityStatus.WAIT -> "SAVE FOR 30% UPFRONT BUFFER"
                EligibilityStatus.BLOCKED -> "OUTSIDE 30-30-3 COMFORT RANGE"
            },
            summary = if (status == EligibilityStatus.ELIGIBLE_NOW) {
                "Safe purchase under 30-30-3 while keeping your 7-month safety fund & upcoming bills protected."
            } else {
                "Comfortable property budget right now under 30-30-3: up to ${fmtMoney(maxSafe, currencyCode)}."
            },
            checks = checks,
            maxSafeBudget = maxSafe,
            isSafeNow = status == EligibilityStatus.ELIGIBLE_NOW
        )

        return EligibilityResult(
            purchaseAmount = purchaseAmount,
            status = status,
            bottleneck = if (status == EligibilityStatus.ELIGIBLE_NOW) EligibilityBottleneck.NONE else EligibilityBottleneck.CASH_RUNWAY,
            gateA = GateBreakdown(0.0, 0, 0),
            gateB = GateBreakdown(upfrontShortfall + efDeficit, gateBWait50, gateBWait70, rebuild50, rebuild70, cashAccum50, cashAccum70),
            finalWaitMonthsNormal = if (priceCapOk && emiOk) gateBWait50 else null,
            finalWaitMonthsStretched = if (priceCapOk && emiOk) gateBWait70 else null,
            unlockMonthNormal = if (priceCapOk && emiOk) gateBWait50?.let { currentMonth.plusMonths(it.toLong()) } else null,
            unlockMonthStretched = if (priceCapOk && emiOk) gateBWait70?.let { currentMonth.plusMonths(it.toLong()) } else null,
            exceedsWalletCap = false,
            currentWalletCap = currentWalletCap,
            minimumMonthlyWantsCutToUnblock = null,
            purchaseKind = PurchaseKind.HOME,
            workDaysCost = workDaysCost,
            specializedAdvice = advice
        )
    }

    private fun evaluateEssentialNeed(
        purchaseAmount: Double,
        currentMonth: YearMonth,
        effectiveMonthlyNeeds: Double,
        spendableLiquidCash: Double,
        requiredEF: Double,
        totalMonthlySurplus: Double,
        netAccrual50: Double,
        netAccrual70: Double,
        currentWalletCap: Double,
        currencyCode: String,
        workDaysCost: Double?
    ): EligibilityResult {
        val remainingCash = spendableLiquidCash - purchaseAmount
        val postRunway = if (effectiveMonthlyNeeds > 0.0) {
            (remainingCash / effectiveMonthlyNeeds).coerceAtLeast(0.0)
        } else if (remainingCash >= 0.0) {
            FinBrainConstants.EMERGENCY_RUNWAY_TARGET_MONTHS
        } else {
            0.0
        }

        val freeCashAboveEF = (spendableLiquidCash - requiredEF).coerceAtLeast(0.0)
        val efDeficit = (requiredEF - spendableLiquidCash).coerceAtLeast(0.0)
        val cashShortfall = (purchaseAmount - freeCashAboveEF).coerceAtLeast(0.0)
        val canPayFromCashWithoutRedline = remainingCash >= (FinBrainConstants.EMERGENCY_RUNWAY_CRITICAL_MONTHS * effectiveMonthlyNeeds)

        val status = when {
            cashShortfall <= 0.0 && efDeficit <= 0.0 -> EligibilityStatus.ELIGIBLE_NOW
            canPayFromCashWithoutRedline && remainingCash >= 0.0 -> EligibilityStatus.WAIT
            else -> EligibilityStatus.BLOCKED
        }

        val rebuildWait = if (cashShortfall + efDeficit > 0.0 && totalMonthlySurplus > 0.0) {
            ceil((cashShortfall + efDeficit) / totalMonthlySurplus).toInt()
        } else {
            null
        }

        val advice = SpecializedPurchaseAdvice(
            kind = PurchaseKind.ESSENTIAL_NEED,
            headline = when {
                status == EligibilityStatus.ELIGIBLE_NOW -> "AFFORDABLE ESSENTIAL NEED"
                canPayFromCashWithoutRedline && remainingCash >= 0.0 -> "CAN PAY — DIPS INTO SAFETY BUFFER"
                else -> "EXCEEDS SAFE EMERGENCY CASH"
            },
            summary = if (remainingCash >= 0.0) {
                "Paying today leaves ${String.format("%.1f", postRunway)} months of Needs runway (upcoming monthly bills kept reserved)." +
                    (rebuildWait?.let { " Rebuilds full 7-mo buffer in ~$it mo." } ?: "")
            } else {
                "Short of spendable cash by ${fmtMoney(-remainingCash, currencyCode)} after keeping upcoming monthly bills safe."
            },
            checks = listOf(
                RuleCheckLine(
                    label = "Wants Wallet Not Penalized",
                    passed = true,
                    detail = "Essential Needs skip discretionary Wants Wallet locks."
                ),
                RuleCheckLine(
                    label = "Emergency Runway After Purchase",
                    passed = postRunway >= FinBrainConstants.EMERGENCY_RUNWAY_CRITICAL_MONTHS && remainingCash >= 0.0,
                    detail = "Post-purchase runway: ${String.format("%.1f", postRunway)} / 7.0 mo (redline: 3.0 mo)."
                )
            ),
            isSafeNow = status == EligibilityStatus.ELIGIBLE_NOW
        )

        return EligibilityResult(
            purchaseAmount = purchaseAmount,
            status = status,
            bottleneck = if (status == EligibilityStatus.ELIGIBLE_NOW) EligibilityBottleneck.NONE else EligibilityBottleneck.CASH_RUNWAY,
            gateA = GateBreakdown(0.0, 0, 0),
            gateB = GateBreakdown(cashShortfall + efDeficit, rebuildWait, rebuildWait),
            finalWaitMonthsNormal = if (status == EligibilityStatus.ELIGIBLE_NOW) 0 else rebuildWait,
            finalWaitMonthsStretched = if (status == EligibilityStatus.ELIGIBLE_NOW) 0 else rebuildWait,
            unlockMonthNormal = rebuildWait?.let { currentMonth.plusMonths(it.toLong()) },
            unlockMonthStretched = rebuildWait?.let { currentMonth.plusMonths(it.toLong()) },
            exceedsWalletCap = false,
            currentWalletCap = currentWalletCap,
            minimumMonthlyWantsCutToUnblock = null,
            purchaseKind = PurchaseKind.ESSENTIAL_NEED,
            workDaysCost = workDaysCost,
            specializedAdvice = advice
        )
    }

    private fun evaluateCore(
        purchaseAmount: Double,
        currentMonth: YearMonth,
        currentWantsWallet: Double,
        currentWalletCap: Double,
        liquidCash: Double,
        requiredEF: Double,
        netAccrual50: Double,
        netAccrual70: Double,
        totalMonthlySurplus: Double,
        purchaseKind: PurchaseKind = PurchaseKind.WANT_GENERAL,
        workDaysCost: Double? = null
    ): EligibilityResult {
        val wantsShortfall = (purchaseAmount - currentWantsWallet).coerceAtLeast(0.0)
        val gateAWait50 = computeAccumMonths(wantsShortfall, netAccrual50)
        val gateAWait70 = computeAccumMonths(wantsShortfall, netAccrual70)

        val efDeficit = (requiredEF - liquidCash).coerceAtLeast(0.0)
        val freeCashAboveEF = (liquidCash - requiredEF).coerceAtLeast(0.0)
        val cashShortfall = (purchaseAmount - freeCashAboveEF).coerceAtLeast(0.0)

        val (gateBWait50, rebuild50, cashAccum50) = computeGateB(
            efDeficit = efDeficit,
            cashShortfall = cashShortfall,
            totalMonthlySurplus = totalMonthlySurplus,
            netAccrual = netAccrual50
        )
        val (gateBWait70, rebuild70, cashAccum70) = computeGateB(
            efDeficit = efDeficit,
            cashShortfall = cashShortfall,
            totalMonthlySurplus = totalMonthlySurplus,
            netAccrual = netAccrual70
        )

        val finalWait50 = combineMaxWait(gateAWait50, gateBWait50)
        val finalWait70 = combineMaxWait(gateAWait70, gateBWait70)

        val eligibleNow = wantsShortfall <= 0.0 && efDeficit <= 0.0 && cashShortfall <= 0.0
        val status = when {
            eligibleNow -> EligibilityStatus.ELIGIBLE_NOW
            finalWait50 == null && finalWait70 == null -> EligibilityStatus.BLOCKED
            finalWait50 == null -> EligibilityStatus.WAIT
            else -> EligibilityStatus.WAIT
        }

        val bottleneck = resolveBottleneck(
            eligibleNow = eligibleNow,
            wantsShortfall = wantsShortfall,
            efDeficit = efDeficit,
            cashShortfall = cashShortfall,
            gateAWait = gateAWait50,
            gateBWait = gateBWait50,
            finalWait = finalWait50
        )

        val minCutToUnblock = if (finalWait50 == null) {
            val needForAccrual = if (netAccrual50 <= 0.0 && (wantsShortfall > 0.0 || cashShortfall > 0.0)) {
                (-netAccrual50) + 1.0
            } else {
                0.0
            }
            val needForSurplus = if (efDeficit > 0.0 && totalMonthlySurplus <= 0.0) {
                (-totalMonthlySurplus) + 1.0
            } else {
                0.0
            }
            ceil(maxOf(needForAccrual, needForSurplus)).takeIf { it > 0.0 }
        } else {
            null
        }

        return EligibilityResult(
            purchaseAmount = purchaseAmount,
            status = status,
            bottleneck = bottleneck,
            gateA = GateBreakdown(
                shortfall = wantsShortfall,
                waitMonthsNormal = gateAWait50,
                waitMonthsStretched = gateAWait70
            ),
            gateB = GateBreakdown(
                shortfall = cashShortfall + efDeficit,
                waitMonthsNormal = gateBWait50,
                waitMonthsStretched = gateBWait70,
                rebuildMonthsNormal = rebuild50,
                rebuildMonthsStretched = rebuild70,
                cashAccumMonthsNormal = cashAccum50,
                cashAccumMonthsStretched = cashAccum70
            ),
            finalWaitMonthsNormal = finalWait50,
            finalWaitMonthsStretched = finalWait70,
            unlockMonthNormal = finalWait50?.let { currentMonth.plusMonths(it.toLong()) },
            unlockMonthStretched = finalWait70?.let { currentMonth.plusMonths(it.toLong()) },
            exceedsWalletCap = currentWalletCap > 0.0 && purchaseAmount > currentWalletCap,
            currentWalletCap = currentWalletCap,
            minimumMonthlyWantsCutToUnblock = minCutToUnblock,
            purchaseKind = purchaseKind,
            workDaysCost = workDaysCost
        )
    }

    private fun monthlyLoanEmi(principal: Double, annualRatePct: Double, months: Int): Double {
        if (principal <= 0.0 || months <= 0) return 0.0
        val r = (annualRatePct / 100.0) / 12.0
        if (r <= 0.0) return principal / months
        val pow = (1.0 + r).pow(months.toDouble())
        return principal * r * pow / (pow - 1.0)
    }

    private fun fmtMoney(amount: Double, currencyCode: String): String =
        CurrencyFormatter.formatCurrency(BigDecimal.valueOf(amount), currencyCode, maskIfHidden = false)

    private fun computeAccumMonths(shortfall: Double, netAccrual: Double): Int? {
        if (shortfall <= 0.0) return 0
        if (netAccrual <= 0.0) return null
        return ceil(shortfall / netAccrual).toInt()
    }

    private fun computeGateB(
        efDeficit: Double,
        cashShortfall: Double,
        totalMonthlySurplus: Double,
        netAccrual: Double
    ): Triple<Int?, Int?, Int?> {
        if (efDeficit <= 0.0 && cashShortfall <= 0.0) return Triple(0, 0, 0)
        val rebuild = if (efDeficit > 0.0) {
            if (totalMonthlySurplus <= 0.0) return Triple(null, null, null)
            ceil(efDeficit / totalMonthlySurplus).toInt()
        } else {
            0
        }
        val accum = if (cashShortfall > 0.0) {
            if (netAccrual <= 0.0) return Triple(null, rebuild, null)
            ceil(cashShortfall / netAccrual).toInt()
        } else {
            0
        }
        return Triple(rebuild + accum, rebuild, accum)
    }

    private fun combineMaxWait(a: Int?, b: Int?): Int? {
        if (a == null || b == null) return null
        return maxOf(a, b)
    }

    private fun resolveBottleneck(
        eligibleNow: Boolean,
        wantsShortfall: Double,
        efDeficit: Double,
        cashShortfall: Double,
        gateAWait: Int?,
        gateBWait: Int?,
        finalWait: Int?
    ): EligibilityBottleneck {
        if (eligibleNow) return EligibilityBottleneck.NONE
        if (finalWait == null) return EligibilityBottleneck.BLOCKED_NO_SURPLUS
        val aWait = gateAWait ?: Int.MAX_VALUE
        val bWait = gateBWait ?: Int.MAX_VALUE
        val bNeedsWait = efDeficit > 0.0 || cashShortfall > 0.0
        val aNeedsWait = wantsShortfall > 0.0
        return when {
            aNeedsWait && bNeedsWait && aWait == bWait -> EligibilityBottleneck.BOTH
            aWait > bWait -> EligibilityBottleneck.WANTS_WALLET
            else -> EligibilityBottleneck.CASH_RUNWAY
        }
    }

    private fun solveForTargetMonths(
        snapshot: FinBrainSnapshot,
        purchaseAmount: Double,
        targetMonths: Int,
        useAccelerated70: Boolean
    ): Pair<Double, Double?> {
        val avgWants = snapshot.baseline.avgWants.coerceAtLeast(0.0)
        fun waitForCut(cut: Double, extraCash: Double = 0.0): Int? {
            val tweakedSnapshot = if (extraCash > 0.0) {
                val baseCash = (snapshot.profile.liquidCash ?: 0.0).coerceAtLeast(0.0)
                snapshot.copy(profile = snapshot.profile.copy(liquidCash = baseCash + extraCash))
            } else {
                snapshot
            }
            val res = evaluate(tweakedSnapshot, purchaseAmount, cut)
            return if (useAccelerated70) res.finalWaitMonthsStretched else res.finalWaitMonthsNormal
        }

        val waitAtZero = waitForCut(0.0)
        if (waitAtZero != null && waitAtZero <= targetMonths) {
            return 0.0 to null
        }

        val waitAtMaxCut = waitForCut(avgWants)
        if (waitAtMaxCut != null && waitAtMaxCut <= targetMonths) {
            var lo = 0.0
            var hi = avgWants
            repeat(40) {
                val mid = (lo + hi) / 2.0
                val w = waitForCut(mid)
                if (w != null && w <= targetMonths) {
                    hi = mid
                } else {
                    lo = mid
                }
            }
            return ceil(hi) to null
        }

        val upperBound = (purchaseAmount + snapshot.health.requiredEmergencyFund + snapshot.upcomingBillsRemainingThisMonth)
            .coerceAtLeast(1_000.0) * 2.0
        val waitWithMaxCash = waitForCut(avgWants, upperBound)
        if (waitWithMaxCash == null || waitWithMaxCash > targetMonths) {
            return avgWants to null
        }
        var lo = 0.0
        var hi = upperBound
        repeat(40) {
            val mid = (lo + hi) / 2.0
            val w = waitForCut(avgWants, mid)
            if (w != null && w <= targetMonths) {
                hi = mid
            } else {
                lo = mid
            }
        }
        return avgWants to ceil(hi)
    }

    /**
     * Computes the minimum target months threshold below which lowering `Goal unlock timeline`
     * cannot change `requiredCutForTargetMonths` anymore (because Wants cuts cap at `avgWants`),
     * paired with a plain-English reason for the UI hint.
     */
    private fun computeTargetMonthsThreshold(
        snapshot: FinBrainSnapshot,
        purchaseAmount: Double,
        useAccelerated70: Boolean
    ): Pair<Int?, String?> {
        val avgWants = snapshot.baseline.avgWants.coerceAtLeast(0.0)
        val maxCutEval = evaluate(
            snapshot = snapshot,
            purchaseAmount = purchaseAmount,
            monthlyWantsCut = avgWants,
            purchaseKind = PurchaseKind.WANT_GENERAL
        )
        if (maxCutEval.status == EligibilityStatus.ELIGIBLE_NOW) {
            return null to null
        }

        val minWait = if (useAccelerated70) maxCutEval.finalWaitMonthsStretched else maxCutEval.finalWaitMonthsNormal
        val wantsCapText = fmtMoney(avgWants, snapshot.currencyCode)
        if (minWait == null) {
            return null to "even cutting all $wantsCapText/mo of Wants leaves a monthly shortfall or deficit, so only extra cash today can speed this up"
        }
        if (minWait <= 1) {
            return null to null
        }
        if (avgWants <= 0.0) {
            return minWait to "your tracked Wants baseline is zero, so no Wants can be cut (only extra cash today changes the wait)"
        }

        val gateAWait = if (useAccelerated70) maxCutEval.gateA.waitMonthsStretched else maxCutEval.gateA.waitMonthsNormal
        val gateBWait = if (useAccelerated70) maxCutEval.gateB.waitMonthsStretched else maxCutEval.gateB.waitMonthsNormal
        val rebuildMonths = if (useAccelerated70) maxCutEval.gateB.rebuildMonthsStretched else maxCutEval.gateB.rebuildMonthsNormal
        val cashAccumMonths = if (useAccelerated70) maxCutEval.gateB.cashAccumMonthsStretched else maxCutEval.gateB.cashAccumMonthsNormal

        val reason = when {
            gateBWait != null && (gateAWait == null || gateBWait > gateAWait) -> when {
                (rebuildMonths ?: 0) > 0 && (cashAccumMonths ?: 0) > 0 ->
                    "even cutting all $wantsCapText/mo of Wants still takes $minWait mo ($rebuildMonths mo to rebuild your 7-mo safety fund + $cashAccumMonths mo for Cash Runway)"
                (rebuildMonths ?: 0) > 0 ->
                    "even cutting all $wantsCapText/mo of Wants still takes $minWait mo to rebuild your 7-mo safety fund"
                else ->
                    "even cutting all $wantsCapText/mo of Wants still takes $minWait mo for Cash Runway to save the extra cash needed"
            }
            gateAWait != null && gateBWait != null && gateAWait == gateBWait ->
                "even cutting all $wantsCapText/mo of Wants still takes $minWait mo for both your Wants Wallet and Cash Runway to catch up"
            else ->
                "even cutting all $wantsCapText/mo of Wants still takes $minWait mo for your Wants Wallet allowance to build up"
        }
        return minWait to reason
    }
}
