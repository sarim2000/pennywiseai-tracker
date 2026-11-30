package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionWithSplits
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedTransactionDao {
    /** Live rows with their split parts, read together. A deleted row's parts are never read. */
    @Transaction
    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 ORDER BY occurred_at_epoch_millis DESC")
    fun observeTransactions(): Flow<List<SharedTransactionWithSplits>>

    @Query("SELECT * FROM shared_transactions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SharedTransactionEntity?

    @Transaction
    @Query("SELECT * FROM shared_transactions WHERE id = :id LIMIT 1")
    suspend fun getWithSplitsById(id: Long): SharedTransactionWithSplits?

    /** A transfer's live legs, the side money leaves first. */
    @Query("SELECT * FROM shared_transactions WHERE transfer_pair_id = :pairId AND is_deleted = 0 ORDER BY is_transfer_in, id")
    suspend fun getLiveTransferLegs(pairId: String): List<SharedTransactionEntity>

    @Query("SELECT * FROM shared_transactions WHERE transaction_hash = :hash LIMIT 1")
    suspend fun getByHash(hash: String): SharedTransactionEntity?

    @Query("SELECT * FROM shared_transactions WHERE reference = :reference LIMIT 1")
    suspend fun getByReference(reference: String): SharedTransactionEntity?

    @Query("""
        SELECT * FROM shared_transactions
        WHERE amount_minor = :amountMinor
          AND UPPER(currency) = UPPER(:currency)
          AND occurred_at_epoch_millis BETWEEN :startEpochMillis AND :endEpochMillis
          AND is_deleted = 0
    """)
    suspend fun getByAmountAndDate(
        amountMinor: Long,
        currency: String,
        startEpochMillis: Long,
        endEpochMillis: Long
    ): List<SharedTransactionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(transaction: SharedTransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(transactions: List<SharedTransactionEntity>)

    @Update
    suspend fun update(transaction: SharedTransactionEntity)

    @Query("UPDATE shared_transactions SET is_deleted = 1, updated_at_epoch_millis = :updatedAtEpochMillis WHERE id = :id")
    suspend fun softDelete(id: Long, updatedAtEpochMillis: Long)

    /** One statement, so it can't half-apply. A refund only sticks on INCOME; a deleted row is left alone. */
    @Query(
        """
        UPDATE shared_transactions
        SET is_refund = CASE WHEN transaction_type = 'INCOME' THEN :isRefund ELSE 0 END,
            excluded_from_analytics = :excludedFromAnalytics,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE id = :id AND is_deleted = 0
    """
    )
    suspend fun setCounting(id: Long, isRefund: Boolean, excludedFromAnalytics: Boolean, updatedAtEpochMillis: Long): Int

    @Query("DELETE FROM shared_transactions")
    suspend fun deleteAll()

    @Query("UPDATE shared_transactions SET bank_name = :newBankName WHERE bank_name = :oldBankName AND account_last4 = :accountLast4")
    suspend fun renameAccountInTransactions(oldBankName: String, newBankName: String, accountLast4: String)
}
