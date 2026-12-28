package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.tracker.data.mapper.BuiltinCategoryNames
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["transaction_hash"], unique = true),
        // Period queries filter and sort on it; without it each one scanned and sorted the table.
        Index(value = ["date_time"]),
    ]
)
@Serializable
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "amount")
    @Contextual
    val amount: Decimal,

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
    val balanceAfter: Decimal? = null,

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
    val createdAt: LocalDateTime = currentDateTime(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = currentDateTime(),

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
    val loanContribution: Decimal? = null,

    // #1757, on a loan repayment: the part the app left out (counted as income or spend)
    // when it capped the payment at what a split bill's balance still owed. A later bill
    // for the same person may use it, only after the user says so. Null: nothing to offer
    // (not capped by the app, a typed amount, Settle up, or the user kept it separate).
    @ColumnInfo(name = "loan_credit", defaultValue = "NULL")
    @Contextual
    val loanCredit: Decimal? = null,

    // Split bill (#346): the sum of this transaction's loan_shares rows, the
    // part other people owe you. Null when it isn't split. LoanRepository keeps
    // it in step with the rows so countedAmount() can subtract it without a join.
    @ColumnInfo(name = "lent_shares_total", defaultValue = "NULL")
    @Contextual
    val lentSharesTotal: Decimal? = null,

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

    // Reimbursable expense (#1389): null when it isn't one, PENDING until the
    // money comes back, REIMBURSED after. It's a label only: the row still
    // counts toward totals as before (see countedAmount).
    @ColumnInfo(name = "reimbursement_status", defaultValue = "NULL")
    val reimbursementStatus: ReimbursementStatus? = null,

    // The incoming payment that paid this back: another transaction's id, or
    // null when the user marked it reimbursed without one. One payment can
    // pay back many expenses (an employer settling a whole claim).
    @ColumnInfo(name = "reimbursed_by_id", defaultValue = "NULL")
    val reimbursedById: Long? = null,

    // Money back (#1525), on a purchase: the sum of its live refund_links rows, what came
    // back for it. Null when none. RefundLinkDao.syncRefundTotals keeps it in step with
    // the rows so countedAmount() can subtract it without a join.
    @ColumnInfo(name = "refunded_total", defaultValue = "NULL")
    @Contextual
    val refundedTotal: Decimal? = null,

    // Money back (#1525), on an incoming transaction: the sum of its live refund_links
    // rows, the part that paid back purchases and so isn't income. Null when none.
    @ColumnInfo(name = "refund_linked_total", defaultValue = "NULL")
    @Contextual
    val refundLinkedTotal: Decimal? = null,

    // A TRANSFER into a Loan account (#1830): a loan EMI. It stays a transfer for
    // balances and the list, but totals count it as spending (see forTotals). Kept
    // in step with the account's type by TransactionDao.refreshCountsAsSpending.
    @ColumnInfo(name = "counts_as_spending", defaultValue = "0")
    val countsAsSpending: Boolean = false,

    // A TRANSFER into an Investment account (#1799), a SIP say: totals count it as
    // invested. Kept in step the same way as counts_as_spending.
    @ColumnInfo(name = "counts_as_investment", defaultValue = "0")
    val countsAsInvestment: Boolean = false,

    // #1888: on a bank debit that paid a card's bill, that card's "bank_last4" key, matched
    // from the card's own "payment received" SMS (CardBillMatcher). Its purchases are spending
    // already, so a budget for all spending leaves this row out. Null: not known to pay one.
    @ColumnInfo(name = "pays_card", defaultValue = "NULL")
    val paysCard: String? = null,

    // The user asked for this card bill to count in budgets anyway.
    @ColumnInfo(name = "counts_card_bill", defaultValue = "0")
    val countsCardBill: Boolean = false
)

/**
 * A bank debit known to pay a card's bill, unless the user has since retyped it or filed it as something else.
 * A transfer into a loan account ([TransactionEntity.countsAsSpending]) reads as an expense in totals, but was retyped.
 */
val TransactionEntity.isCardBill: Boolean
    get() = paysCard != null && transactionType == TransactionType.EXPENSE && !countsAsSpending && isFiledAsCardBill

/** Whether the row sits where a card's bill lands by itself, or in a card category of the user's own. */
val TransactionEntity.isFiledAsCardBill: Boolean
    get() = CARD_CATEGORY.containsMatchIn(category) || BILL_CATEGORIES.any { BuiltinCategoryNames.current(it) == category }

private val CARD_CATEGORY = Regex("""\bcards?\b""", RegexOption.IGNORE_CASE)

/** CRED, a UPI id and most banks' wordings are "Others". */
private val BILL_CATEGORIES = listOf("Credit Card Payment", "Banking", "Others")

/** Whether [txn] can be marked reimbursable: money out that isn't one already. */
fun canMarkReimbursable(txn: TransactionEntity): Boolean =
    txn.reimbursementStatus == null && txn.refundedTotal == null &&
        !txn.isDeleted &&
        (txn.transactionType == TransactionType.EXPENSE || txn.transactionType == TransactionType.CREDIT)

/** Where a reimbursable expense stands (#1389). Stored by name: never rename a constant. */
@Serializable
enum class ReimbursementStatus {
    PENDING,
    REIMBURSED
}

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
