package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionWithSplits
import com.pennywiseai.shared.domain.review.ReviewedMerchantCategoryRow
import kotlinx.coroutines.flow.Flow

// Native bill loans identify their first share in the UID. Imported loans keep
// the Android UID and qualify only when their shares explain the entire principal.
private const val TRANSACTION_WITH_BILL_REPAYMENT =
    "SELECT t.*, COALESCE((SELECT SUM(p.amount_minor) FROM shared_loan_payments p " +
        "INNER JOIN shared_loans l ON p.loan_id = l.id WHERE p.transaction_id = t.id AND l.direction = 'LENT' AND (" +
        "EXISTS (SELECT 1 FROM shared_bill_shares s WHERE s.loan_id = l.id AND l.uid = 'bill:' || s.uid) " +
        "OR l.amount_minor = (SELECT SUM(s.amount_minor) FROM shared_bill_shares s WHERE s.loan_id = l.id)" +
        ")), 0) AS bill_repayment_minor FROM shared_transactions t "

@Dao
interface SharedTransactionDao {
    /** Live rows with their split parts, read together. A deleted row's parts are never read. */
    @Transaction
    @Query(TRANSACTION_WITH_BILL_REPAYMENT + "WHERE t.is_deleted = 0 ORDER BY t.occurred_at_epoch_millis DESC")
    fun observeTransactions(): Flow<List<SharedTransactionWithSplits>>

    @Transaction
    @Query(TRANSACTION_WITH_BILL_REPAYMENT + "WHERE t.is_deleted = 0 AND t.occurred_at_epoch_millis BETWEEN :from AND :through")
    suspend fun liveTransactionsInRange(from: Long, through: Long): List<SharedTransactionWithSplits>

    @Query("""
        SELECT * FROM shared_transactions
        WHERE is_deleted = 0 AND account_last4 IS NOT NULL AND amount_minor > 0
          AND occurred_at_epoch_millis BETWEEN :from AND :through
          AND (transaction_type = 'INCOME' OR (transaction_type = 'TRANSFER' AND is_transfer_in = 1))
        ORDER BY occurred_at_epoch_millis, id
    """)
    suspend fun incomingCardPaymentCandidates(from: Long, through: Long): List<SharedTransactionEntity>

    /** Live reimbursable expenses, waiting or paid back, newest first, with their split parts. */
    @Transaction
    @Query(
        TRANSACTION_WITH_BILL_REPAYMENT + "WHERE t.is_deleted = 0 AND t.reimbursement_status IS NOT NULL " +
            "ORDER BY t.occurred_at_epoch_millis DESC"
    )
    suspend fun getReimbursable(): List<SharedTransactionWithSplits>

    @Query("SELECT * FROM shared_transactions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SharedTransactionEntity?

    @Transaction
    @Query(TRANSACTION_WITH_BILL_REPAYMENT + "WHERE t.id = :id LIMIT 1")
    suspend fun getWithSplitsById(id: Long): SharedTransactionWithSplits?

    @Query("""
        SELECT merchant_name FROM shared_transactions
        WHERE is_deleted = 0 AND is_refund = 0 AND transfer_pair_id IS NULL
          AND transaction_type IN ('EXPENSE', 'CREDIT', 'INCOME')
          AND TRIM(merchant_name) = TRIM(:merchant) COLLATE NOCASE
        ORDER BY (merchant_name = :merchant) DESC, merchant_name LIMIT 1
    """)
    suspend fun capturedMerchantName(merchant: String): String?

    @Query("""
        SELECT t.id, t.merchant_name AS merchant, t.category, t.transaction_type AS transactionType,
               t.occurred_at_epoch_millis AS occurredAtEpochMillis, t.amount_minor AS amountMinor, t.currency,
               t.created_at_epoch_millis AS createdAtEpochMillis, t.updated_at_epoch_millis AS updatedAtEpochMillis,
               t.excluded_from_analytics AS excludedFromAnalytics
        FROM shared_transactions t
        WHERE t.is_deleted = 0 AND t.is_refund = 0 AND t.transfer_pair_id IS NULL
          AND TRIM(t.merchant_name) = TRIM(:merchant) COLLATE NOCASE
          AND t.category = :category AND t.transaction_type IN (:types)
          AND NOT EXISTS(SELECT 1 FROM shared_transaction_splits WHERE transaction_id = t.id)
          AND NOT EXISTS(SELECT 1 FROM shared_goal_contributions WHERE transaction_id = t.id)
          AND NOT EXISTS(SELECT 1 FROM shared_loan_payments WHERE transaction_id = t.id)
          AND NOT EXISTS(SELECT 1 FROM shared_bill_shares WHERE transaction_id = t.id)
          AND NOT EXISTS(SELECT 1 FROM shared_card_statement_payments WHERE transaction_id = t.id OR counterpart_transaction_id = t.id)
          AND NOT EXISTS(SELECT 1 FROM shared_transaction_group_members WHERE transaction_id = t.id)
        ORDER BY t.occurred_at_epoch_millis DESC, t.id
        LIMIT :limit
    """)
    suspend fun merchantCategoryRows(
        merchant: String,
        category: String,
        types: List<String>,
        limit: Int
    ): List<ReviewedMerchantCategoryRow>

    /** Called under the writer lock after rechecking the complete set of eligible rows. */
    @Query("""
        UPDATE shared_transactions SET category = :category, updated_at_epoch_millis = :updatedAt
        WHERE id IN (:ids) AND category = :fromCategory AND is_deleted = 0
    """)
    suspend fun updateReviewedMerchantRows(ids: List<Long>, fromCategory: String, category: String, updatedAt: Long): Int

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
          AND (
            :isRefund = 0 OR transaction_type != 'INCOME' OR (
              NOT EXISTS(SELECT 1 FROM shared_goal_contributions WHERE transaction_id = :id) AND
              NOT EXISTS(SELECT 1 FROM shared_loan_payments WHERE transaction_id = :id) AND
              NOT EXISTS(SELECT 1 FROM shared_card_statement_payments WHERE counterpart_transaction_id = :id)
            )
          )
    """
    )
    suspend fun setCounting(id: Long, isRefund: Boolean, excludedFromAnalytics: Boolean, updatedAtEpochMillis: Long): Int

    /**
     * Sets whether the live row is a reimbursable expense ([com.pennywiseai.shared.domain.reimbursements.Reimbursements]):
     * PENDING, REIMBURSED, or null for not one. One statement, so it can't half-apply. Only money
     * out (EXPENSE or CREDIT) takes a status; clearing one works on any row. Nothing else on the
     * row changes, and no income is added. 0 when the row is gone or can't take it.
     */
    @Query(
        """
        UPDATE shared_transactions
        SET reimbursement_status = :status, updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE id = :id AND is_deleted = 0
          AND (:status IS NULL OR (transaction_type IN ('EXPENSE', 'CREDIT') AND transfer_pair_id IS NULL
              AND NOT EXISTS(SELECT 1 FROM shared_card_statement_payments WHERE transaction_id = :id)))
    """
    )
    suspend fun setReimbursement(id: Long, status: String?, updatedAtEpochMillis: Long): Int

    @Query("DELETE FROM shared_transactions")
    suspend fun deleteAll()

    @Query("UPDATE shared_transactions SET bank_name = :newBankName WHERE bank_name = :oldBankName AND account_last4 = :accountLast4")
    suspend fun renameAccountInTransactions(oldBankName: String, newBankName: String, accountLast4: String)
}
