package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionGroupDao {

    @Insert
    suspend fun insertGroup(group: TransactionGroupEntity): Long

    @Update
    suspend fun updateGroup(group: TransactionGroupEntity)

    @Delete
    suspend fun deleteGroup(group: TransactionGroupEntity)

    @Transaction
    suspend fun unlinkAndDeleteGroup(group: TransactionGroupEntity) {
        unlinkAllTransactions(group.id)
        deleteGroup(group)
    }

    @Transaction
    suspend fun createGroupAndLink(group: TransactionGroupEntity, transactionId: Long): Long {
        val groupId = insertGroup(group)
        linkTransaction(transactionId, groupId)
        return groupId
    }

    @Query("SELECT * FROM transaction_groups WHERE id = :id")
    suspend fun getGroupById(id: Long): TransactionGroupEntity?

    @Query("SELECT * FROM transaction_groups ORDER BY updated_at DESC")
    fun getAllGroups(): Flow<List<TransactionGroupEntity>>

    @Query("SELECT * FROM transactions WHERE group_id = :groupId AND is_deleted = 0 AND duplicate_of_id IS NULL ORDER BY date_time DESC")
    fun getTransactionsForGroup(groupId: Long): Flow<List<TransactionEntity>>

    /** Every grouped transaction in one query — for building all group summaries at once. */
    @Query("SELECT * FROM transactions WHERE group_id IS NOT NULL AND is_deleted = 0 AND duplicate_of_id IS NULL")
    fun getAllGroupedTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT COUNT(*) FROM transactions WHERE group_id = :groupId AND is_deleted = 0 AND duplicate_of_id IS NULL")
    fun getTransactionCount(groupId: Long): Flow<Int>

    @Query("UPDATE transactions SET group_id = :groupId, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun linkTransaction(transactionId: Long, groupId: Long)

    @Query("UPDATE transactions SET group_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE id = :transactionId")
    suspend fun unlinkTransaction(transactionId: Long)

    @Query("UPDATE transactions SET group_id = NULL, updated_at = strftime('%Y-%m-%dT%H:%M:%f', 'now', 'localtime') WHERE group_id = :groupId")
    suspend fun unlinkAllTransactions(groupId: Long)

    @Query("""
        SELECT * FROM transactions
        WHERE group_id IS NULL AND is_deleted = 0 AND duplicate_of_id IS NULL
        ORDER BY date_time DESC
        LIMIT :limit
    """)
    fun getRecentUngroupedTransactions(limit: Int = 50): Flow<List<TransactionEntity>>

    @Query("""
        SELECT * FROM transactions
        WHERE group_id IS NULL AND is_deleted = 0 AND duplicate_of_id IS NULL
        AND (merchant_name LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%')
        ORDER BY date_time DESC
        LIMIT :limit
    """)
    fun searchUngroupedTransactions(query: String, limit: Int = 50): Flow<List<TransactionEntity>>

    // Used by BackupImporter.replaceAllData to clear groups before re-import.
    @Query("DELETE FROM transaction_groups")
    suspend fun deleteAllGroups()
}
