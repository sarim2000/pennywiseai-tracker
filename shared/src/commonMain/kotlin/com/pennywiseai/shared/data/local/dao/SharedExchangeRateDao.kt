package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.shared.data.local.entity.SharedExchangeRateEntity
import kotlinx.coroutines.flow.Flow

@Dao
abstract class SharedExchangeRateDao {
    @Query("SELECT * FROM shared_exchange_rates ORDER BY updated_at_epoch_millis DESC")
    abstract fun observeAll(): Flow<List<SharedExchangeRateEntity>>

    @Query("SELECT * FROM shared_exchange_rates WHERE from_currency = :fromCurrency AND to_currency = :toCurrency LIMIT 1")
    abstract suspend fun getRate(fromCurrency: String, toCurrency: String): SharedExchangeRateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsert(rate: SharedExchangeRateEntity): Long

    @Query("DELETE FROM shared_exchange_rates WHERE expires_at_epoch_millis < :epochMillis")
    abstract suspend fun deleteExpired(epochMillis: Long)

    @Query("DELETE FROM shared_exchange_rates WHERE from_currency = :from AND to_currency = :to AND is_custom_rate = 1")
    abstract suspend fun removeCustom(from: String, to: String)

    @Transaction
    open suspend fun refreshMarketRates(rows: List<SharedExchangeRateEntity>) {
        for (row in rows) {
            val previous = getRate(row.fromCurrency, row.toCurrency)
            if (previous?.isCustomRate != true && (previous == null || previous.updatedAtEpochMillis <= row.updatedAtEpochMillis)) {
                upsert(row)
            }
        }
    }
}
