package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.domain.money.SubscriptionCharge
import kotlinx.coroutines.flow.Flow

internal const val POSTED_CHARGES =
    "SELECT t.id, t.merchant_name AS merchantName, t.amount_minor AS amountMinor, t.currency, t.category, " +
        "t.bank_name AS bankName, t.account_last4 AS accountLast4, t.occurred_at_epoch_millis AS occurredAtEpochMillis " +
        "FROM shared_transactions t WHERE t.is_deleted = 0 AND t.excluded_from_analytics = 0 AND t.is_refund = 0 " +
        "AND t.amount_minor > 0 AND t.transaction_type IN ('EXPENSE', 'CREDIT') " +
        "AND COALESCE(t.transaction_hash, '') NOT LIKE 'bill:%' AND COALESCE(t.transaction_hash, '') NOT LIKE 'recurring:%' " +
        "AND NOT EXISTS(SELECT 1 FROM shared_bill_shares s WHERE s.transaction_id = t.id) " +
        "AND NOT EXISTS(SELECT 1 FROM shared_loan_payments p WHERE p.transaction_id = t.id) "

@Dao
interface SharedSubscriptionDao {
    @Query("SELECT * FROM shared_subscriptions ORDER BY updated_at_epoch_millis DESC")
    fun observeAll(): Flow<List<SharedSubscriptionEntity>>

    @Query("SELECT * FROM shared_subscriptions ORDER BY updated_at_epoch_millis DESC, id DESC")
    suspend fun list(): List<SharedSubscriptionEntity>

    @Query(POSTED_CHARGES + "AND t.occurred_at_epoch_millis BETWEEN :since AND :now ORDER BY t.occurred_at_epoch_millis DESC, t.id DESC")
    suspend fun recentPostedCharges(since: Long, now: Long): List<SubscriptionCharge>

    @Query("SELECT * FROM shared_subscriptions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SharedSubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(subscription: SharedSubscriptionEntity): Long

    @Update
    suspend fun update(subscription: SharedSubscriptionEntity)

    @Query("DELETE FROM shared_subscriptions WHERE id = :id")
    suspend fun deleteById(id: Long)
}
