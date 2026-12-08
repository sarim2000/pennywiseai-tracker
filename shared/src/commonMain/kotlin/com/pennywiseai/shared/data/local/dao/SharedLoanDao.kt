package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.domain.loans.InvalidLoanException
import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.money.BillShareRules

/**
 * Loans and what was paid back on them. Each write is one transaction that checks the loan still
 * adds up ([Loans]) before it commits, so a refused write leaves nothing behind. Nothing here
 * touches transactions or account balances.
 */
@Dao
abstract class SharedLoanDao {
    @Query("SELECT * FROM shared_loans ORDER BY occurred_at_epoch_millis DESC, id DESC")
    abstract suspend fun loans(): List<SharedLoanEntity>

    @Query("SELECT * FROM shared_loans WHERE id = :id")
    abstract suspend fun loan(id: Long): SharedLoanEntity?

    @Query("SELECT * FROM shared_loan_payments ORDER BY occurred_at_epoch_millis DESC, id DESC")
    abstract suspend fun allPayments(): List<SharedLoanPaymentEntity>

    @Query("SELECT * FROM shared_loan_payments WHERE loan_id = :loanId ORDER BY occurred_at_epoch_millis DESC, id DESC")
    abstract suspend fun payments(loanId: Long): List<SharedLoanPaymentEntity>

    /** Every loan with its payments, newest first, read together so each sum is in its loan's currency. */
    @Transaction
    internal open suspend fun loansWithPayments(): List<Pair<SharedLoanEntity, List<SharedLoanPaymentEntity>>> {
        val byLoan = allPayments().groupBy { it.loanId }
        return loans().map { it to byLoan[it.id].orEmpty() }
    }

    /** One loan with its payments, newest first, read together. Null when the loan is gone. */
    @Transaction
    internal open suspend fun loanWithPayments(id: Long): Pair<SharedLoanEntity, List<SharedLoanPaymentEntity>>? {
        val loan = loan(id) ?: return null
        return loan to payments(id)
    }

    /** A new loan's id. A [SharedLoanEntity.uid] saved before is not saved again: its loan's id comes back. */
    @Transaction
    internal open suspend fun create(loan: SharedLoanEntity): Long {
        loanByUid(loan.uid)?.let { return it.id }
        Loans.loanProblem(loan.personName, loan.direction, loan.amountMinor, loan.currency)?.let { throw InvalidLoanException(it) }
        return insertLoan(loan.copy(id = 0L, personName = loan.personName.trim(), currency = loan.currency.trim().uppercase()))
    }

    /** Rewrites the loan's own fields; its payments stay, and the amount can't drop below what was paid. */
    @Transaction
    internal open suspend fun update(
        id: Long,
        personName: String,
        direction: String,
        amountMinor: Long,
        currency: String,
        note: String?,
        occurredAtEpochMillis: Long,
        nowEpochMillis: Long
    ) {
        val loan = loan(id) ?: throw InvalidLoanException(LOAN_GONE)
        Loans.loanProblem(personName, direction, amountMinor, currency)?.let { throw InvalidLoanException(it) }
        val code = currency.trim().uppercase()
        val allocated = billShareAmounts(id)
        // Payments are in the loan's currency; re-labelling them would change what they are.
        if (code != loan.currency && (countPayments(id) > 0 || allocated.isNotEmpty())) {
            throw InvalidLoanException("This loan has payments in ${loan.currency}, so its currency can't change.")
        }
        if (direction != loan.direction && (allocated.isNotEmpty() || payments(id).any { it.transactionId != null })) {
            throw InvalidLoanException("Unlink this loan’s transaction payments before changing its direction.")
        }
        if (!BillShareRules.fitsPrincipal(amountMinor, allocated)) {
            throw InvalidLoanException("The loan amount can’t be less than its recorded bill shares.")
        }
        updateLoan(
            loan.copy(
                personName = personName.trim(),
                direction = direction,
                amountMinor = amountMinor,
                currency = code,
                note = note,
                occurredAtEpochMillis = occurredAtEpochMillis,
                updatedAtEpochMillis = nowEpochMillis
            )
        )
        checkRemaining(id)
    }

    /** Deletes the loan and its payments. Deleting it again changes nothing. */
    @Transaction
    internal open suspend fun delete(id: Long) {
        // Removed here, not left to the cascade.
        deletePaymentsOf(id)
        deleteLoan(id)
    }

    /**
     * Records [row] as paid back on its loan, in [currency]. Refused in another currency, at zero
     * or below, or when it is more than is left. A [SharedLoanPaymentEntity.uid] saved before is
     * not saved again.
     */
    @Transaction
    internal open suspend fun addPayment(row: SharedLoanPaymentEntity, currency: String) {
        if (paymentByUid(row.uid) != null) return
        val loan = loan(row.loanId) ?: throw InvalidLoanException(LOAN_GONE)
        Loans.paymentProblem(loan.currency, row.amountMinor, currency)?.let { throw InvalidLoanException(it) }
        insertPayment(row.copy(id = 0L))
        checkRemaining(loan.id)
    }

    /** Removes one payment; what it paid is owed again. Removing it again changes nothing. */
    @Transaction
    internal open suspend fun deletePayment(id: Long) {
        deletePaymentRow(id)
    }

    private suspend fun checkRemaining(loanId: Long) {
        val loan = loan(loanId) ?: return
        val left = Loans.remainingMinor(loan.amountMinor, payments(loanId).map { it.amountMinor })
        // Throwing rolls the whole write back.
        Loans.remainingProblem(left)?.let { throw InvalidLoanException(it) }
    }

    @Query("SELECT * FROM shared_loans WHERE uid = :uid")
    protected abstract suspend fun loanByUid(uid: String): SharedLoanEntity?

    @Query("SELECT * FROM shared_loan_payments WHERE uid = :uid")
    internal abstract suspend fun paymentByUid(uid: String): SharedLoanPaymentEntity?

    @Query("UPDATE shared_loan_payments SET transaction_id = NULL WHERE id = :id")
    internal abstract suspend fun unlinkPayment(id: Long)

    @Query("UPDATE shared_loans SET amount_minor = :principal, updated_at_epoch_millis = :now WHERE id = :id")
    internal abstract suspend fun updatePrincipal(id: Long, principal: Long, now: Long)

    @Query("UPDATE shared_loans SET is_archived = :archived, updated_at_epoch_millis = :now WHERE id = :id")
    internal abstract suspend fun setArchived(id: Long, archived: Boolean, now: Long): Int

    @Query("SELECT amount_minor FROM shared_bill_shares WHERE loan_id = :loanId")
    protected abstract suspend fun billShareAmounts(loanId: Long): List<Long>

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM shared_bill_shares s INNER JOIN shared_loans l ON l.id = s.loan_id
        WHERE l.id = :loanId AND l.uid = 'bill:' || s.uid)
        """
    )
    internal abstract suspend fun isBillOriginLoan(loanId: Long): Boolean

    @Query("SELECT COUNT(*) FROM shared_loan_payments WHERE loan_id = :loanId")
    protected abstract suspend fun countPayments(loanId: Long): Int

    @Insert
    protected abstract suspend fun insertLoan(loan: SharedLoanEntity): Long

    @Update
    protected abstract suspend fun updateLoan(loan: SharedLoanEntity)

    @Insert
    protected abstract suspend fun insertPayment(row: SharedLoanPaymentEntity): Long

    @Query("DELETE FROM shared_loans WHERE id = :id")
    protected abstract suspend fun deleteLoan(id: Long)

    @Query("DELETE FROM shared_loan_payments WHERE loan_id = :loanId")
    protected abstract suspend fun deletePaymentsOf(loanId: Long)

    @Query("DELETE FROM shared_loan_payments WHERE id = :id")
    protected abstract suspend fun deletePaymentRow(id: Long)

    private companion object {
        const val LOAN_GONE = "This loan was deleted."
    }
}
