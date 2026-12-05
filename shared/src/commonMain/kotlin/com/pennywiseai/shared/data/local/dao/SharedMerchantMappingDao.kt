package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedMerchantMappingDao {
    @Query("SELECT * FROM shared_merchant_mappings ORDER BY merchant_name")
    fun observeAll(): Flow<List<SharedMerchantMappingEntity>>

    @Query("""
        SELECT * FROM shared_merchant_mappings WHERE TRIM(merchant_name) = TRIM(:merchantName) COLLATE NOCASE
        ORDER BY updated_at_epoch_millis DESC, merchant_name LIMIT 1
    """)
    suspend fun getByMerchant(merchantName: String): SharedMerchantMappingEntity?

    @Query("""
        SELECT * FROM shared_merchant_mappings WHERE TRIM(merchant_name) = TRIM(:merchantName) COLLATE NOCASE
        ORDER BY updated_at_epoch_millis DESC, merchant_name
    """)
    suspend fun matchingMappings(merchantName: String): List<SharedMerchantMappingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(mapping: SharedMerchantMappingEntity)

    @Query("DELETE FROM shared_merchant_mappings WHERE merchant_name = :merchantName")
    suspend fun delete(merchantName: String)
}
