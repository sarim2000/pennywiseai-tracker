package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import com.pennywiseai.shared.data.local.entity.SharedBillShareEntity

data class SharedBillShareItem(
    val uid: String,
    val transactionId: Long?,
    val loanId: Long,
    val personName: String,
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long
)

@Dao
interface SharedBillShareDao {
    @Query(
        """
        SELECT s.uid AS uid, s.transaction_id AS transactionId, s.loan_id AS loanId, s.amount_minor AS amountMinor,
            s.currency AS currency, s.occurred_at_epoch_millis AS occurredAtEpochMillis, l.person_name AS personName
        FROM shared_bill_shares s INNER JOIN shared_loans l ON s.loan_id = l.id
        WHERE s.transaction_id = :transactionId ORDER BY l.person_name COLLATE NOCASE, s.uid
        """
    )
    suspend fun forTransaction(transactionId: Long): List<SharedBillShareItem>

    @Query(
        """
        SELECT s.uid AS uid, s.transaction_id AS transactionId, s.loan_id AS loanId, s.amount_minor AS amountMinor,
            s.currency AS currency, s.occurred_at_epoch_millis AS occurredAtEpochMillis, l.person_name AS personName
        FROM shared_bill_shares s INNER JOIN shared_loans l ON s.loan_id = l.id
        WHERE s.loan_id = :loanId ORDER BY s.occurred_at_epoch_millis DESC, s.uid
        """
    )
    suspend fun forLoan(loanId: Long): List<SharedBillShareItem>

    @Query("SELECT EXISTS(SELECT 1 FROM shared_bill_shares WHERE uid = :uid)")
    suspend fun hasUid(uid: String): Boolean

    @Insert
    suspend fun insert(row: SharedBillShareEntity)
}
