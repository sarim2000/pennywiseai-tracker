package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.pennywiseai.shared.data.local.entity.SharedRuleApplicationEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedRuleDao {
    @Query("SELECT * FROM shared_transaction_rules ORDER BY priority ASC")
    fun observeAll(): Flow<List<SharedRuleEntity>>

    @Query("SELECT * FROM shared_transaction_rules WHERE is_active = 1 ORDER BY priority ASC")
    suspend fun getActive(): List<SharedRuleEntity>

    @Query("SELECT * FROM shared_transaction_rules ORDER BY priority, created_at_epoch_millis, id")
    suspend fun listForReview(): List<SharedRuleEntity>

    @Query("SELECT * FROM shared_rule_applications WHERE rule_id = :ruleId ORDER BY id")
    suspend fun applicationsForReview(ruleId: String): List<SharedRuleApplicationEntity>

    @Upsert
    suspend fun upsert(rule: SharedRuleEntity)

    @Query("DELETE FROM shared_transaction_rules WHERE id = :ruleId")
    suspend fun deleteById(ruleId: String)
}
