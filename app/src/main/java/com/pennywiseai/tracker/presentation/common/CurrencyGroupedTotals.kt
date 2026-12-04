package com.pennywiseai.tracker.presentation.common

import java.math.BigDecimal

/**
 * Data class to hold financial totals grouped by currency
 */
data class CurrencyGroupedTotals(
    val totalsByCurrency: Map<String, CurrencyTotals> = emptyMap(),
    val availableCurrencies: List<String> = emptyList(),
    val transactionCount: Int = 0
) {
    fun getTotalsForCurrency(currency: String): CurrencyTotals {
        return totalsByCurrency[currency] ?: CurrencyTotals(currency = currency)
    }

    fun hasAnyCurrency(): Boolean = availableCurrencies.isNotEmpty()

    fun getPrimaryCurrency(preferredCurrency: String): String {
        return when {
            availableCurrencies.contains(preferredCurrency) -> preferredCurrency
            availableCurrencies.isNotEmpty() -> availableCurrencies.first()
            else -> preferredCurrency
        }
    }
}

/**
 * Financial totals for a specific currency
 */
data class CurrencyTotals(
    val currency: String,
    val income: BigDecimal = BigDecimal.ZERO,
    val expenses: BigDecimal = BigDecimal.ZERO,
    val credit: BigDecimal = BigDecimal.ZERO,
    val transfer: BigDecimal = BigDecimal.ZERO,
    val investment: BigDecimal = BigDecimal.ZERO,
    val transactionCount: Int = 0,
    /**
     * [transfer] for a total across currencies: a transfer pair whose legs are in two
     * currencies counts only in its source leg's bucket. Each bucket alone keeps its
     * own leg in [transfer], as Home does for one currency.
     */
    val transferAcrossCurrencies: BigDecimal = transfer,
    /**
     * With one account in view: the transfers that arrive in it and the ones that
     * leave it, by each row's sign in that account's list. Null with no account in
     * view, where a transfer between two of the user's accounts has no one direction.
     */
    val transferIn: BigDecimal? = null,
    val transferOut: BigDecimal? = null,
) {
    /**
     * Net = true cash flow (income − expenses). Credit-card spend, transfers,
     * and investments are tracked as separate channels (see the home Cash-Flow
     * card) and intentionally aren't deducted here — otherwise Net wouldn't
     * reconcile with the user-visible Income and Expenses tiles.
     */
    val netBalance: BigDecimal
        get() = income - expenses
}
