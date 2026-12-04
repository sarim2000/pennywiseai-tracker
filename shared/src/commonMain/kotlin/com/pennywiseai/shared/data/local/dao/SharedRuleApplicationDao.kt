package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Query
import com.pennywiseai.shared.data.local.entity.SharedRuleApplicationEntity

data class SharedRuleUsage(val ruleId: String, val count: Int)

data class SharedRuleHistoryItem(
    val id: String,
    val ruleName: String,
    val appliedAtEpochMillis: Long,
    val categoryChanged: Boolean,
    val typeChanged: Boolean,
    val tagsChanged: Boolean = false
)

@Dao
interface SharedRuleApplicationDao {
    @Query(
        """
        SELECT a.* FROM shared_rule_applications a JOIN shared_transactions t ON t.id = a.transaction_id
        WHERE t.is_deleted = 0 AND (:ruleId IS NULL OR a.rule_id = :ruleId)
        ORDER BY a.applied_at_epoch_millis DESC, a.rowid DESC LIMIT 50
        """
    )
    suspend fun recent(ruleId: String?): List<SharedRuleApplicationEntity>

    @Query(
        """
        SELECT a.rule_id AS ruleId, COUNT(*) AS count FROM shared_rule_applications a
        JOIN shared_transactions t ON t.id = a.transaction_id WHERE t.is_deleted = 0 GROUP BY a.rule_id
        """
    )
    suspend fun usage(): List<SharedRuleUsage>

    @Query("SELECT * FROM shared_rule_applications WHERE transaction_id = :transactionId")
    suspend fun getByTransaction(transactionId: Long): List<SharedRuleApplicationEntity>
}
