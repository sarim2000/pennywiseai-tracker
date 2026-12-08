package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedAccountItem
import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.SharedSubscriptionItem
import kotlin.math.abs

/** One currency's total. A list of these is never collapsed into one figure. */
data class CurrencyTotal(val currency: String, val amountMinor: Long)

/**
 * A total in [currency], plus the amounts that had no stored rate into it. Those
 * are never added in: the UI shows them as their own lines ("+ $12.50").
 */
data class ConvertedTotal(
    val currency: String,
    val amountMinor: Long,
    val unconverted: List<CurrencyTotal>,
    val isTotalUnavailable: Boolean
) {
    constructor(currency: String, amountMinor: Long, unconverted: List<CurrencyTotal>) :
        this(currency, amountMinor, unconverted, false)
}

/**
 * Converts into [baseCurrency] with the stored rates. [ratesToBase] maps a currency
 * code to how many [baseCurrency] units one unit of it buys, in micros. Amounts are
 * in each currency's own minor units ([MinorUnits]: JOD x 1000, INR x 100), so a
 * conversion also moves between the two scales.
 */
class CurrencyConverter(val baseCurrency: String, private val ratesToBase: Map<String, Long>) {

    /**
     * [amountMinor] in [baseCurrency], or null when there's no rate for [currency] or the
     * figure is out of range (see applyRate): such an amount stays unconverted.
     */
    fun convert(amountMinor: Long, currency: String): Long? {
        if (currency.equals(baseCurrency, ignoreCase = true)) return amountMinor
        val rate = ratesToBase[currency.uppercase()] ?: return null
        // amountMinor / from x rate / 1e6 x to: the scale change folds into the divisor
        // (1e5, 1e6 or 1e7; factors are 100 or 1000), so there is one rounding.
        return applyRate(amountMinor, rate, MICROS * MinorUnits.factor(currency) / MinorUnits.factor(baseCurrency))
    }

    /**
     * Sum of [transactions] in [baseCurrency]. Each one is converted (and rounded)
     * on its own, the same way charts and breakdowns convert them, so every figure
     * built from the same rows agrees. Rows with no rate stay per currency.
     */
    fun totalOf(transactions: List<SharedRecentTransactionItem>): ConvertedTotal =
        sumConverted(transactions.map { it.currency to it.amountMinor })

    /** Spend of [transactions] in [baseCurrency], a refund counting negative ([PeriodSpending.spendMinor]). */
    fun spendTotalOf(transactions: List<SharedRecentTransactionItem>): ConvertedTotal =
        sumConverted(transactions.mapNotNull { t -> PeriodSpending.spendMinor(t)?.let { t.currency to it } })

    private fun sumConverted(amounts: List<Pair<String, Long>>): ConvertedTotal {
        var sum = 0L
        val unconverted = mutableListOf<Pair<String, Long>>()
        for ((currency, amountMinor) in amounts) {
            val converted = convert(amountMinor, currency)
            if (converted == null) {
                unconverted += currency to amountMinor
            } else {
                sum = checkedAdd(sum, converted) ?: return unavailable(amounts)
            }
        }
        val leftOver = checkedCurrencyTotals(unconverted) ?: return unavailable(amounts)
        return ConvertedTotal(baseCurrency, sum, nonZero(leftOver))
    }

    /** income - expense, from the two already-converted totals (no second rounding). */
    fun net(income: ConvertedTotal, expense: ConvertedTotal): ConvertedTotal {
        val difference = checkedSubtract(income.amountMinor, expense.amountMinor)
        if (income.isTotalUnavailable || expense.isTotalUnavailable || difference == null) return unavailable()
        val expenseOutsideBase = expense.unconverted.map {
            it.currency to (checkedSubtract(0, it.amountMinor) ?: return unavailable())
        }
        val unconverted = checkedCurrencyTotals(income.unconverted.map { it.currency to it.amountMinor } + expenseOutsideBase)
            ?: return unavailable()
        return ConvertedTotal(
            baseCurrency,
            difference,
            nonZero(unconverted)
        )
    }

    private fun unavailable(amounts: List<Pair<String, Long>> = emptyList()): ConvertedTotal =
        ConvertedTotal(
            baseCurrency, 0, nonZero(checkedCurrencyTotals(amounts).orEmpty()),
            isTotalUnavailable = true
        )

    /** [period]'s sides each converted on their own, and net taken from the two (one rounding each). */
    fun totalsOf(period: PeriodTotals): ConvertedPeriodTotals {
        val spent = spendTotalOf(period.spendRows)
        val income = sumConverted(period.incomeRows.mapNotNull { row ->
            PeriodSpending.incomeMinor(row)?.let { row.currency to it }
        })
        return ConvertedPeriodTotals(spent, income, net(income, spent))
    }

    private fun nonZero(totals: List<CurrencyTotal>) = totals.filter { it.amountMinor != 0L }

    private fun checkedCurrencyTotals(amounts: List<Pair<String, Long>>): List<CurrencyTotal>? {
        val totals = linkedMapOf<String, Long>()
        for ((currency, amount) in amounts) {
            totals[currency] = checkedAdd(totals[currency] ?: 0L, amount) ?: return null
        }
        return totals.map { (currency, amount) -> CurrencyTotal(currency, amount) }
    }

    companion object {
        private const val MICROS = 1_000_000L

        private fun checkedAdd(first: Long, second: Long): Long? =
            if ((second > 0 && first > Long.MAX_VALUE - second) || (second < 0 && first < Long.MIN_VALUE - second)) {
                null
            } else {
                first + second
            }

        private fun checkedSubtract(first: Long, second: Long): Long? =
            if ((second > 0 && first < Long.MIN_VALUE + second) || (second < 0 && first > Long.MAX_VALUE + second)) {
                null
            } else {
                first - second
            }

        /**
         * Builds the base-currency rate map from stored (from, to, rateMicros) rows.
         * A direct X->base row wins; otherwise a base->X row is inverted.
         */
        fun fromRates(baseCurrency: String, rates: List<Triple<String, String, Long>>): CurrencyConverter {
            val base = baseCurrency.uppercase()
            val map = mutableMapOf<String, Long>()
            rates.filter { it.second.equals(base, true) && it.third > 0 }
                .forEach { map[it.first.uppercase()] = it.third }
            rates.filter { it.first.equals(base, true) && it.third > 0 }
                .forEach { map.getOrPut(it.second.uppercase()) { (MICROS * MICROS + it.third / 2) / it.third } }
            return CurrencyConverter(base, map)
        }

        /** 900,000 units per unit: |r| < 1e7 times this stays under Long.MAX_VALUE. */
        private const val MAX_RATE_MICROS = 900_000L * MICROS

        /**
         * amountMinor x rateMicros / [divisor], rounded once, half away from zero, or null when
         * the rate is past [MAX_RATE_MICROS] or the result doesn't fit a Long (commonMain has
         * no multiplyExact, so both are checked by hand). Splitting the amount
         * (q x divisor + r) keeps r x rate in range.
         */
        private fun applyRate(amountMinor: Long, rateMicros: Long, divisor: Long): Long? {
            if (rateMicros <= 0 || rateMicros > MAX_RATE_MICROS) return null
            val q = amountMinor / divisor
            val r = amountMinor % divisor
            if (abs(q) > Long.MAX_VALUE / rateMicros) return null
            val whole = q * rateMicros
            val part = r * rateMicros
            val half = if (part < 0) -divisor / 2 else divisor / 2
            val rounded = (part + half) / divisor
            // whole and rounded share the amount's sign, so only that direction can overflow.
            if (if (whole > 0) rounded > Long.MAX_VALUE - whole else rounded < Long.MIN_VALUE - whole) return null
            return whole + rounded
        }
    }
}

/**
 * Money math the iOS screens share, so every screen totals and rounds the same
 * way. Never sums across currencies (AGENTS.md hard constraint #2): totals come
 * back one per currency, in first-seen order.
 */
object MoneyTotals {

    /** Net balance per currency. A card's balance is money owed, so it subtracts. */
    fun accountTotals(accounts: List<SharedAccountItem>): List<CurrencyTotal> =
        byCurrency(accounts.map { it.currency to if (it.isCreditCard) -it.balanceMinor else it.balanceMinor })

    /** Monthly cost of the active subscriptions, per currency. */
    fun activeSubscriptionTotals(subscriptions: List<SharedSubscriptionItem>): List<CurrencyTotal> =
        byCurrency(subscriptions.filter { isActiveSubscription(it.state) }.map { it.currency to it.amountMinor })

    /** The entity stores "ACTIVE"; compare case-insensitively so "active" can't slip through as inactive. */
    fun isActiveSubscription(state: String): Boolean = state.equals("ACTIVE", ignoreCase = true)

    /**
     * Whole percent of a budget used, rounded down like Android (99.6% reads 99%,
     * never "100% used" before the limit is hit). 0 when there is no limit.
     */
    fun percentUsed(spentMinor: Long, limitMinor: Long): Int =
        if (limitMinor <= 0) 0 else (spentMinor * 100 / limitMinor).toInt()

    /** Each currency's total of [transactions]. */
    fun transactionTotals(transactions: List<SharedRecentTransactionItem>): List<CurrencyTotal> =
        byCurrency(transactions.map { it.currency to it.amountMinor })

    fun incomeTotals(transactions: List<SharedRecentTransactionItem>): List<CurrencyTotal> =
        byCurrency(transactions.mapNotNull { row -> PeriodSpending.incomeMinor(row)?.let { row.currency to it } })

    /** Each currency's spend of [transactions], a refund counting negative ([PeriodSpending.spendMinor]). */
    fun spendTotals(transactions: List<SharedRecentTransactionItem>, includeCardSpend: Boolean = false): List<CurrencyTotal> =
        byCurrency(transactions.mapNotNull { t -> PeriodSpending.spendMinor(t, includeCardSpend)?.let { t.currency to it } })

    /** income - expense, per currency. */
    fun netTotals(income: List<CurrencyTotal>, expense: List<CurrencyTotal>): List<CurrencyTotal> =
        byCurrency(income.map { it.currency to it.amountMinor } + expense.map { it.currency to -it.amountMinor })

    private fun byCurrency(entries: List<Pair<String, Long>>): List<CurrencyTotal> =
        entries.groupBy({ it.first }, { it.second })
            .map { (currency, amounts) -> CurrencyTotal(currency, amounts.sum()) }
}
