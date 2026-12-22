package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.math.BigDecimal
import java.time.LocalDateTime
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["transaction_hash"], unique = true),
        Index(value = ["duplicate_of_id"]),
        Index(value = ["date_time"])
    ]
)
@Serializable
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,
    
    @ColumnInfo(name = "amount")
    @Contextual
    val amount: BigDecimal,
    
    @ColumnInfo(name = "merchant_name")
    val merchantName: String,
    
    @ColumnInfo(name = "category")
    val category: String,
    
    @ColumnInfo(name = "transaction_type")
    val transactionType: TransactionType,
    
    @ColumnInfo(name = "date_time")
    @Contextual
    val dateTime: LocalDateTime,
    
    @ColumnInfo(name = "description")
    val description: String? = null,
    
    @ColumnInfo(name = "sms_body")
    val smsBody: String? = null,
    
    @ColumnInfo(name = "bank_name")
    val bankName: String? = null,
    
    @ColumnInfo(name = "sms_sender")
    val smsSender: String? = null,
    
    @ColumnInfo(name = "account_number")
    val accountNumber: String? = null,
    
    @ColumnInfo(name = "balance_after")
    @Contextual
    val balanceAfter: BigDecimal? = null,
    
    @ColumnInfo(name = "transaction_hash", defaultValue = "")
    val transactionHash: String,
    
    @ColumnInfo(name = "is_recurring")
    val isRecurring: Boolean = false,
    
    @ColumnInfo(name = "is_deleted", defaultValue = "0")
    val isDeleted: Boolean = false,

    // Excluded from spending analytics (trends, averages, category/merchant
    // breakdowns, budgets, AI summaries) when true, but still shown in history
    // and counted toward the account balance — it's real money, only the stats
    // ignore it. Set per-transaction from the detail screen (#451).
    @ColumnInfo(name = "excluded_from_analytics", defaultValue = "0")
    val excludedFromAnalytics: Boolean = false,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "currency", defaultValue = "INR")
    val currency: String = "INR",

    @ColumnInfo(name = "from_account")
    val fromAccount: String? = null,

    @ColumnInfo(name = "to_account")
    val toAccount: String? = null,

    @ColumnInfo(name = "from_bank_name", defaultValue = "NULL")
    val fromBankName: String? = null,

    @ColumnInfo(name = "to_bank_name", defaultValue = "NULL")
    val toBankName: String? = null,

    @ColumnInfo(name = "reference")
    val reference: String? = null,

    @ColumnInfo(name = "loan_id", defaultValue = "NULL")
    val loanId: Long? = null,

    // When this transaction is linked to a loan, the portion of `amount` that
    // is actually a loan. Null means "the full amount is the loan", matching
    // legacy behaviour. Set by the "Mark as loan" sheet when the user wants only
    // part of a payment to count toward the loan total.
    @ColumnInfo(name = "loan_contribution", defaultValue = "NULL")
    @Contextual
    val loanContribution: BigDecimal? = null,

    // #1757, on a loan repayment: the part the app left out (counted as income or spend)
    // when it capped the payment at what a split bill's balance still owed. A later bill
    // for the same person may use it, only after the user says so. Null: nothing to offer.
    @ColumnInfo(name = "loan_credit", defaultValue = "NULL")
    @Contextual
    val loanCredit: BigDecimal? = null,

    // Split bill (#346): the sum of this transaction's loan_shares rows, the
    // part other people owe you. Null when it isn't split. LoanRepository keeps
    // it in step with the rows so countedAmount() can subtract it without a join.
    @ColumnInfo(name = "lent_shares_total", defaultValue = "NULL")
    @Contextual
    val lentSharesTotal: BigDecimal? = null,

    @ColumnInfo(name = "receipt_path", defaultValue = "NULL")
    val receiptPath: String? = null,

    @ColumnInfo(name = "budget_category", defaultValue = "NULL")
    val budgetCategory: String? = null,

    @ColumnInfo(name = "budget_impact_type", defaultValue = "NULL")
    val budgetImpactType: BudgetImpactType? = null,

    @ColumnInfo(name = "group_id", defaultValue = "NULL")
    val groupId: Long? = null,

    @ColumnInfo(name = "profile_id", defaultValue = "NULL")
    val profileId: Long? = null,

    // Shared by the debit and credit marked as one transfer; see utils/TransferPairs.kt.
    @ColumnInfo(name = "transfer_pair_id", defaultValue = "NULL")
    val transferPairId: String? = null,

    // True once the user or a Smart Rule (setting NEEDS/WANTS) has reviewed/set
    // the transaction's NEEDS/WANTS classification, or for historical rows on upgrade.
    @ColumnInfo(name = "is_tag_reviewed", defaultValue = "1")
    val isTagReviewed: Boolean = true,

    // Links a saved duplicate transaction (cross-channel SMS/Email/Notification or
    // multi-message UPI ref) to its active winning transaction row. When non-null,
    // excluded from all main lists, balances, analytics, budgets, AI tools, and exports.
    @ColumnInfo(name = "duplicate_of_id", defaultValue = "NULL")
    val duplicateOfId: Long? = null,

    // When true, the transaction is locked against any automated or manual
    // modifications, demotions, or deletions.
    @ColumnInfo(name = "is_frozen", defaultValue = "0")
    val isFrozen: Boolean = false,

    // A TRANSFER into a Loan account (#1830): a loan EMI. It stays a transfer for
    // balances and the list, but totals count it as spending (see forTotals). Kept
    // in step with the account's type by TransactionDao.refreshCountsAsSpending.
    @ColumnInfo(name = "counts_as_spending", defaultValue = "0")
    val countsAsSpending: Boolean = false,

    // Expected reimbursable amount (tracking + reminders only; actual totals use TransactionLinkEntity).
    @ColumnInfo(name = "reimbursable_amount", defaultValue = "NULL")
    @Contextual
    val reimbursableAmount: BigDecimal? = null,

    // Expected settlement date & time for the reimbursement (never in the past when saved).
    @ColumnInfo(name = "reimbursable_due_at", defaultValue = "NULL")
    @Contextual
    val reimbursableDueAt: LocalDateTime? = null,

    // Whether daily 9 AM reminders fire from 3 days before [reimbursableDueAt] until settled/removed.
    @ColumnInfo(name = "reimbursable_remind", defaultValue = "0")
    val reimbursableRemind: Boolean = false
)

@Serializable
enum class BudgetImpactType {
    DEDUCT_SPENT,
    ADD_TO_LIMIT
}

@Serializable
enum class TransactionType {
    INCOME,     // Money received
    EXPENSE,    // Money spent from accounts
    CREDIT,     // Credit card purchases
    TRANSFER,   // Between own accounts
    INVESTMENT  // Mutual funds, stocks, etc.
}