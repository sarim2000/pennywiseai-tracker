package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.tracker.data.database.entity.RuleApplicationEntity
import kotlinx.coroutines.flow.Flow
import java.time.LocalDateTime

/** Reads that can outgrow one CursorWindow are @Transaction: see [TransactionDao] (#1500). */
@Dao
interface RuleApplicationDao {

    @Query("SELECT * FROM rule_applications WHERE transaction_id = :transactionId ORDER BY applied_at DESC")
    suspend fun getApplicationsByTransaction(transactionId: String): List<RuleApplicationEntity>

    @Transaction
    @Query("SELECT * FROM rule_applications WHERE rule_id = :ruleId ORDER BY applied_at DESC")
    fun getApplicationsByRule(ruleId: String): Flow<List<RuleApplicationEntity>>

    @Query("SELECT * FROM rule_applications ORDER BY applied_at DESC LIMIT :limit")
    fun getRecentApplications(limit: Int): Flow<List<RuleApplicationEntity>>

    @Transaction
    @Query("SELECT * FROM rule_applications WHERE applied_at >= :startDate AND applied_at <= :endDate ORDER BY applied_at DESC")
    suspend fun getApplicationsInDateRange(
        startDate: LocalDateTime,
        endDate: LocalDateTime
    ): List<RuleApplicationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApplication(application: RuleApplicationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApplications(applications: List<RuleApplicationEntity>)

    @Delete
    suspend fun deleteApplication(application: RuleApplicationEntity)

    @Query("DELETE FROM rule_applications WHERE transaction_id = :transactionId")
    suspend fun deleteApplicationsByTransaction(transactionId: String)

    @Query("DELETE FROM rule_applications WHERE rule_id = :ruleId")
    suspend fun deleteApplicationsByRule(ruleId: String)

    @Query("SELECT COUNT(*) FROM rule_applications WHERE rule_id = :ruleId")
    suspend fun getApplicationCountForRule(ruleId: String): Int

    /** The rules that ran on a transaction, by their current names, oldest first (#1816). */
    @Query(
        """
        SELECT r.name FROM rule_applications a JOIN transaction_rules r ON r.id = a.rule_id
        WHERE a.transaction_id = :transactionId GROUP BY r.id ORDER BY MIN(a.applied_at)
        """
    )
    fun observeRuleNamesForTransaction(transactionId: String): Flow<List<String>>

    @Query("SELECT COUNT(DISTINCT transaction_id) FROM rule_applications WHERE rule_id = :ruleId")
    suspend fun getUniqueTransactionCountForRule(ruleId: String): Int

    @Query("DELETE FROM rule_applications WHERE applied_at < :beforeDate")
    suspend fun deleteOldApplications(beforeDate: LocalDateTime)

    @Query("DELETE FROM rule_applications")
    suspend fun deleteAllApplications()

    @Transaction
    @Query("SELECT * FROM rule_applications ORDER BY applied_at DESC")
    fun getAllApplications(): Flow<List<RuleApplicationEntity>>
}
