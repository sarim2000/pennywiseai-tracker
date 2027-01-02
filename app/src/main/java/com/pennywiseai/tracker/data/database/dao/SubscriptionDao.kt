package com.pennywiseai.tracker.data.database.dao

import androidx.room3.*
import com.pennywiseai.core.dates.LocalDate
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import kotlinx.coroutines.flow.Flow

@Dao
interface SubscriptionDao {

    @Query("SELECT * FROM subscriptions ORDER BY next_payment_date ASC")
    fun getAllSubscriptions(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions WHERE state = :state ORDER BY next_payment_date ASC")
    fun getSubscriptionsByState(state: SubscriptionState): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions WHERE state = 'ACTIVE' ORDER BY next_payment_date ASC")
    fun getActiveSubscriptions(): Flow<List<SubscriptionEntity>>

    /**
     * Active INCOME-direction subscriptions whose next_payment_date is today
     * or earlier — the phantom auto-creator (#371) materialises one
     * transaction per missed cycle for each row returned here.
     */
    @Query("""
        SELECT * FROM subscriptions
        WHERE direction = 'INCOME'
          AND state = 'ACTIVE'
          AND next_payment_date IS NOT NULL
          AND next_payment_date <= :date
        ORDER BY next_payment_date ASC
    """)
    suspend fun getDueIncomeSubscriptions(date: LocalDate): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE umn = :umn LIMIT 1")
    suspend fun getSubscriptionByUmn(umn: String): SubscriptionEntity?

    // As numbers: amounts are stored as text with their scale, and "649" must find "649.00" (#1548).
    @Query("SELECT * FROM subscriptions WHERE merchant_name = :merchantName AND CAST(amount AS REAL) = CAST(:amount AS REAL) LIMIT 1")
    suspend fun getSubscriptionByMerchantAndAmount(
        merchantName: String,
        amount: Decimal
    ): SubscriptionEntity?

    @Query("SELECT * FROM subscriptions WHERE id = :id")
    suspend fun getSubscriptionById(id: Long): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSubscription(subscription: SubscriptionEntity): Long

    @Update
    suspend fun updateSubscription(subscription: SubscriptionEntity)

    @Query("UPDATE subscriptions SET state = :state, updated_at = datetime('now') WHERE id = :id")
    suspend fun updateSubscriptionState(id: Long, state: SubscriptionState)

    @Query("UPDATE subscriptions SET next_payment_date = :nextPaymentDate, updated_at = datetime('now') WHERE id = :id")
    suspend fun updateNextPaymentDate(id: Long, nextPaymentDate: LocalDate)

    /** Moves the schedule only if it is still [dueDate] and the bill still [state] — a compare-and-set. */
    @Query("UPDATE subscriptions SET next_payment_date = :nextPaymentDate, updated_at = datetime('now') WHERE id = :id AND next_payment_date = :dueDate AND state = :state")
    suspend fun advanceIfDue(id: Long, dueDate: LocalDate, nextPaymentDate: LocalDate, state: SubscriptionState): Int

    /**
     * Atomic write of a payment (#412): we record the date it was paid AND
     * advance the schedule in one DB hit, with a plan's payment count and,
     * after its last payment, its end (#1061). The "Paid" badge on the row
     * reads `last_paid_at`; the use case reads it to refuse a same-cycle re-tap.
     */
    @Query("""
        UPDATE subscriptions
        SET last_paid_at = :paidAt,
            next_payment_date = :nextPaymentDate,
            payments_made = :paymentsMade,
            state = :state,
            updated_at = datetime('now')
        WHERE id = :id
    """)
    suspend fun markPaid(id: Long, paidAt: LocalDate, nextPaymentDate: LocalDate?, paymentsMade: Int, state: SubscriptionState)

    /** Makes [id] the only bill linked to the loan [loanAccount]; null links none. */
    @Query("UPDATE subscriptions SET loan_account = CASE WHEN id = :id THEN :loanAccount ELSE NULL END WHERE id = :id OR loan_account = :loanAccount")
    suspend fun linkToLoan(loanAccount: String, id: Long?)

    /** The loan [old] is now [new]: it was renamed or merged into it, or deleted (null). */
    @Query("UPDATE subscriptions SET loan_account = :new WHERE loan_account = :old")
    suspend fun moveLoanAccount(old: String, new: String?)

    @Delete
    suspend fun deleteSubscription(subscription: SubscriptionEntity)

    @Query("DELETE FROM subscriptions WHERE id = :id")
    suspend fun deleteSubscriptionById(id: Long)

    @Query("SELECT * FROM subscriptions WHERE state = :state ORDER BY next_payment_date ASC")
    suspend fun getSubscriptionsByStateList(state: SubscriptionState): List<SubscriptionEntity>

    @Query("DELETE FROM subscriptions")
    suspend fun deleteAllSubscriptions()
}
