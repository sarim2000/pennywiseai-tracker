package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

@Entity(tableName = "subscriptions")
@Serializable
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "merchant_name")
    val merchantName: String,

    @ColumnInfo(name = "amount")
    @Contextual
    val amount: BigDecimal,

    @ColumnInfo(name = "next_payment_date")
    @Contextual
    val nextPaymentDate: LocalDate?,

    @ColumnInfo(name = "state")
    val state: SubscriptionState = SubscriptionState.ACTIVE,

    @ColumnInfo(name = "bank_name")
    val bankName: String? = null,

    /**
     * Last 4 digits of the specific account this subscription is paid from.
     * Accounts are keyed by (bank_name + account_last4), so this pairs with
     * [bankName] to identify the exact funding account (#570). Null when the
     * source account isn't known (older rows, or SMS without an account tail).
     */
    @ColumnInfo(name = "account_last4")
    val accountLast4: String? = null,

    @ColumnInfo(name = "umn")
    val umn: String? = null, // Unique Mandate Number for E-Mandates

    @ColumnInfo(name = "category")
    val category: String? = null,

    @ColumnInfo(name = "sms_body")
    val smsBody: String? = null,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "currency", defaultValue = "INR")
    val currency: String = "INR",

    /**
     * Whether this recurring entry is money OUT (an EXPENSE — Netflix, EMI,
     * mandate debit) or money IN (an INCOME — wallet top-up, allowance,
     * salary). Income autopay (#371) gets phantom-created automatically when
     * `nextPaymentDate` rolls past today; expense autopay continues to be
     * matched against incoming bank-debit SMS.
     */
    @ColumnInfo(name = "direction", defaultValue = "EXPENSE")
    val direction: SubscriptionDirection = SubscriptionDirection.EXPENSE,

    /**
     * User-chosen recurrence cadence as a display string ("Weekly",
     * "Monthly", "Quarterly", "Semi-Annual", "Annual"). Drives
     * [SubscriptionRepository.advanceNextPaymentDate]'s date arithmetic
     * and the income-autopay phantom creator. Previously this was collected
     * by the form but silently dropped — a latent bug that meant every
     * subscription advanced by exactly +30 days regardless of cycle.
     */
    @ColumnInfo(name = "billing_cycle", defaultValue = "Monthly")
    val billingCycle: String = "Monthly",

    /**
     * When the user (or auto-pay link) last confirmed this subscription's
     * cycle was paid. Drives the "Paid" badge on the row so users don't
     * accidentally re-tap mark-as-paid for the same cycle (#412). The
     * mark-as-paid use case also reads this to refuse a re-tap in the
     * same cycle window — without it, a re-tap would create a new
     * phantom for the (now-future) next cycle and advance the schedule
     * again. Null when the subscription has never been marked paid.
     */
    @ColumnInfo(name = "last_paid_at")
    @Contextual
    val lastPaidAt: LocalDate? = null,

    /**
     * A plan that ends after this many payments (an EMI, a BNPL or a bank
     * instalment plan), or null for one that recurs until stopped (#1061).
     */
    @ColumnInfo(name = "total_payments", defaultValue = "NULL")
    val totalPayments: Int? = null,

    /**
     * Payments made on the plan: the "already paid" entered for one added part
     * way through, plus each payment recorded since (a matched bank charge,
     * mark-paid or a linked payment). Always 0 while [totalPayments] is null.
     */
    @ColumnInfo(name = "payments_made", defaultValue = "0")
    val paymentsMade: Int = 0,

    /**
     * A bill shared with other people, where you pay a set part of it: your
     * share in [currency], at most [amount]. Null when it isn't a fixed share.
     * [amount] stays the full charge, which is what the bank SMS matches.
     * At most one of this and [shareSplitCount] is set; see [myShare].
     */
    @ColumnInfo(name = "my_share_amount", defaultValue = "NULL")
    @Contextual
    val myShareAmount: BigDecimal? = null,

    /**
     * A bill split equally between this many people, you included (2 or more).
     * Null when it isn't split equally. See [myShare].
     */
    @ColumnInfo(name = "share_split_count", defaultValue = "NULL")
    val shareSplitCount: Int? = null,
)

/**
 * The part of this bill that is yours: the fixed share (never above the bill,
 * which a later price change can bring below it), the bill divided equally, or
 * the whole bill when it isn't shared. Not rounded, like
 * [com.pennywiseai.tracker.domain.spending.SubscriptionCost]: the display rounds.
 */
fun SubscriptionEntity.myShare(): BigDecimal {
    myShareAmount?.let { return it.min(amount).max(BigDecimal.ZERO) }
    shareSplitCount?.takeIf { it > 1 }?.let { return amount.divide(BigDecimal(it), java.math.MathContext.DECIMAL64) }
    return amount
}

/** Whether only part of this bill is yours ([myShare] is less than the bill). */
val SubscriptionEntity.isShared: Boolean
    get() = myShareAmount != null || (shareSplitCount ?: 0) > 1

@Serializable
enum class SubscriptionState {
    ACTIVE,
    HIDDEN, // Soft delete - hidden from view but kept for reactivation detection
    ENDED   // User explicitly cancelled; never auto-reactivates on new mandate SMS
}

@Serializable
enum class SubscriptionDirection {
    EXPENSE,  // Recurring money out (Netflix, mandates, EMIs)
    INCOME    // Recurring money in (wallet top-ups, allowance — phantom-created on schedule, #371)
}
