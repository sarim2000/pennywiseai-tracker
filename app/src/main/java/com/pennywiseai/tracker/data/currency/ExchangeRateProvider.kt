package com.pennywiseai.tracker.data.currency

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject

/**
 * Interface for exchange rate providers
 */
interface ExchangeRateProvider {
    suspend fun fetchExchangeRate(fromCurrency: String, toCurrency: String): BigDecimal?
    suspend fun fetchAllExchangeRates(baseCurrency: String): Map<String, BigDecimal>?
    suspend fun fetchAllExchangeRatesWithMetadata(baseCurrency: String): ExchangeRateResponseWithMetadata?
    fun getProviderName(): String
    suspend fun getSupportedCurrencies(): List<String>
}

/**
 * Implementation using the free ExchangeRate-API
 * Uses https://open.er-api.com/v6/latest/ endpoint
 */
class FreeExchangeRateProvider @Inject constructor() : ExchangeRateProvider {

    private val client = HttpClient(OkHttp) {
        // Bound every request so a hung socket can't stall callers indefinitely —
        // important because rate fetches are serialized on a shared mutex, so one
        // stuck request would otherwise block all currency conversions.
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 20_000
        }
        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
                isLenient = true
                coerceInputValues = true
            })
        }
    }

    override suspend fun fetchExchangeRate(fromCurrency: String, toCurrency: String): BigDecimal? {
        if (fromCurrency.equals(toCurrency, ignoreCase = true)) {
            return BigDecimal.ONE
        }

        return try {
            // For direct conversion, fetch all rates for the base currency
            val rates = fetchAllExchangeRates(fromCurrency)
            rates?.get(toCurrency.uppercase())
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            println("Failed to fetch exchange rate from API: ${e.message}")
            null
        }
    }

    override suspend fun fetchAllExchangeRates(baseCurrency: String): Map<String, BigDecimal>? {
        val response = fetchAllExchangeRatesWithMetadata(baseCurrency)
        return response?.rates
    }

    override suspend fun fetchAllExchangeRatesWithMetadata(baseCurrency: String): ExchangeRateResponseWithMetadata? {
        return try {
            withContext(Dispatchers.IO) {
                val response = client.get("https://open.er-api.com/v6/latest/${baseCurrency.uppercase()}") {
                    header("User-Agent", "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}/1.0")
                }

                val exchangeRateResponse: ExchangeRateApiResponse = response.body()

                if (exchangeRateResponse.result == "success") {
                    ExchangeRateResponseWithMetadata(
                        rates = exchangeRateResponse.rates.mapValues { (_, rate) ->
                            BigDecimal(rate).setScale(6, RoundingMode.HALF_UP)
                        },
                        nextUpdateTimeUnix = exchangeRateResponse.time_next_update_unix,
                        lastUpdateTimeUnix = exchangeRateResponse.time_last_update_unix,
                        provider = exchangeRateResponse.provider,
                        baseCurrency = exchangeRateResponse.base_code
                    )
                } else {
                    println("Exchange rate API returned result='${exchangeRateResponse.result}' base='${exchangeRateResponse.base_code}'")
                    null
                }
            }
        } catch (e: Exception) {
            // A replaced widget worker cancels us mid-request. That's not the API
            // failing, and returning null would arm the 5-minute fetch cooldown.
            currentCoroutineContext().ensureActive()
            println("Failed to fetch exchange rates from API: ${e.message}")
            null
        }
    }

    override fun getProviderName(): String {
        return "ExchangeRate-API"
    }

    override suspend fun getSupportedCurrencies(): List<String> {
        return try {
            val rates = fetchAllExchangeRates("USD")
            rates?.keys?.toList() ?: listOf(
                "AED", "USD", "EUR", "GBP", "INR", "THB", "MYR", "SGD", "KWD", "KRW",
                "CAD", "MXN", "AUD", "JPY", "CNY", "NPR", "ETB"
            )
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            listOf(
                "AED", "USD", "EUR", "GBP", "INR", "THB", "MYR", "SGD", "KWD", "KRW",
                "CAD", "MXN", "AUD", "JPY", "CNY", "NPR", "ETB"
            )
        }
    }
}

/**
 * Data class for parsing ExchangeRate-API response
 */
@Serializable
data class ExchangeRateApiResponse(
    val result: String,
    val provider: String,
    val documentation: String,
    val terms_of_use: String,
    val time_last_update_unix: Long,
    val time_last_update_utc: String,
    val time_next_update_unix: Long,
    val time_next_update_utc: String,
    val time_eol_unix: Long,
    val base_code: String,
    val rates: Map<String, Double>
)

/**
 * Extended response data class that includes the full API response with timestamps
 */
data class ExchangeRateResponseWithMetadata(
    val rates: Map<String, BigDecimal>,
    val nextUpdateTimeUnix: Long,
    val lastUpdateTimeUnix: Long,
    val provider: String,
    val baseCurrency: String
)

/**
 * Factory for creating exchange rate providers
 */
object ExchangeRateProviderFactory {
    fun createProvider(): ExchangeRateProvider {
        return FreeExchangeRateProvider()
    }
}