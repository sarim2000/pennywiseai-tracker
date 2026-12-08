package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SharedAccountBalanceDao {
    @Query("SELECT * FROM shared_account_balances ORDER BY timestamp_epoch_millis DESC")
    fun observeAll(): Flow<List<SharedAccountBalanceEntity>>

    @Query("""
        SELECT * FROM shared_account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        ORDER BY timestamp_epoch_millis DESC, id DESC
        LIMIT 1
    """)
    suspend fun getLatest(bankName: String, accountLast4: String): SharedAccountBalanceEntity?

    @Query(
        """
        SELECT * FROM shared_account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        AND (timestamp_epoch_millis < :beforeTime OR (timestamp_epoch_millis = :beforeTime AND id < :beforeId))
        ORDER BY timestamp_epoch_millis DESC, id DESC
        LIMIT :limit
        """
    )
    suspend fun getHistory(
        bankName: String,
        accountLast4: String,
        beforeTime: Long,
        beforeId: Long,
        limit: Int
    ): List<SharedAccountBalanceEntity>

    /**
     * One row per account (bank + last four): its latest balance, the newer id winning a tie on
     * time — the same row the ledger treats as the account's — ordered by name.
     */
    @Query("""
        SELECT * FROM shared_account_balances b
        WHERE b.id = (
            SELECT b2.id FROM shared_account_balances b2
            WHERE b2.bank_name = b.bank_name AND b2.account_last4 = b.account_last4
            ORDER BY b2.timestamp_epoch_millis DESC, b2.id DESC
            LIMIT 1
        )
        ORDER BY b.bank_name, b.account_last4
    """)
    suspend fun getDistinctAccounts(): List<SharedAccountBalanceEntity>

    @Query("DELETE FROM shared_account_balances WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    suspend fun deleteByAccount(bankName: String, accountLast4: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(balance: SharedAccountBalanceEntity): Long

    @Query("DELETE FROM shared_account_balances WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE shared_account_balances SET bank_name = :newBankName WHERE bank_name = :oldBankName AND account_last4 = :accountLast4")
    suspend fun renameAccount(oldBankName: String, newBankName: String, accountLast4: String)

    @Query("""
        UPDATE shared_account_balances SET low_balance_threshold_minor =
            CASE WHEN currency = :currency COLLATE NOCASE AND is_credit_card = 0 AND
                UPPER(COALESCE(account_type, '')) NOT IN ('CREDIT', 'LOAN') THEN :threshold ELSE NULL END
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
    """)
    suspend fun setLowBalanceThreshold(bankName: String, accountLast4: String, currency: String, threshold: Long?)
}
