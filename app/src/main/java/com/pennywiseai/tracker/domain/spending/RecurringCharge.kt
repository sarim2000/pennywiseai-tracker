package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.loan.SplitRules
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * Pure matching rules for "is this charge the same recurring bill?" — shared by
 * the SMS→subscription matcher and the repeat-charge detector so both agree.
 */
object RecurringCharge {

    /** Charges that can pay a bill. Refunds (INCOME) and transfers never do. */
    val SPEND_TYPES = setOf(TransactionType.EXPENSE, TransactionType.CREDIT)

    /** Lower-cased letters/digits only, so "NETFLIX" and "Netflix.com" compare equal. */
    fun merchantKey(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Same key. No prefix match: "swiggy" would swallow "swiggyone", so a food
     * order could pay or reprice a Swiggy One bill.
     */
    fun sameMerchant(a: String, b: String): Boolean {
        val key = merchantKey(a)
        return key.isNotEmpty() && key == merchantKey(b)
    }

    /**
     * Whether [charge] can pay [subscription] without asking: every part of the funding
     * account the subscription names (bank, account number) is on the charge and the
     * same. A charge that doesn't say which account it came from can't pay a bill tied
     * to one; a bill that names no account can be paid from any.
     */
    fun couldBePaidFrom(subscription: SubscriptionEntity, charge: TransactionEntity): Boolean {
        fun meets(required: String?, actual: String?) =
            required.isNullOrBlank() || (!actual.isNullOrBlank() && required.trim().equals(actual.trim(), ignoreCase = true))
        return meets(subscription.bankName, charge.bankName) && meets(subscription.accountLast4, charge.accountNumber)
    }

    /** Within 5% of the larger amount — symmetric, so match(a, b) == match(b, a). */
    fun sameAmount(a: BigDecimal, b: BigDecimal): Boolean =
        a.subtract(b).abs() <= a.max(b).multiply(BigDecimal("0.05"))

    /**
     * The billing cycle implied by the days between two charges, or null when the
     * gap isn't a cadence. Values match [SubscriptionEntity.billingCycle] strings.
     */
    fun cycleForGap(days: Long): String? = when (days) {
        in 6L..8L -> "Weekly"
        in 26L..35L -> "Monthly"
        in 85L..97L -> "Quarterly"
        in 175L..190L -> "Semi-Annual"
        in 350L..380L -> "Annual"
        else -> null
    }

    /**
     * A charge can pay the cycle due [dueDate] from [DUE_WINDOW_DAYS] before it
     * on. A same-amount purchase earlier in the cycle doesn't; one any time
     * after does, so a bill whose schedule fell behind still catches up.
     */
    fun canPayCycle(dueDate: LocalDate?, chargeDate: LocalDate): Boolean =
        dueDate == null || !chargeDate.isBefore(dueDate.minusDays(DUE_WINDOW_DAYS))

    /**
     * The bill came due at a new price: the charge lands within 5 days of
     * [dueDate] at between half and double [billedAmount]. A charge at the same
     * amount is a plain match ([sameAmount]), not a price change.
     */
    fun isPriceChange(
        billedAmount: BigDecimal,
        dueDate: LocalDate?,
        chargeAmount: BigDecimal,
        chargeDate: LocalDate
    ): Boolean {
        if (dueDate == null || sameAmount(billedAmount, chargeAmount)) return false
        if (!inDueWindow(dueDate, chargeDate)) return false
        return chargeAmount >= billedAmount.multiply(BigDecimal("0.5")) &&
            chargeAmount <= billedAmount.multiply(BigDecimal("2"))
    }

    /**
     * An in-app "mark paid" of the cycle due [scheduled] repeats the payment made
     * on [lastPaid]: a full cycle hasn't passed since it ([cycleAfterLastPaid]),
     * and either the cycle isn't due within [EARLY_PAY_DAYS] or that payment was
     * under [EARLY_PAY_DAYS] ago. The due-soon check lets a bill paid late last
     * cycle still be paid on time this one; the paid-just-now check stops a
     * second tap after a late payment that left the next cycle due soon.
     */
    fun isRetap(lastPaid: LocalDate, cycleAfterLastPaid: LocalDate, scheduled: LocalDate, today: LocalDate): Boolean =
        today.isBefore(cycleAfterLastPaid) &&
            (today.isBefore(scheduled.minusDays(EARLY_PAY_DAYS)) || today.isBefore(lastPaid.plusDays(EARLY_PAY_DAYS)))

    /**
     * [date] moved [times] billing cycles on (back, when negative). Months and years
     * use calendar arithmetic, so "Monthly" lands on the same day of the month, not
     * 30 days on. An unknown cycle moves monthly, so a hand-made row never stays put.
     */
    fun advance(date: LocalDate, billingCycle: String, times: Long = 1): LocalDate =
        when (billingCycle.uppercase()) {
            "WEEKLY" -> date.plusWeeks(times)
            "MONTHLY" -> date.plusMonths(times)
            "QUARTERLY" -> date.plusMonths(3L * times)
            "SEMI-ANNUAL", "SEMI ANNUAL", "SEMIANNUAL" -> date.plusMonths(6L * times)
            "ANNUAL", "YEARLY" -> date.plusYears(times)
            else -> date.plusMonths(times)
        }

    /**
     * A new plan's first payment from [today] on: [anchor] (the charge that started
     * it) a [billingCycle] or more on. At least one cycle, each counted from
     * [anchor], so Jan 31 monthly is Feb 28 and then Mar 31, not Mar 28.
     */
    fun firstCycleFrom(anchor: LocalDate, billingCycle: String, today: LocalDate): LocalDate {
        var cycles = 1L
        while (advance(anchor, billingCycle, cycles).isBefore(today)) cycles++
        return advance(anchor, billingCycle, cycles)
    }

    /**
     * The next payment as the Subscriptions screen shows it: [scheduled], moved on a
     * [billingCycle] at a time while it's in the past. Each step counts from
     * [scheduled], so a bill due on the 31st comes back to the 31st after February.
     * A payment due today stays today: a paid bill has already moved on
     * ([com.pennywiseai.tracker.data.repository.SubscriptionRepository.recordCharge]),
     * so one still on today hasn't been seen paid. Anything else that names a
     * subscription's next date reads this, so the two never disagree.
     */
    fun nextPaymentShown(scheduled: LocalDate, billingCycle: String, today: LocalDate): LocalDate {
        var cycles = 0L
        var next = scheduled
        while (next.isBefore(today)) next = advance(scheduled, billingCycle, ++cycles)
        return next
    }

    /**
     * The payment a charge on [chargeDate] would be for: [scheduled], moved on a
     * [billingCycle] at a time until it's no more than [DUE_WINDOW_DAYS] before the
     * charge. A stored date stays a cycle or more behind when a payment went
     * unrecorded (a new price the user didn't confirm), and the charges after it
     * must still be measured against their own cycle. Null when nothing is scheduled.
     */
    fun dueAround(scheduled: LocalDate?, billingCycle: String, chargeDate: LocalDate): LocalDate? =
        scheduled?.let { nextPaymentShown(it, billingCycle, chargeDate.minusDays(DUE_WINDOW_DAYS)) }

    /**
     * Whether [charge] looks like [sub] billed at a new price: a spend at the same
     * merchant in the same currency, landing near the cycle around it ([dueAround]),
     * at a new amount between half and double ([isPriceChange]). The SMS alert and the
     * bill's "Update price" decide by this. Like the payment matcher, it doesn't look
     * at the account: a bank often sends a bill's charge from a card or with no number.
     */
    fun isNewPriceFor(sub: SubscriptionEntity, charge: TransactionEntity): Boolean {
        if (sub.direction != SubscriptionDirection.EXPENSE || charge.transactionType !in SPEND_TYPES) return false
        if (!sub.currency.equals(charge.currency, ignoreCase = true) || !sameMerchant(sub.merchantName, charge.merchantName)) {
            return false
        }
        val date = charge.dateTime.toLocalDate()
        return isPriceChange(sub.amount, dueAround(sub.nextPaymentDate, sub.billingCycle, date), charge.amount, date)
    }

    /**
     * A charge at the exact amount of one of [bills] due around then is that one's payment,
     * even a second one, and never another's new price: one due months away (an annual plan)
     * can't claim it. A real new price at a sibling's amount is missed, rather than a bill
     * paid twice reading as another's new price (or settling it while it's still due).
     * Looser about the account than [couldBePaidFrom]: only a different one rules a bill
     * out ([namesAnotherAccount]).
     */
    fun paysAtItsPrice(bills: Collection<SubscriptionEntity>, charge: TransactionEntity): Boolean =
        bills.any {
            it.direction == SubscriptionDirection.EXPENSE &&
                it.currency.equals(charge.currency, ignoreCase = true) &&
                sameMerchant(it.merchantName, charge.merchantName) &&
                !namesAnotherAccount(it, charge) &&
                sameAmount(it.amount, charge.amount) &&
                dueNear(it, charge.dateTime.toLocalDate())
        }

    /**
     * [charge] is another of [bills]' payment ([paysAtItsPrice]), so not [sub]'s at a new
     * price. One at [sub]'s own price can still be its own.
     */
    fun paysAnother(sub: SubscriptionEntity, charge: TransactionEntity, bills: Collection<SubscriptionEntity>): Boolean =
        !sameAmount(sub.amount, charge.amount) && paysAtItsPrice(bills, charge)

    /**
     * Both name a bank, or both an account number, and they differ. A bill added with
     * "No account" ([UNLINKED_BANK]) or a charge without a number names none.
     */
    private fun namesAnotherAccount(sub: SubscriptionEntity, charge: TransactionEntity): Boolean {
        fun named(value: String?) = value?.trim()?.takeUnless { it.isEmpty() || it.equals(UNLINKED_BANK, ignoreCase = true) }
        fun differ(a: String?, b: String?): Boolean {
            val one = named(a) ?: return false
            val other = named(b) ?: return false
            return !one.equals(other, ignoreCase = true)
        }
        return differ(sub.bankName, charge.bankName) || differ(sub.accountLast4, charge.accountNumber)
    }

    /**
     * Whether a payment of [sub] falls within [DUE_WINDOW_DAYS] of [date]: the
     * scheduled one around it, or the one before. One with no schedule might.
     */
    private fun dueNear(sub: SubscriptionEntity, date: LocalDate): Boolean {
        val scheduled = sub.nextPaymentDate ?: return true
        val next = nextPaymentShown(scheduled, sub.billingCycle, date)
        return listOf(next, advance(next, sub.billingCycle, -1)).any { inDueWindow(it, date) }
    }

    private fun inDueWindow(dueDate: LocalDate, date: LocalDate): Boolean =
        Math.abs(ChronoUnit.DAYS.between(dueDate, date)) <= DUE_WINDOW_DAYS

    /**
     * The newest of [charges] that bills [sub] at a new price ([isNewPriceFor]) and
     * that nothing has settled yet: not recorded against a bill already, after the
     * bill's last payment, and not the payment of another of [bills] ([paysAtItsPrice]).
     * Null when there's none.
     */
    fun pendingNewPrice(
        sub: SubscriptionEntity,
        charges: List<TransactionEntity>,
        bills: Collection<SubscriptionEntity>,
    ): TransactionEntity? =
        charges.asSequence()
            .filter { !it.isDeleted && !it.isRecurring }
            .filter { charge -> sub.lastPaidAt?.let { charge.dateTime.toLocalDate().isAfter(it) } ?: true }
            .filter { isNewPriceFor(sub, it) && !paysAtItsPrice(bills, it) }
            .maxByOrNull { it.dateTime }

    /**
     * Which of [charges] (recent ones at [sub]'s merchant, in its currency) the
     * mark-as-paid sheet offers to link, up to [limit]. One at the bill's own price
     * is offered whatever its date, and comes first. One at another price is offered
     * only within [DUE_WINDOW_DAYS] of the payment around it ([dueAround]), so an
     * ordinary purchase there isn't, but at any amount, so a monthly plan's switch to
     * an annual one is, unless it's the payment of another of [bills] ([paysAnother]).
     * The newest of those always gets a place, however many are at the bill's own price.
     * An income subscription is never paid by an expense.
     */
    fun linkCandidates(
        sub: SubscriptionEntity,
        charges: List<TransactionEntity>,
        bills: Collection<SubscriptionEntity>,
        limit: Int,
    ): List<TransactionEntity> {
        if (sub.direction == SubscriptionDirection.INCOME) return emptyList()
        val (atItsPrice, atAnother) = charges.sortedByDescending { it.dateTime }.partition { sameAmount(sub.amount, it.amount) }
        val nearDue = atAnother.filter {
            val date = it.dateTime.toLocalDate()
            dueAround(sub.nextPaymentDate, sub.billingCycle, date)?.let { due -> inDueWindow(due, date) } ?: false
        }.filterNot { paysAnother(sub, it, bills) }
        val ownPlaces = if (nearDue.isEmpty()) limit else limit - 1
        return (atItsPrice.take(ownPlaces) + nearDue).take(limit)
    }

    /**
     * [sub] moved to another plan: [newAmount] every [billingCycle]. The old plan's
     * payment count goes, so the new one doesn't end on it, and a fixed share keeps its
     * part of the bill: 65 of 130 a month is 650 of 1,300 a year. An equal split
     * follows the amount by itself.
     */
    fun onNewPlan(sub: SubscriptionEntity, newAmount: BigDecimal, billingCycle: String): SubscriptionEntity = sub.copy(
        amount = newAmount,
        billingCycle = billingCycle,
        totalPayments = null,
        paymentsMade = 0,
        myShareAmount = sub.myShareAmount?.let { share ->
            if (sub.amount.signum() <= 0) {
                share
            } else {
                share.min(sub.amount).multiply(newAmount)
                    .divide(sub.amount, SplitRules.fractionDigits(sub.currency), RoundingMode.HALF_UP)
            }
        },
    )

    /**
     * A template's next run as bills and incomes count it: its [RecurringTransactionEntity.nextDueDate],
     * or, when that's already past, its first run after [today]. One already due is the
     * daily worker's to post, and posting moves the schedule past today.
     */
    fun nextTemplateRun(template: RecurringTransactionEntity, today: LocalDate): LocalDate =
        if (template.nextDueDate.isBefore(today)) {
            generateSequence(template.nextDueAfter(template.nextDueDate)) { template.nextDueAfter(it) }.first { it.isAfter(today) }
        } else {
            template.nextDueDate
        }

    /**
     * [sub] once a payment on [paidAt] has moved its schedule to [next]. A plan with
     * [SubscriptionEntity.totalPayments] counts the payment, and its last one ends
     * the plan where it stands: ENDED, so reminders and the totals drop it, with
     * the date left on the payment just made rather than a cycle that won't come.
     */
    fun afterPayment(sub: SubscriptionEntity, paidAt: LocalDate, next: LocalDate): SubscriptionEntity {
        val total = sub.totalPayments ?: return sub.copy(lastPaidAt = paidAt, nextPaymentDate = next)
        val made = sub.paymentsMade + 1
        return if (made < total) {
            sub.copy(lastPaidAt = paidAt, nextPaymentDate = next, paymentsMade = made)
        } else {
            sub.copy(lastPaidAt = paidAt, paymentsMade = made, state = SubscriptionState.ENDED)
        }
    }

    /** Whether [sub] is a plan whose last payment is made ([afterPayment]): there's no next one to name. */
    fun isPlanDone(sub: SubscriptionEntity): Boolean = sub.state == SubscriptionState.ENDED && sub.totalPayments != null

    /** What's left to pay on a plan: one [SubscriptionEntity.amount] per payment left. Null for one with no end. */
    fun amountLeft(sub: SubscriptionEntity): BigDecimal? = sub.totalPayments?.let { total ->
        sub.amount.multiply(BigDecimal((total - sub.paymentsMade).coerceAtLeast(0)))
    }

    /**
     * The month of a plan's last payment if none is missed. Null for one with no end, no date or nothing left
     * to pay. A month, because one due on the 31st moves to an earlier day as it passes shorter months.
     * Null too when that month is over by [today]: payments were missed or not recorded, so the end isn't known.
     */
    fun lastPaymentMonth(sub: SubscriptionEntity, today: LocalDate = LocalDate.now()): YearMonth? {
        val left = (sub.totalPayments ?: return null) - sub.paymentsMade
        return sub.nextPaymentDate?.takeIf { left > 0 }?.let { YearMonth.from(advance(it, sub.billingCycle, left - 1L)) }
            ?.takeIf { it >= YearMonth.from(today) }
    }

    const val EARLY_PAY_DAYS = 3L
    const val DUE_WINDOW_DAYS = 5L

    /** The bank name saved for "No account". */
    private const val UNLINKED_BANK = "Manual Entry"
}
