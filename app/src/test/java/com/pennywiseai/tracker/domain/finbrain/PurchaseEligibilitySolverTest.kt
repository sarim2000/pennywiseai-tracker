package com.pennywiseai.tracker.domain.finbrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class PurchaseEligibilitySolverTest {

    private fun buildSnapshot(
        avgIncome: Double = 100_000.0,
        avgNeeds: Double = 40_000.0,
        avgWants: Double = 20_000.0,
        liquidCash: Double = 300_000.0,
        currentWallet: Double = 40_000.0
    ): FinBrainSnapshot {
        val m = YearMonth.of(2026, 6)
        val profile = FinBrainProfile(
            enabled = true,
            birthdate = LocalDate.of(1998, 1, 1),
            cityName = "Pune",
            cityCountry = "India",
            cityTier = CityTier.TIER_2,
            liquidCash = liquidCash,
            activeModel = BudgetingModelId.BALANCED_50_30_20
        )
        // Base 50/30/20: baseNeeds=50k, baseWants=30k. With avgNeeds=40k (10k undershoot):
        // effectiveWants50 = 35k, effectiveWants70 = 37k -> netAccrual50 = 15k, netAccrual70 = 17k.
        // requiredEF = 7 * 40k = 280k -> free cash above EF = liquidCash - 280k.
        return FinBrainSnapshot(
            asOfDate = m.atDay(15),
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            profile = profile,
            baseline = BaselineMetrics(12, true, avgIncome, avgNeeds, avgWants, 20_000.0, 10_000.0, 20_000.0, 0.0),
            activeRatios = RatioBreakdown(0.50, 0.30, 0.20),
            baseNeedsTarget = 50_000.0,
            baseWantsTarget = 30_000.0,
            baseInvestmentsTarget = 20_000.0,
            effectiveWants50 = 35_000.0,
            effectiveWants70 = 37_000.0,
            netAccrual50 = 35_000.0 - avgWants,
            netAccrual70 = 37_000.0 - avgWants,
            walletHistory = WantsWalletHistory(
                currentWallet = currentWallet,
                currentWalletCap = 900_000.0,
                deepestDebtAmount = 0.0,
                deepestDebtMonth = null,
                monthsInDebt = 0,
                lastDebtClearedMonth = null,
                boost70MonthsUsed = 0,
                totalSweptToInvestments = 0.0,
                topWantDrivers = emptyList(),
                monthlySteps = emptyList()
            ),
            health = HealthCheckReport(
                fixedCostRatio = avgNeeds / avgIncome,
                fixedCostSeverity = HealthSeverity.HEALTHY,
                surplusRate = (avgIncome - avgNeeds - avgWants) / avgIncome,
                surplusSeverity = HealthSeverity.HEALTHY,
                emergencyRunwayMonths = liquidCash / avgNeeds,
                emergencyRunwaySeverity = if (liquidCash >= 7 * avgNeeds) HealthSeverity.HEALTHY else HealthSeverity.CRITICAL,
                requiredEmergencyFund = 7.0 * avgNeeds,
                ceilings = emptyList()
            ),
            idleCash = IdleCashReport(280_000.0, 0.0, 15_000.0, false),
            debtRecovery = null,
            currentMonthAggregate = MonthlyAggregate(m)
        )
    }

    @Test
    fun `eligible now only when both wants wallet and emergency runway clear`() {
        val snap = buildSnapshot(liquidCash = 330_000.0, currentWallet = 40_000.0)
        // Free cash = 330k - 280k = 50k, Wants wallet = 40k. Purchase 30k clears both.
        val res = PurchaseEligibilitySolver.evaluate(snap, 30_000.0)
        assertEquals(EligibilityStatus.ELIGIBLE_NOW, res.status)
        assertEquals(EligibilityBottleneck.NONE, res.bottleneck)
    }

    @Test
    fun `identifies cash runway bottleneck when gate a passes but gate b short`() {
        val snap = buildSnapshot(liquidCash = 290_000.0, currentWallet = 120_000.0)
        // Purchase 50k -> Gate A covered (120k >= 50k), Gate B short (10k free cash vs 50k -> 40k short).
        val res = PurchaseEligibilitySolver.evaluate(snap, 50_000.0)
        assertEquals(EligibilityStatus.WAIT, res.status)
        assertEquals(EligibilityBottleneck.CASH_RUNWAY, res.bottleneck)
        assertEquals(0.0, res.gateA.shortfall, 1e-6)
        assertEquals(40_000.0, res.gateB.shortfall, 1e-6)
        assertNotNull(res.finalWaitMonthsNormal)
    }

    @Test
    fun `blocked when accrual negative and recommends minimum wants cut`() {
        val snap = buildSnapshot(avgNeeds = 40_000.0, avgWants = 45_000.0, liquidCash = 280_000.0, currentWallet = 0.0)
        val res = PurchaseEligibilitySolver.evaluate(snap, 60_000.0)
        assertEquals(EligibilityStatus.BLOCKED, res.status)
        assertNotNull(res.minimumMonthlyWantsCutToUnblock)
        assertTrue(res.minimumMonthlyWantsCutToUnblock!! > 10_000.0)
    }

    @Test
    fun `what if reverse solver finds required monthly cut and extra lump sum cash`() {
        val snap = buildSnapshot(liquidCash = 280_000.0, currentWallet = 0.0)
        // Without cut: accrual50 = 15k, free cash accrual = 40k/mo -> 90k purchase takes ceil(90/15)=6 months on Gate A.
        val whatIf = PurchaseEligibilitySolver.evaluateWhatIf(
            snapshot = snap,
            params = WhatIfParams(
                purchaseAmount = 90_000.0,
                useAccelerated70 = false,
                monthlyWantsCut = 0.0,
                targetMonths = 3
            )
        )
        // To save 90k in 3 months (30k/mo) vs base 15k/mo -> requires ~15k/mo Wants cut!
        assertNotNull(whatIf.requiredCutForTargetMonths)
        assertTrue(whatIf.requiredCutForTargetMonths!! in 14_999.0..15_001.0)

        // Cutting 100% of Wants (20k) gives 35k/mo accrual -> min possible wait = ceil(90k/35k) = 3 months.
        assertEquals(3, whatIf.minEffectiveTargetMonths)
        assertNotNull(whatIf.minTargetMonthsEffectReason)

        // Below 3 months (1 vs 2), required monthly Wants cut stays capped at avgWants (20k) and does not change.
        val at1 = PurchaseEligibilitySolver.evaluateWhatIf(snap, WhatIfParams(90_000.0, false, 0.0, targetMonths = 1))
        val at2 = PurchaseEligibilitySolver.evaluateWhatIf(snap, WhatIfParams(90_000.0, false, 0.0, targetMonths = 2))
        assertEquals(20_000.0, at1.requiredCutForTargetMonths!!, 1e-6)
        assertEquals(20_000.0, at2.requiredCutForTargetMonths!!, 1e-6)
    }

    @Test
    fun `vehicle 20-4-10 and home 30-30-3 rules validate down payment and income caps`() {
        val snap = buildSnapshot(
            avgIncome = 100_000.0,
            avgNeeds = 40_000.0,
            avgWants = 20_000.0,
            liquidCash = 1_500_000.0,
            currentWallet = 5_000.0
        )
        // Free cash = 1.5M - 280k = 1.22M.
        // Vehicle 300k: 20% down = 60k (ready), 80% 4-yr EMI + running << 10k (10% income) -> ELIGIBLE_NOW!
        val affordableVehicle = PurchaseEligibilitySolver.evaluate(snap, 300_000.0, purchaseKind = PurchaseKind.VEHICLE)
        assertEquals(EligibilityStatus.ELIGIBLE_NOW, affordableVehicle.status)

        // Expensive vehicle 1.5M -> exceeds 10% monthly income cap -> BLOCKED with lower maxSafeBudget!
        val priceyVehicle = PurchaseEligibilitySolver.evaluate(snap, 1_500_000.0, purchaseKind = PurchaseKind.VEHICLE)
        assertEquals(EligibilityStatus.BLOCKED, priceyVehicle.status)
        assertTrue((priceyVehicle.specializedAdvice?.maxSafeBudget ?: 0.0) < 600_000.0)

        // Home 3.5M on 1.2M annual income -> 3x annual limit = 3.6M, 30% upfront = 1.05M (<= 1.22M free),
        // 20-yr EMI on 2.8M (~24.3k/mo) <= 30k (30% income) -> ELIGIBLE_NOW!
        val affordableHome = PurchaseEligibilitySolver.evaluate(snap, 3_500_000.0, purchaseKind = PurchaseKind.HOME)
        assertEquals(EligibilityStatus.ELIGIBLE_NOW, affordableHome.status)

        // Home 10M -> exceeds 3x annual income (3.6M) -> BLOCKED!
        val priceyHome = PurchaseEligibilitySolver.evaluate(snap, 10_000_000.0, purchaseKind = PurchaseKind.HOME)
        assertEquals(EligibilityStatus.BLOCKED, priceyHome.status)
    }

    @Test
    fun `essential need skips wants wallet lock and reserves upcoming bills`() {
        val snap = buildSnapshot(
            avgIncome = 100_000.0,
            avgNeeds = 40_000.0,
            avgWants = 20_000.0,
            liquidCash = 330_000.0,
            currentWallet = 0.0
        ).copy(upcomingBillsRemainingThisMonth = 25_000.0)

        // Spendable after upcoming bills = 330k - 25k = 305k -> free above 280k EF = 25k.
        // Essential 20k passes immediately even though Wants Wallet = 0!
        val essentialPass = PurchaseEligibilitySolver.evaluate(snap, 20_000.0, purchaseKind = PurchaseKind.ESSENTIAL_NEED)
        assertEquals(EligibilityStatus.ELIGIBLE_NOW, essentialPass.status)

        // General Want of 20k with upcoming 25k bills waits on Wants Wallet & reserves bills cleanly.
        val wantCheck = PurchaseEligibilitySolver.evaluate(snap, 30_000.0, purchaseKind = PurchaseKind.WANT_GENERAL)
        assertEquals(EligibilityStatus.WAIT, wantCheck.status)
        assertEquals(5_000.0, wantCheck.gateB.shortfall, 1e-6)
    }
}
