package com.pennywiseai.tracker.data.finbrain

import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.dao.ExchangeRateDao
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-first currency conversion helper for Financial Brain.
 *
 * Strictly obeys Hard Constraint #2 (never mix currencies) and never forces network
 * calls during calculation. Only reads cached/custom Room rates + static offline
 * INR reference rates, and optionally asks `CurrencyConversionService` to refresh
 * rates in the background when online enrichment is enabled.
 */
@Singleton
class OfflineFxHelper @Inject constructor(
    private val exchangeRateDao: ExchangeRateDao,
    private val currencyConversionService: CurrencyConversionService,
    private val cityCostIndexProvider: CityCostIndexProvider
) {

    /**
     * Approximate static reference rates (INR per 1 unit of foreign currency) used ONLY
     * as a last-resort fallback to classify non-INR net income into Engel's Law INR bands
     * when offline and no cached Room rate exists.
     */
    private val staticInrPerUnit = mapOf(
        "INR" to 1.0,
        "USD" to 84.5,
        "EUR" to 91.5,
        "GBP" to 107.0,
        "AED" to 23.0,
        "SGD" to 63.0,
        "CAD" to 61.0,
        "AUD" to 55.5,
        "JPY" to 0.56,
        "CHF" to 96.0,
        "SAR" to 22.5,
        "KWD" to 275.0,
        "QAR" to 23.2,
        "THB" to 2.45,
        "MYR" to 19.0,
        "JOD" to 119.0,
        "LKR" to 0.28,
        "NPR" to 0.625,
        "NZD" to 50.0,
        "HKD" to 10.8,
        "CNY" to 11.7
    )

    suspend fun getOfflineRateOrNull(fromCurrency: String, toCurrency: String): Double? {
        val from = fromCurrency.uppercase()
        val to = toCurrency.uppercase()
        if (from == to) return 1.0

        exchangeRateDao.getExchangeRateIgnoringExpiry(from, to)?.rate?.toDouble()?.let {
            if (it > 0.0) return it
        }
        exchangeRateDao.getExchangeRateIgnoringExpiry(to, from)?.rate?.toDouble()?.let {
            if (it > 0.0) return 1.0 / it
        }
        return null
    }

    suspend fun convertOfflineOrNull(
        amount: BigDecimal,
        fromCurrency: String,
        toCurrency: String
    ): Double? {
        val rate = getOfflineRateOrNull(fromCurrency, toCurrency) ?: return null
        return amount.toDouble() * rate
    }

    suspend fun inrPerUnit(currencyCode: String): Double {
        val code = currencyCode.uppercase()
        if (code == "INR") return 1.0
        getOfflineRateOrNull(code, "INR")?.let { return it }
        return staticInrPerUnit[code] ?: 1.0
    }

    suspend fun refreshRatesIfOnline(currencies: List<String>, allowOnlineEnrichment: Boolean) {
        if (!allowOnlineEnrichment || currencies.size < 2) return
        if (!cityCostIndexProvider.hasInternetConnection()) return
        runCatching {
            currencyConversionService.refreshExchangeRatesForAccount(currencies)
        }
    }
}
