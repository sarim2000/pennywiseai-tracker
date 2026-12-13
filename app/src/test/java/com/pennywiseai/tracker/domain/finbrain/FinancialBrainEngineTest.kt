package com.pennywiseai.tracker.domain.finbrain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class FinancialBrainEngineTest {

    private fun sampleProfile(
        liquidCash: Double = 300_000.0,
        model: BudgetingModelId = BudgetingModelId.BALANCED_50_30_20
    ) = FinBrainProfile(
        enabled = true,
        birthdate = LocalDate.of(1998, 5, 10),
        cityName = "Bengaluru",
        cityCountry = "India",
        cityTier = CityTier.TIER_1,
        liquidCash = liquidCash,
        activeModel = model
    )

    @Test
    fun `undershoot credits 50 pct normally and up to 70 pct only to prevent wants debt`() {
        val m1 = YearMonth.of(2026, 1)
        val m2 = YearMonth.of(2026, 2)
        // Model: 50/30/20 on 100k -> base Needs 50k, base Wants 30k.
        // m1 Needs 30k (undershoot 20k): 50% gives 40k allowance; Wants spent 30k -> +10k wallet.
        // m2 Needs 30k (undershoot 20k): normal allowance 40k; Wants spent 52k -> +10k + 52k? Wait: 10k + 40k - 52k = -2k -> boost adds 2k (within extra 20% = 4k) -> ending wallet 0!
        val txns = listOf(
            NormalizedTransaction(1L, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = m1.atDay(1)),
            NormalizedTransaction(2L, 30_000.0, "Rent", category = "Rent", type = NormalizedTxnType.EXPENSE, date = m1.atDay(2), tags = setOf("NEEDS")),
            NormalizedTransaction(3L, 30_000.0, "Trip", category = "Travel", type = NormalizedTxnType.EXPENSE, date = m1.atDay(10), tags = setOf("WANTS")),

            NormalizedTransaction(4L, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = m2.atDay(1)),
            NormalizedTransaction(5L, 30_000.0, "Rent", category = "Rent", type = NormalizedTxnType.EXPENSE, date = m2.atDay(2), tags = setOf("NEEDS")),
            NormalizedTransaction(6L, 52_000.0, "Laptop", category = "Shopping", type = NormalizedTxnType.EXPENSE, date = m2.atDay(15), tags = setOf("WANTS"))
        )

        val snapshot = FinancialBrainEngine.evaluate(
            transactions = txns,
            profile = sampleProfile(),
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            countCreditCardAsExpense = false,
            asOfDate = m2.atDay(28)
        )

        assertEquals(0.0, snapshot.walletHistory.currentWallet, 1e-6)
        assertEquals(1, snapshot.walletHistory.boost70MonthsUsed)
    }

    @Test
    fun `positive rollover caps at 30 months and sweeps excess to investments`() {
        val profile = sampleProfile(liquidCash = 1_000_000.0, model = BudgetingModelId.BALANCED_50_30_20)
        val start = YearMonth.of(2023, 1)
        val txns = mutableListOf<NormalizedTransaction>()
        var id = 1L
        for (i in 0 until 36) {
            val ym = start.plusMonths(i.toLong())
            // Income 100k, Needs 50k, Wants 0 -> accrues 30k/mo -> 36 * 30k = 1,080k vs 30 * 30k cap = 900k.
            txns += NormalizedTransaction(id++, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = ym.atDay(1))
            txns += NormalizedTransaction(id++, 50_000.0, "Rent", category = "Rent", type = NormalizedTxnType.EXPENSE, date = ym.atDay(2), tags = setOf("NEEDS"))
        }

        val endYm = start.plusMonths(35)
        val snapshot = FinancialBrainEngine.evaluate(
            transactions = txns,
            profile = profile,
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            countCreditCardAsExpense = false,
            asOfDate = endYm.atDay(28)
        )

        assertEquals(900_000.0, snapshot.walletHistory.currentWalletCap, 1e-6)
        assertEquals(900_000.0, snapshot.walletHistory.currentWallet, 1e-6)
        assertEquals(180_000.0, snapshot.walletHistory.totalSweptToInvestments, 1e-6)
    }

    @Test
    fun `negative rollover is unbounded and populates debt recovery coach`() {
        val m1 = YearMonth.of(2026, 1)
        val m2 = YearMonth.of(2026, 2)
        val txns = listOf(
            NormalizedTransaction(1L, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = m1.atDay(1)),
            NormalizedTransaction(2L, 50_000.0, "Rent", category = "Rent", type = NormalizedTxnType.EXPENSE, date = m1.atDay(2), tags = setOf("NEEDS")),
            NormalizedTransaction(3L, 150_000.0, "Bike", category = "Shopping", type = NormalizedTxnType.EXPENSE, date = m1.atDay(10), tags = setOf("WANTS")),

            NormalizedTransaction(4L, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = m2.atDay(1)),
            NormalizedTransaction(5L, 50_000.0, "Rent", category = "Rent", type = NormalizedTxnType.EXPENSE, date = m2.atDay(2), tags = setOf("NEEDS")),
            NormalizedTransaction(6L, 10_000.0, "Dining", category = "Food & Dining", type = NormalizedTxnType.EXPENSE, date = m2.atDay(8), tags = setOf("WANTS"))
        )

        val snapshot = FinancialBrainEngine.evaluate(
            transactions = txns,
            profile = sampleProfile(liquidCash = 400_000.0),
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            countCreditCardAsExpense = false,
            asOfDate = m2.atDay(28)
        )

        // m1 ended at 30k - 150k = -120k; m2 adds (30k - 10k) = +20k -> -100k debt.
        assertEquals(-100_000.0, snapshot.walletHistory.currentWallet, 1e-6)
        val plan = snapshot.debtRecovery
        assertNotNull(plan)
        assertEquals(100_000.0, plan!!.debtAmount, 1e-6)
        assertEquals("Bike", plan.topDrivers.first().merchantName)
    }

    @Test
    fun `idle cash alerts only when free liquid cash above runway and wallet exceeds buffer`() {
        val m1 = YearMonth.of(2026, 1)
        val txns = listOf(
            NormalizedTransaction(1L, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = m1.atDay(1)),
            NormalizedTransaction(2L, 40_000.0, "Needs", category = "Rent", type = NormalizedTxnType.EXPENSE, date = m1.atDay(2), tags = setOf("NEEDS")),
            NormalizedTransaction(3L, 35_000.0, "Wants", category = "Travel", type = NormalizedTxnType.EXPENSE, date = m1.atDay(4), tags = setOf("WANTS"))
        )
        // Required EF = 7 * 40k = 280k. Wants wallet: 30k + 0.5*10k - 35k = 0.
        // Buffer = max(15% of 100k = 15k, 10k) = 15k. With 350k liquid cash, idle = 70k > 15k.
        val snapshot = FinancialBrainEngine.evaluate(
            transactions = txns,
            profile = sampleProfile(liquidCash = 350_000.0),
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            countCreditCardAsExpense = false,
            asOfDate = m1.atDay(28)
        )

        assertEquals(280_000.0, snapshot.idleCash.reservedCash, 1e-6)
        assertEquals(70_000.0, snapshot.idleCash.idleCash, 1e-6)
        assertTrue(snapshot.idleCash.shouldAlert)
    }

    @Test
    fun `isolated one-time spike is smoothed out of ongoing baseline while debited from wallet`() {
        val start = YearMonth.of(2025, 7)
        val txns = mutableListOf<NormalizedTransaction>()
        var id = 1L
        for (i in 0 until 6) {
            val ym = start.plusMonths(i.toLong())
            txns += NormalizedTransaction(id++, 100_000.0, "Salary", category = "Salary", type = NormalizedTxnType.INCOME, date = ym.atDay(1))
            txns += NormalizedTransaction(id++, 40_000.0, "Rent", category = "Rent", type = NormalizedTxnType.EXPENSE, date = ym.atDay(2), tags = setOf("NEEDS"), isRecurring = true)
            txns += NormalizedTransaction(id++, 10_000.0, "Dining", category = "Food & Dining", type = NormalizedTxnType.EXPENSE, date = ym.atDay(10), tags = setOf("WANTS"), isRecurring = false)
        }
        // Isolated 1-time 120k laptop purchase in month 2 (isRecurring = false).
        txns += NormalizedTransaction(
            id++, 120_000.0, "Laptop Store", category = "Electronics",
            type = NormalizedTxnType.EXPENSE, date = start.plusMonths(2).atDay(15),
            tags = setOf("WANTS"), isRecurring = false
        )

        val snapshot = FinancialBrainEngine.evaluate(
            transactions = txns,
            profile = sampleProfile(liquidCash = 400_000.0),
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            countCreditCardAsExpense = false,
            asOfDate = start.plusMonths(5).atDay(28)
        )

        // Baseline excludes current partial Dec (latest txn Dec 10 < 28) -> 5 completed months (Jul..Nov),
        // and filters out the isolated 120k spike (120k / 5 = 24k/mo) while keeping routine avgWants at 10k/mo.
        assertEquals(10_000.0, snapshot.baseline.avgWants, 1e-6)
        assertEquals(24_000.0, snapshot.baseline.smoothedOneTimeWantsSpikes, 1e-6)
        // Wallet history still debits the 120k splurge across all 6 months:
        // Base accrual +25k/mo * 6 = +150k, minus 120k spike = 30k, plus 2 months (Sep/Oct)
        // of automatic 2k Needs-undershoot debt-prevention boost while wallet was negative = 34k!
        assertEquals(34_000.0, snapshot.walletHistory.currentWallet, 1e-6)
    }

    @Test
    fun `sinking funds and upcoming unpaid bills protect emergency runway and reserved cash`() {
        val m1 = YearMonth.of(2026, 1)
        val txns = listOf(
            NormalizedTransaction(1L, 100_000.0, "Sal", category = "Salary", type = NormalizedTxnType.INCOME, date = m1.atDay(1)),
            NormalizedTransaction(2L, 35_000.0, "Needs", category = "Rent", type = NormalizedTxnType.EXPENSE, date = m1.atDay(2), tags = setOf("NEEDS"))
        )
        val profile = sampleProfile(liquidCash = 300_000.0, model = BudgetingModelId.BALANCED_50_30_20).copy(
            sinkingFunds = listOf(
                SinkingFundItem("sf1", "Insurance", 24_000.0, 12, ExpenseBucket.NEEDS), // +2k/mo Needs
                SinkingFundItem("sf2", "Phone", 36_000.0, 36, ExpenseBucket.WANTS)       // +1k/mo Wants
            )
        )
        val snapshot = FinancialBrainEngine.evaluate(
            transactions = txns,
            profile = profile,
            currencyCode = "INR",
            inrPerCurrencyUnit = 1.0,
            countCreditCardAsExpense = false,
            asOfDate = m1.atDay(28),
            upcomingBillsRemainingThisMonth = 15_000.0
        )

        assertEquals(2_000.0, snapshot.monthlySinkingNeeds, 1e-6)
        assertEquals(1_000.0, snapshot.monthlySinkingWants, 1e-6)
        // Effective monthly needs = 35k + 2k = 37k -> requiredEF = 7 * 37k = 259k.
        assertEquals(259_000.0, snapshot.health.requiredEmergencyFund, 1e-6)
        // Reserved cash includes EF (259k) + positive wallet + upcoming bills (15k).
        assertTrue(snapshot.idleCash.reservedCash >= 259_000.0 + 15_000.0)
    }
}
