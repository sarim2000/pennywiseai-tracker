package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity

@Dao
interface SharedMerchantAliasDao {
    @Query("SELECT * FROM shared_merchant_aliases ORDER BY merchant_key")
    suspend fun list(): List<SharedMerchantAliasEntity>

    @Query("SELECT * FROM shared_merchant_aliases WHERE merchant_key IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<SharedMerchantAliasEntity>

    @Query("SELECT DISTINCT merchant_name FROM shared_transactions WHERE is_deleted = 0 AND transaction_type != 'TRANSFER' ORDER BY merchant_name")
    suspend fun liveMerchantNames(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: SharedMerchantAliasEntity)

    @Query("DELETE FROM shared_merchant_aliases WHERE merchant_key = :merchantKey")
    suspend fun delete(merchantKey: String)
}
