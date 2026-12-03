@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.canonicalBank
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.cards.CardStatements
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

internal object PaydayLedger {
    fun read(
        today: LocalDate,
        zone: TimeZone,
        accounts: List<SharedAccountBalanceEntity>,
        subscriptions: List<SharedSubscriptionEntity>,
        templates: List<SharedRecurringTemplateEntity>,
        cards: List<SharedCardEntity>,
        transactions: List<SharedTransactionEntity>
    ): List<PaydayProjectionRow> {
        val monthEnd = LocalDate(today.year, today.month, 1).plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
        val through = maxOf(monthEnd, today.plus(45, DateTimeUnit.DAY))
        val managedCards = cards.filter { it.cardType == "CREDIT" }
        val funding = knownFunding(accounts, managedCards)
        val income = mutableListOf<PaydayIncome>()
        val bills = mutableListOf<PaydayBill>()
        val subscriptionOccurrences = mutableMapOf<BillOccurrence, Int>()

        for (sub in subscriptions) {
            if (sub.state != "ACTIVE" || sub.amountMinor <= 0) continue
            val start = sub.nextPaymentEpochMillis?.dateIn(zone)?.takeIf { it.year in 1..9999 }
                ?: continue
            val source = fundingKey(sub.bankName, sub.accountLast4)?.takeIf { it in funding }
            val dates = subscriptionDates(start, SubscriptionCadence.parse(sub.billingCadence), sub.billingAnchorDay, today, through)
            for (on in dates) {
                val bill = PaydayBill(sub.merchantName, sub.currency, sub.amountMinor, on)
                    .withCard(sub.bankName, sub.accountLast4, managedCards, accounts) ?: continue
                bills += bill
                if (source != null) {
                    val occurrence = bill.occurrence(source)
                    subscriptionOccurrences[occurrence] = subscriptionOccurrences.getOrElse(occurrence) { 0 } + 1
                }
            }
        }
        for (template in templates) {
            if (!template.isActive || !template.valid()) continue
            val first = SharedRecurringTemplateEntity.canonicalDate(template.nextDueDate) ?: continue
            val cadence = RecurringCadence.valueOf(template.cadence)
            val next = if (first < today) RecurringSchedule.due(first, today, cadence, template.dayOfMonth)?.next ?: first else first
            if (template.transactionType == "INCOME") {
                income += PaydayIncome(template.merchantName, template.currency, next)
            } else {
                val source = fundingKey(template.bankName, template.accountLast4)?.takeIf { it in funding }
                val dates = generateSequence(next) { day -> RecurringSchedule.due(first, day, cadence, template.dayOfMonth)?.next }
                for (on in dates.takeWhile { it <= through }) {
                    val bill = PaydayBill(template.merchantName, template.currency, template.amountMinor, on)
                        .withCard(template.bankName, template.accountLast4, managedCards, accounts) ?: continue
                    val occurrence = source?.let { bill.occurrence(it) }
                    val matches = occurrence?.let { subscriptionOccurrences[it] } ?: 0
                    if (occurrence != null && matches > 0) {
                        subscriptionOccurrences[occurrence] = matches - 1
                    } else {
                        bills += bill
                    }
                }
            }
        }

        val activeCards = managedCards.filter { it.isActive }
        val missingStatements = mutableSetOf<String>()
        for (account in accounts.filter { it.isCreditCard && it.balanceMinor > 0 }) {
            if (managedCards.none { account.matchesCard(it) }) missingStatements += account.currency
        }
        for (card in activeCards) {
            val owes = (accounts.firstOrNull { it.matchesCard(card) }?.balanceMinor ?: card.lastBalanceMinor ?: 0L) > 0
            val statement = card.statementDateEpochMillis?.let(CardStatements::civilDate)?.takeIf { it <= today }
            val amount = card.statementAmountMinor?.takeIf { it >= 0 }
            val due = statement?.let { card.dueDay?.let { day -> CardStatements.dueAfter(statement.civilMillis(), day) } }
            val latestStatement = card.statementDay?.let { CardStatements.latestStatement(today.civilMillis(), it) }
            if (owes && (statement == null || amount == null || due == null ||
                    (latestStatement != null && latestStatement > statement.civilMillis()))
            ) missingStatements += card.currency
            if (statement == null || amount == null || due == null || amount == 0L) continue

            val remaining = statementRemaining(card, amount, statement, zone, transactions)
            if (remaining > 0) {
                bills += PaydayBill(card.bankName, card.currency, remaining, due.dateIn(TimeZone.UTC), isStatement = true)
            }
        }

        val balances = accounts.asSequence()
            .filter { !it.isCreditCard && (it.accountType?.uppercase() ?: "SAVINGS") in LIQUID_TYPES }
            .map { account ->
                // A statement import creates a source-less zero placeholder until a real balance arrives.
                val confirmed = account.balanceMinor != 0L || account.openingBalanceMinor != null || account.transactionId != null
                PaydayBalance(account.currency, account.balanceMinor.takeIf { confirmed })
            }.toList()
        return PaydayProjection.calculate(today, monthEnd, balances, bills, income, missingStatements)
    }

    fun paymentStart(cards: List<SharedCardEntity>, zone: TimeZone): Long? = cards.asSequence()
        .filter { it.isActive && it.cardType == "CREDIT" && (it.statementAmountMinor ?: 0L) > 0L && it.dueDay != null }
        .mapNotNull { it.statementDateEpochMillis?.let(CardStatements::civilDate) }
        .minOrNull()?.plus(1, DateTimeUnit.DAY)?.atStartOfDayIn(zone)?.toEpochMilliseconds()

    fun today(now: Long, zone: TimeZone): LocalDate = now.dateIn(zone)

    private fun subscriptionDates(
        start: LocalDate, cadence: SubscriptionCadence?, anchor: Int?, today: LocalDate, through: LocalDate
    ): Sequence<LocalDate> {
        if (cadence == null) return sequenceOf(start).filter { it in today..through }
        val elapsed = if (cadence == SubscriptionCadence.WEEKLY) {
            ((today.toEpochDays() - start.toEpochDays()) / 7).toInt()
        } else {
            ((today.year - start.year) * 12 + today.month.ordinal - start.month.ordinal) / cadence.months
        }
        return generateSequence(elapsed.coerceAtLeast(0)) { it + 1 }
            .map { if (it == 0) start else cadence.advance(start, anchor ?: start.day, it) }
            .dropWhile { it < today }.takeWhile { it <= through }
    }

    private fun PaydayBill.withCard(
        bank: String?, last4: String?, cards: List<SharedCardEntity>, accounts: List<SharedAccountBalanceEntity>
    ): PaydayBill? {
        if (last4.isNullOrBlank()) return this
        val managed = cards.filter { it.cardLast4 == last4 && (bank == null || bank.equals(it.bankName, true)) }
        val unmanaged = accounts.filter {
            it.isCreditCard && it.accountLast4 == last4 && (bank == null || bank.equals(it.bankName, true)) &&
                managed.none { card -> it.matchesCard(card) }
        }
        if (managed.size + unmanaged.size != 1) return this
        val card = managed.singleOrNull() ?: return copy(cardCurrency = unmanaged.single().currency)
        if (!card.isActive) return null
        val close = card.statementDay?.let { CardStatements.nextStatement(on.civilMillis(), it) } ?: on.civilMillis()
        val due = card.dueDay?.let { CardStatements.dueAfter(close, it) }
        return copy(settlementOn = due?.dateIn(TimeZone.UTC), cardCurrency = card.currency)
    }

    private fun statementRemaining(
        card: SharedCardEntity, amount: Long, statement: LocalDate, zone: TimeZone, transactions: List<SharedTransactionEntity>
    ): Long {
        val start = statement.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds()
        val seen = mutableSetOf<String>()
        var remaining = amount
        for (row in transactions) {
            if (remaining == 0L) break
            if (row.isDeleted || row.occurredAtEpochMillis < start || row.amountMinor <= 0 || row.currency != card.currency ||
                row.accountLast4 != card.cardLast4 || !card.bankName.equals(row.bankName, true)
            ) continue
            val payment = when (row.transactionType) {
                "TRANSFER" -> row.isTransferIn && row.transferPairId != null
                "INCOME" -> !row.isRefund && listOfNotNull(row.merchantName, row.category, row.note).none(PURCHASE_CREDIT::containsMatchIn)
                else -> false
            }
            if (!payment || !seen.add(row.transferPairId?.let { "pair:$it" } ?: "row:${row.id}")) continue
            remaining -= minOf(remaining, row.amountMinor)
        }
        return remaining
    }

    private fun SharedAccountBalanceEntity.matchesCard(card: SharedCardEntity): Boolean =
        isCreditCard && accountLast4 == card.cardLast4 && bankName.equals(card.bankName, ignoreCase = true)

    private data class FundingKey(val bank: String, val last4: String)

    private fun fundingKey(bank: String?, last4: String?): FundingKey? {
        if (bank.isNullOrBlank() || last4.isNullOrBlank()) return null
        return FundingKey(canonicalBank(bank), last4)
    }

    private fun knownFunding(
        accounts: List<SharedAccountBalanceEntity>, cards: List<SharedCardEntity>
    ): Set<FundingKey> {
        val accountSources = accounts.groupBy { fundingKey(it.bankName, it.accountLast4) }
        val cardSources = cards.groupBy { fundingKey(it.bankName, it.cardLast4) }
        return (accountSources.keys + cardSources.keys).filterNotNull().filterTo(mutableSetOf()) { key ->
            val account = accountSources[key].orEmpty()
            val card = cardSources[key].orEmpty()
            account.size <= 1 && card.size <= 1 && (account.isEmpty() || card.isEmpty() ||
                (account.single().isCreditCard && account.single().currency.equals(card.single().currency, true)))
        }
    }

    private data class BillOccurrence(
        val day: LocalDate, val currency: String, val amount: Long, val name: String, val funding: FundingKey,
        val settlement: LocalDate?, val cardCurrency: String?
    )

    private fun PaydayBill.occurrence(funding: FundingKey) = BillOccurrence(
        on, currency, amountMinor, name.trim().lowercase().replace(WHITESPACE, " "), funding, settlementOn, cardCurrency
    )

    private fun Long.dateIn(zone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(this).toLocalDateTime(zone).date

    private val LIQUID_TYPES = setOf("SAVINGS", "CURRENT", "CASH")
    private val PURCHASE_CREDIT = Regex("refund|revers|cash\\s?back|charge\\s?back", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
}
