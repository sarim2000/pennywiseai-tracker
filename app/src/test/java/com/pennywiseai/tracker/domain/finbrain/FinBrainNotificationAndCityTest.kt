package com.pennywiseai.tracker.domain.finbrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class FinBrainNotificationAndCityTest {

    private fun testSnapshot(enabled: Boolean = true): FinBrainSnapshot {
        val m = YearMonth.of(2026, 7)
        val profile = FinBrainProfile(
            enabled = enabled,
            birthdate = LocalDate.of(1996, 1, 1),
            cityName = "Mumbai",
            cityCountry = "India",
            cityTier = CityTier.TIER_1,
            liquidCash = 50_000.0
        )
        return FinBrainSnapshot(
            asOfDate = m.atDay(18),
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            profile = profile,
            baseline = BaselineMetrics(12, true, 100_000.0, 70_000.0, 35_000.0, 5_000.0, 20_000.0, 38_000.0, 0.0),
            activeRatios = RatioBreakdown(0.60, 0.20, 0.20),
            baseNeedsTarget = 60_000.0,
            baseWantsTarget = 20_000.0,
            baseInvestmentsTarget = 20_000.0,
            effectiveWants50 = 20_000.0,
            effectiveWants70 = 20_000.0,
            netAccrual50 = -15_000.0,
            netAccrual70 = -15_000.0,
            walletHistory = WantsWalletHistory(-12_000.0, 600_000.0, 12_000.0, m, 1, null, 0, 0.0, emptyList(), emptyList()),
            health = HealthCheckReport(
                fixedCostRatio = 0.70,
                fixedCostSeverity = HealthSeverity.CRITICAL,
                surplusRate = -0.05,
                surplusSeverity = HealthSeverity.CRITICAL,
                emergencyRunwayMonths = 0.71,
                emergencyRunwaySeverity = HealthSeverity.CRITICAL,
                requiredEmergencyFund = 490_000.0,
                ceilings = listOf(CeilingCheck("FOOD", "Food", 20_000.0, 0.20, 0.15, true))
            ),
            idleCash = IdleCashReport(490_000.0, 0.0, 15_000.0, false),
            debtRecovery = null,
            currentMonthAggregate = MonthlyAggregate(m, wants = 25_000.0)
        )
    }

    @Test
    fun `demo mode suppresses all critical and advisory notifications`() {
        val snap = testSnapshot(enabled = true)
        assertTrue(
            FinBrainNotificationEvaluator.evaluateCriticalImmediate(snap, isDemoMode = true, emptyMap()) { "₹$it" }.isEmpty()
        )
        assertTrue(
            FinBrainNotificationEvaluator.evaluateScheduledAdvisory(snap, isDemoMode = true, emptyMap()) { "₹$it" }.isEmpty()
        )
    }

    @Test
    fun `critical alerts respect monthly cooldown map`() {
        val snap = testSnapshot(enabled = true)
        val firstPass = FinBrainNotificationEvaluator.evaluateCriticalImmediate(
            snap,
            isDemoMode = false,
            cooldownsByRule = emptyMap()
        ) { "₹$it" }
        assertTrue(firstPass.isNotEmpty())

        val monthKey = YearMonth.from(snap.asOfDate).toString()
        val cooldowns = firstPass.associate { it.ruleKey to monthKey }
        val secondPass = FinBrainNotificationEvaluator.evaluateCriticalImmediate(
            snap,
            isDemoMode = false,
            cooldownsByRule = cooldowns
        ) { "₹$it" }
        assertTrue(secondPass.isEmpty())
    }

    @Test
    fun `world city matcher handles aliases and coordinate lookup offline`() {
        val cities = listOf(
            WorldCityEntry("Mumbai", "India", CityTier.TIER_1, aliases = listOf("Bombay"), lat = 19.0760, lng = 72.8777),
            WorldCityEntry("Pune", "India", CityTier.TIER_2, lat = 18.5204, lng = 73.8567)
        )

        val aliasMatch = WorldCityMatcher.findExactOrBest(cities, "Bombay", "India")
        assertNotNull(aliasMatch)
        assertEquals("Mumbai", aliasMatch!!.city)

        val nearbyPune = WorldCityMatcher.findNearestByCoordinates(cities, 18.55, 73.88, maxDistanceKm = 75.0)
        assertEquals("Pune", nearbyPune?.city)

        val tooFar = WorldCityMatcher.findNearestByCoordinates(cities, 28.61, 77.21, maxDistanceKm = 75.0)
        assertNull(tooFar)
    }
}
