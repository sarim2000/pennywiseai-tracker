package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.tracker.data.database.entity.ExchangeRateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExchangeRateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExchangeRate(exchangeRate: ExchangeRateEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExchangeRates(exchangeRates: List<ExchangeRateEntity>)

    @Query("SELECT * FROM exchange_rates WHERE from_currency = :fromCurrency AND to_currency = :toCurrency AND expires_at > :currentTime")
    suspend fun getExchangeRate(fromCurrency: String, toCurrency: String, currentTime: LocalDateTime = currentDateTime()): ExchangeRateEntity?

    @Query("SELECT * FROM exchange_rates WHERE from_currency = :fromCurrency AND expires_at > :currentTime")
    suspend fun getExchangeRatesForCurrency(fromCurrency: String, currentTime: LocalDateTime = currentDateTime()): List<ExchangeRateEntity>

    @Query("DELETE FROM exchange_rates WHERE updated_at < :expiryTime")
    suspend fun deleteExpiredRates(expiryTime: LocalDateTime): Int

    @Query("SELECT COUNT(*) FROM exchange_rates WHERE from_currency = :fromCurrency AND to_currency = :toCurrency AND expires_at > :currentTime")
    suspend fun hasValidRate(fromCurrency: String, toCurrency: String, currentTime: LocalDateTime = currentDateTime()): Int

    @Query("SELECT * FROM exchange_rates ORDER BY updated_at DESC LIMIT 1")
    suspend fun getLatestRate(): ExchangeRateEntity?

    // Get all unique currencies that have exchange rates
    @Query("SELECT DISTINCT from_currency FROM exchange_rates WHERE expires_at > :currentTime")
    suspend fun getAvailableCurrencies(currentTime: LocalDateTime = currentDateTime()): List<String>

    @Query("SELECT MAX(expires_at_unix) FROM exchange_rates WHERE from_currency = :fromCurrency")
    suspend fun getMaxExpiryTimeUnix(fromCurrency: String): Long?

    // Unified Currency Mode support

    @Query("SELECT * FROM exchange_rates WHERE from_currency = :fromCurrency AND to_currency = :toCurrency")
    suspend fun getExchangeRateIgnoringExpiry(fromCurrency: String, toCurrency: String): ExchangeRateEntity?

    @Query("UPDATE exchange_rates SET is_custom_rate = 0 WHERE from_currency = :fromCurrency AND to_currency = :toCurrency")
    suspend fun clearCustomRateFlag(fromCurrency: String, toCurrency: String)

    @Query("UPDATE exchange_rates SET is_custom_rate = 0 WHERE is_custom_rate = 1")
    suspend fun clearAllCustomRateFlags()

    @Query("SELECT * FROM exchange_rates WHERE from_currency IN (:currencies) OR to_currency IN (:currencies) ORDER BY from_currency, to_currency")
    suspend fun getRatesForCurrencies(currencies: List<String>): List<ExchangeRateEntity>

    @Query("SELECT * FROM exchange_rates ORDER BY from_currency, to_currency")
    fun getAllRatesFlow(): Flow<List<ExchangeRateEntity>>

    @Query("DELETE FROM exchange_rates")
    suspend fun deleteAllRates()
}
