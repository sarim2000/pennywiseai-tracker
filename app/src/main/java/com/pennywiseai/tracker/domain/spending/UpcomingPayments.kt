package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.utils.Money
import java.time.LocalDate

/**
 * The payments shown as still due, each in its own currency and on its own day:
 * each occurrence of an active expense subscription and recurring template,
 * and the card bills still to pay. Nothing here is added up.
 */
object UpcomingPayments {

    fun of(
        subscriptions: List<SubscriptionEntity>,
        recurring: List<RecurringTransactionEntity>,
        cardBills: List<CardBillStatus>,
        cards: List<AccountBalanceEntity>,
        today: LocalDate,
        end: LocalDate,
        isExcluded: (bankName: String?, accountLast4: String?) -> Boolean = { _, _ -> false },
        from: LocalDate = today,
        includeOverdue: Boolean = false,
    ): List<Bill> {
        val start = maxOf(today, from)
        val hidden = cards.filter { isExcluded(it.bankName, it.accountLast4) }
        fun counts(bank: String?, last4: String?) = !isExcluded(bank, last4) && !onCard(bank, last4, hidden)
        fun card(bank: String?, last4: String?) = cardsOf(bank, last4, cards)
        val subs = subscriptions(
            subscriptions.filter { counts(it.bankName, it.accountLast4) }, start, end, ::card, overdueBefore = today.takeIf { includeOverdue },
        )
        // A template for the same payment as a subscription is shown once.
        val templates = recurring(recurring.filter { counts(it.bankName, it.accountLast4) }, today, start, end, ::card)
            .filter { t -> subs.none { it.sameOccurrence(t) } }
        val bills = cardBills.mapNotNull { it.bill }.filter { !it.isRetired && !it.dueDate.isAfter(end) }
            .map {
                Bill(
                    name = it.label,
                    amount = Money(it.remaining, it.currency),
                    dueDate = it.dueDate,
                    isCardBill = true,
                    source = BillSource.Card(it.bankName, it.accountLast4)
                )
            }
        return (subs + templates + bills).sortedBy { it.dueDate }
    }

    private fun subscriptions(
        subscriptions: List<SubscriptionEntity>,
        start: LocalDate,
        end: LocalDate,
        card: (String?, String?) -> List<AccountBalanceEntity>,
        overdueBefore: LocalDate? = null,
    ): List<Bill> =
        subscriptions
            .filter { it.state == SubscriptionState.ACTIVE && it.direction == SubscriptionDirection.EXPENSE }
            .flatMap { s ->
                val scheduled = s.nextPaymentDate ?: return@flatMap emptyList()
                val overdue = if (overdueBefore != null && scheduled.isBefore(overdueBefore)) listOf(scheduled) else emptyList()
                val due = generateSequence(0L) { it + 1 }.map { RecurringCharge.advance(scheduled, s.billingCycle, it) }
                    .dropWhile { it.isBefore(start) }
                    .take(MAX_OCCURRENCES)
                    .takeWhile { !it.isAfter(end) }
                    .toList()
                (overdue + due).map {
                    Bill(s.merchantName, Money(s.amount, s.currency), it, source = BillSource.Subscription, seriesId = s.id)
                        .chargedTo(card(s.bankName, s.accountLast4))
                }
            }

    private fun recurring(
        templates: List<RecurringTransactionEntity>,
        today: LocalDate,
        start: LocalDate,
        end: LocalDate,
        card: (String?, String?) -> List<AccountBalanceEntity>,
    ): List<Bill> =
        templates
            .filter { it.isActive && it.transactionType == TransactionType.EXPENSE }
            .flatMap { t ->
                generateSequence(RecurringCharge.nextTemplateRun(t, today)) { t.nextDueAfter(it) }
                    .dropWhile { it.isBefore(start) }
                    .take(MAX_OCCURRENCES)
                    .takeWhile { !it.isAfter(end) }
                    .map {
                        Bill(t.merchantName, Money(t.amount, t.currency), it, source = BillSource.Recurring, seriesId = t.id)
                            .chargedTo(card(t.bankName, t.accountLast4))
                    }
                    .toList()
            }

    private fun Bill.sameOccurrence(other: Bill): Boolean =
        dueDate == other.dueDate &&
            amount.currency == other.amount.currency &&
            RecurringCharge.sameMerchant(name, other.name) &&
            RecurringCharge.sameAmount(amount.amount, other.amount.amount)

    private fun onCard(bank: String?, last4: String?, cards: List<AccountBalanceEntity>): Boolean = cardsOf(bank, last4, cards).isNotEmpty()

    private fun cardsOf(bank: String?, last4: String?, cards: List<AccountBalanceEntity>): List<AccountBalanceEntity> =
        if (last4 == null) {
            emptyList()
        } else {
            cards.filter { it.isCreditCard && it.accountLast4 == last4 && (bank == null || it.bankName.equals(bank, ignoreCase = true)) }
        }

    private fun Bill.chargedTo(cards: List<AccountBalanceEntity>): Bill {
        if (cards.isEmpty()) return this
        val card = cards.singleOrNull() ?: return copy(onCreditCard = true)
        return copy(
            onCreditCard = true,
            cardDueDate = card.cardDueDay?.let { CardBills.dueDateFor(dueDate, card.statementDay, it) },
            cardCurrency = card.currency,
        )
    }

    private const val MAX_OCCURRENCES = 400
}
