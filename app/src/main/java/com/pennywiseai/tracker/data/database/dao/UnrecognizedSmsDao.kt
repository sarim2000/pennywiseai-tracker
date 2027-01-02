package com.pennywiseai.tracker.data.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for managing unrecognized SMS messages from potential financial providers.
 */
@Dao
interface UnrecognizedSmsDao {

    @Insert(onConflict = androidx.room3.OnConflictStrategy.IGNORE)
    suspend fun insert(sms: UnrecognizedSmsEntity): Long

    @Insert(onConflict = androidx.room3.OnConflictStrategy.IGNORE)
    suspend fun insertAll(smsList: List<UnrecognizedSmsEntity>): List<Long>

    @Query("SELECT * FROM unrecognized_sms WHERE is_deleted = 0 ORDER BY received_at DESC")
    fun getAllVisible(): Flow<List<UnrecognizedSmsEntity>>

    @Query("SELECT * FROM unrecognized_sms ORDER BY received_at DESC")
    fun getAllUnrecognizedSms(): Flow<List<UnrecognizedSmsEntity>>

    /** Everything Unrecognized SMS lists, reported or not. */
    @Query("SELECT COUNT(*) FROM unrecognized_sms WHERE is_deleted = 0")
    fun getVisibleCount(): Flow<Int>

    @Query("UPDATE unrecognized_sms SET reported = 1 WHERE id IN (:ids)")
    suspend fun markAsReported(ids: List<Long>)

    @Query("UPDATE unrecognized_sms SET is_deleted = 1 WHERE received_at < :cutoffDate")
    suspend fun deleteOldEntries(cutoffDate: LocalDateTime)

    @Query("UPDATE unrecognized_sms SET is_deleted = 1")
    suspend fun deleteAll()

    @Query("UPDATE unrecognized_sms SET is_deleted = 1 WHERE id = :id")
    suspend fun softDeleteById(id: Long)

    @Query("SELECT * FROM unrecognized_sms WHERE id = :id")
    suspend fun getById(id: Long): UnrecognizedSmsEntity?

    @Query("UPDATE unrecognized_sms SET is_deleted = 0, reported = 0, received_at = :receivedAt WHERE id = :id")
    suspend fun revive(id: Long, receivedAt: LocalDateTime)

    /** Every kept message about a payment since [since], hidden ones included. */
    @Query("SELECT * FROM unrecognized_sms WHERE received_at >= :since AND sms_body LIKE '%payment%' AND (sms_body LIKE '%received%' OR sms_body LIKE '%credit card payment%')")
    suspend fun getPaymentMessagesSince(since: LocalDateTime): List<UnrecognizedSmsEntity>

    @Query("SELECT * FROM unrecognized_sms WHERE sender = :sender AND sms_body = :smsBody LIMIT 1")
    suspend fun findBySenderAndBody(sender: String, smsBody: String): UnrecognizedSmsEntity?
}
