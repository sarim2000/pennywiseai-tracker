package com.pennywiseai.tracker.domain.usecase

import android.util.Log
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.BuiltinCategoryNames
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.spending.RecurringCharge
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject

/**
 * User-initiated counterpart to [GenerateIncomeAutopayUseCase]: when the
 * user manually confirms they paid (or received) a subscription this cycle,
 * materialise the matching transaction and advance the subscription's
 * `next_payment_date` by its billing cycle. Issue #412.
 *
 * Direction handling:
 *  - EXPENSE — most expense subs auto-create a transaction from an SMS
 *    (UPI mandate, card auto-debit). This use case covers the manual-pay
 *    subset: cash, in-person card swipes, off-platform payments. Creates a
 *    TransactionType.EXPENSE row.
 *  - INCOME — already auto-created by GenerateIncomeAutopayUseCase on
 *    schedule. User-initiated marks here let early-payers confirm before
 *    the next scan; idempotent dedup ensures no double-count.
 *
 * Idempotency:
 *  - EXPENSE rows use `"subpay-<subId>-<scheduledDate>"` as the transaction
 *    hash, where `scheduledDate` is the subscription's CURRENT
 *    `nextPaymentDate` (not the user-chosen payment date). Tapping mark-as-
 *    paid twice for the same cycle dedup's via
 *    [TransactionRepository.getTransactionByHash].
 *  - INCOME rows use the SAME `"autopay-<subId>-<scheduledDate>"` shape as
 *    the autopay use case so manual + auto can't double-fire on the same
 *    cycle.
 *
 * The created transaction's `dateTime` is set to the user-chosen
 * `paymentDate` (so the spend lands on the right day in reports). The
 * subscription's `nextPaymentDate` is advanced by exactly one billing
 * cycle from the previously-scheduled date (NOT from `paymentDate`) so
 * cycle drift can't accumulate when the user pays a few days early/late.
 */
class MarkSubscriptionPaidUseCase @Inject constructor(
    private val database: PennyWiseDatabase,
    private val subscriptionRepository: SubscriptionRepository,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
) {

    sealed class Result {
        data class Created(val transactionId: Long, val nextPaymentDate: LocalDate) : Result()
        /**
         * User linked an existing bank-derived transaction to this cycle.
         * No new phantom row inserted; schedule advanced. The linked
         * transaction stays as-is so anything else (split, recategorise,
         * delete) still works on it.
         */
        data class Linked(val transactionId: Long, val nextPaymentDate: LocalDate) : Result()
        data class AlreadyMarked(val nextPaymentDate: LocalDate) : Result()
        data object SubscriptionNotFound : Result()
        data object NoScheduledDate : Result()

        /** The charge meant as this bill's new price is another bill's payment. Nothing changed. */
        data object PaysAnotherBill : Result()
    }

    /**
     * [reminderDueDate] is set by the "due tomorrow" reminder: it pays exactly
     * that cycle, and only while the bill is still active and due then — a
     * stale reminder (already paid, skipped, edited or ended) does nothing.
     * That replaces the time-based re-tap guard, which can't tell a late
     * payment of last cycle from an on-time payment of this one.
     *
     * The read and the write share one transaction, so a bank charge recorded
     * meanwhile can't be overwritten with dates from a stale read.
     */
    suspend fun execute(
        subscriptionId: Long,
        paymentDate: LocalDate = LocalDate.now(),
        reminderDueDate: LocalDate? = null,
    ): Result = database.withTransaction { pay(subscriptionId, paymentDate, reminderDueDate) }

    private suspend fun pay(subscriptionId: Long, paymentDate: LocalDate, reminderDueDate: LocalDate?): Result {
        val sub = subscriptionRepository.getSubscriptionById(subscriptionId)
            ?: return Result.SubscriptionNotFound
        val scheduled = sub.nextPaymentDate ?: return Result.NoScheduledDate

        if (reminderDueDate != null) {
            if (sub.state != SubscriptionState.ACTIVE || scheduled != reminderDueDate) {
                return Result.AlreadyMarked(nextPaymentDate = scheduled)
            }
        } else if (isRetap(sub.lastPaidAt, scheduled, sub.billingCycle)) {
            return Result.AlreadyMarked(nextPaymentDate = scheduled)
        }

        val isIncome = sub.direction == SubscriptionDirection.INCOME
        val hash = if (isIncome) {
            "autopay-${sub.id}-$scheduled"
        } else {
            "subpay-${sub.id}-$scheduled"
        }

        // Hash-level guard catches the unlikely race where lastPaidAt
        // wasn't yet written (crash between insert and markPaid).
        val existing = transactionRepository.getTransactionByHash(hash)
        if (existing != null) {
            val nextDate = subscriptionRepository.advance(scheduled, sub.billingCycle)
            subscriptionRepository.markPaid(sub.id, paymentDate, nextDate)
            return Result.AlreadyMarked(nextDate)
        }

        val txnType = if (isIncome) TransactionType.INCOME else TransactionType.EXPENSE
        val txnDate = paymentDate.atStartOfDay()
        val transaction = TransactionEntity(
            amount = sub.amount,
            merchantName = sub.merchantName,
            category = sub.category ?: if (isIncome) "Income" else subscriptionsCategoryName(),
            transactionType = txnType,
            dateTime = txnDate,
            description = if (isIncome) "Marked received" else "Marked paid",
            bankName = sub.bankName,
            accountNumber = sub.accountLast4,
            currency = sub.currency,
            transactionHash = hash,
            isRecurring = true,
            createdAt = LocalDateTime.now(),
            updatedAt = LocalDateTime.now(),
        )

        // Insert the payment and move the funding account's balance atomically.
        // Previously the transaction was inserted raw with no account and no
        // balance update, so marking a subscription paid never touched the
        // account it was paid from (#570). No-op balance side for SMS accounts
        // and when the subscription has no funding account.
        val rowId = accountBalanceRepository.insertTransactionWithBalance(
            transaction = transaction,
            bankName = sub.bankName,
            accountLast4 = sub.accountLast4,
        )

        val nextDate = subscriptionRepository.advance(scheduled, sub.billingCycle)
        subscriptionRepository.markPaid(sub.id, paymentDate, nextDate)

        Log.i(
            TAG,
            "Marked sub=${sub.id} ${sub.merchantName} paid on $paymentDate " +
                "→ txn=$rowId, nextPaymentDate=$nextDate",
        )
        return if (rowId != -1L) {
            Result.Created(transactionId = rowId, nextPaymentDate = nextDate)
        } else {
            Result.AlreadyMarked(nextDate)
        }
    }

    /**
     * Link an existing bank-derived transaction to this subscription's
     * current cycle — used when an auto-pay charge already arrived via
     * SMS and the user wants to acknowledge it as the cycle payment
     * (avoiding a duplicate phantom row). Advances `nextPaymentDate` by
     * the billing cycle and marks the charge recurring, as an SMS-matched
     * payment is, so it isn't offered to another bill.
     */
    suspend fun linkExisting(subscriptionId: Long, transactionId: Long): Result =
        database.withTransaction { link(subscriptionId, transactionId, newPlan = null) }

    /**
     * [linkExisting] for a charge at another price (a plan switch): the bill takes
     * the charge's amount and, when given, a new [billingCycle], and its next
     * payment is a cycle on from the charge. Only for a charge in the bill's own
     * currency; any other is linked at the old price.
     */
    suspend fun linkWithNewPrice(subscriptionId: Long, transactionId: Long, billingCycle: String?): Result =
        database.withTransaction { link(subscriptionId, transactionId, NewPlan(billingCycle)) }

    /** The plan a linked charge moves the bill to: its amount, every [billingCycle] (null keeps the bill's). */
    private data class NewPlan(val billingCycle: String?)

    private suspend fun link(subscriptionId: Long, transactionId: Long, newPlan: NewPlan?): Result {
        val sub = subscriptionRepository.getSubscriptionById(subscriptionId)
            ?: return Result.SubscriptionNotFound
        val scheduled = sub.nextPaymentDate ?: return Result.NoScheduledDate

        // Re-checked here: the sheet's list was read when it opened. A charge gone,
        // already paying a bill, or from before the last payment pays nothing now.
        val linkedTxn = transactionRepository.getTransactionById(transactionId)
            ?.takeUnless { it.isDeleted || it.isRecurring }
            ?.takeIf { txn -> sub.lastPaidAt?.let { txn.dateTime.toLocalDate().isAfter(it) } ?: true }
            ?: return Result.AlreadyMarked(nextPaymentDate = scheduled)
        val paidAt = linkedTxn.dateTime.toLocalDate()

        val takesNewPrice = newPlan != null && linkedTxn.currency.equals(sub.currency, ignoreCase = true)
        // A switch to another cycle starts at a charge after the last payment, whatever
        // the old cycle says: the guard would refuse an Annual bill's switch.
        val switchesCycle = takesNewPrice && newPlan.billingCycle?.equals(sub.billingCycle, ignoreCase = true) == false
        // Same-cycle re-tap guard — see [execute] for the semantic.
        if (!switchesCycle && isRetap(sub.lastPaidAt, scheduled, sub.billingCycle)) {
            return Result.AlreadyMarked(nextPaymentDate = scheduled)
        }

        if (takesNewPrice) {
            // Another bill's payment, like the sheet's list: it may have been added or edited since.
            val bills = subscriptionRepository.activeExpenseSubscriptionsFor(linkedTxn.merchantName, linkedTxn.currency)
            if (RecurringCharge.paysAnother(sub, linkedTxn, bills)) return Result.PaysAnotherBill
            subscriptionRepository.recordPriceChange(sub, linkedTxn.amount, paidAt, newPlan.billingCycle)
            transactionRepository.updateTransaction(linkedTxn.copy(isRecurring = true))
            val next = subscriptionRepository.getSubscriptionById(sub.id)?.nextPaymentDate ?: scheduled
            Log.i(TAG, "Linked txn=$transactionId to sub=${sub.id} at its new price → nextPaymentDate=$next")
            return Result.Linked(transactionId = transactionId, nextPaymentDate = next)
        }

        val nextDate = subscriptionRepository.advance(scheduled, sub.billingCycle)
        subscriptionRepository.markPaid(sub.id, paidAt, nextDate)
        transactionRepository.updateTransaction(linkedTxn.copy(isRecurring = true))

        Log.i(
            TAG,
            "Linked existing txn=$transactionId to sub=${sub.id} ${sub.merchantName} " +
                "→ nextPaymentDate=$nextDate (no new transaction created)",
        )
        return Result.Linked(transactionId = transactionId, nextPaymentDate = nextDate)
    }

    // In-app re-tap guard: see [RecurringCharge.isRetap]. Anchored on the last
    // payment, not only the (sliding) schedule, so tapping again can't march
    // the schedule forward one cycle per tap.
    private fun isRetap(lastPaid: LocalDate?, scheduled: LocalDate, cycle: String): Boolean =
        lastPaid != null &&
            RecurringCharge.isRetap(lastPaid, subscriptionRepository.advance(lastPaid, cycle), scheduled, LocalDate.now())

    /**
     * The built-in "Subscriptions" by its current name, should the user have renamed
     * it (#823). Read from the database rather than [BuiltinCategoryNames]: a bill
     * reminder's action can start the process before that mirror's first load.
     */
    private suspend fun subscriptionsCategoryName(): String =
        database.categoryDao().getAllCategoriesList().firstOrNull { it.builtinKey == SUBSCRIPTIONS }?.name
            ?: SUBSCRIPTIONS

    private companion object {
        const val SUBSCRIPTIONS = "Subscriptions"
        const val TAG = "MarkSubscriptionPaid"
    }
}
