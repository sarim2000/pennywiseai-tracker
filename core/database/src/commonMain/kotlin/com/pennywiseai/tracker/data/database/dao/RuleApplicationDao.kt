package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.tracker.data.database.entity.RuleApplicationEntity
import kotlinx.coroutines.flow.Flow

/** Reads that can outgrow one CursorWindow are @Transaction: see [TransactionDao] (#1500). */
@Dao
interface RuleApplicationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApplication(application: RuleApplicationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApplications(applications: List<RuleApplicationEntity>)

    @Query("DELETE FROM rule_applications WHERE transaction_id = :transactionId")
    suspend fun deleteApplicationsByTransaction(transactionId: String)

    @Query("SELECT COUNT(*) FROM rule_applications WHERE rule_id = :ruleId")
    suspend fun getApplicationCountForRule(ruleId: String): Int

    /** The rules that changed a transaction, by their current names, oldest first. */
    @Query(
        """
        SELECT r.name FROM rule_applications a JOIN transaction_rules r ON r.id = a.rule_id
        WHERE a.transaction_id = :transactionId GROUP BY r.id ORDER BY MIN(a.applied_at)
        """
    )
    fun observeRuleNamesForTransaction(transactionId: String): Flow<List<String>>

    @Query("DELETE FROM rule_applications")
    suspend fun deleteAllApplications()

    @Transaction
    @Query("SELECT * FROM rule_applications ORDER BY applied_at DESC")
    fun getAllApplications(): Flow<List<RuleApplicationEntity>>
}
