package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedAccountItem
import com.pennywiseai.shared.SharedBudgetItem
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.canonicalBank
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.domain.cards.CardStatements
import com.pennywiseai.shared.domain.cards.SharedCardStatementStatus
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus

data class SafeToSpendAccountIdentity(val bankName: String, val last4: String, val currency: String)

data class SafeToSpendAccount(
    val account: SharedAccountItem,
    val amountMinor: Long?,
    val isExcluded: Boolean,
    val isTrackingGap: Boolean
) {
    internal val counted: Boolean get() = !isExcluded && !isTrackingGap
}

data class SafeToSpendCommitment(
    val id: String,
    val name: String,
    val currency: String,
    val amountMinor: Long,
    val dueOn: Long,
    val subscriptionId: Long? = null,
    val cardLast4: String? = null,
    val bankName: String? = null
)

data class SafeToSpendCardGap(val bankName: String, val last4: String, val currency: String)

data class SafeToSpendBudget(val id: Long, val name: String, val remainingMinor: Long, val endEpochMillis: Long)

data class SafeToSpendCurrency(
    val currency: String,
    val amountMinor: Long?,
    val perDayMinor: Long?,
    val balanceMinor: Long?,
    val commitmentsMinor: Long?,
    val budget: SafeToSpendBudget?,
    val isCapped: Boolean,
    val isPartial: Boolean,
    val accounts: List<SafeToSpendAccount>,
    val commitments: List<SafeToSpendCommitment>,
    val cardsNeedingStatement: List<SafeToSpendCardGap>
)

data class SafeToSpendSnapshot(val through: Long, val currencies: List<SafeToSpendCurrency>)

internal object SafeToSpend {
    fun calendarEnd(today: LocalDate): LocalDate = LocalDate(today.year, today.month, 1)
        .plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)

    fun isSpendable(row: SharedAccountBalanceEntity): Boolean = !row.isCreditCard &&
        row.accountType?.uppercase() !in setOf("CREDIT", "LOAN", "INVESTMENT")

    fun account(row: SharedAccountBalanceEntity, item: SharedAccountItem, excluded: Set<SafeToSpendAccountIdentity>): SafeToSpendAccount {
        // Statement import can create a source-less zero before there is any known balance.
        val confirmed = row.balanceMinor != 0L || row.openingBalanceMinor != null || row.transactionId != null
        val trackingGap = row.balanceMinor < 0 && (row.accountType.equals("CASH", true) || row.accountType.equals("WALLET", true) || row.accountLast4 == "WALLET")
        val identity = SafeToSpendAccountIdentity(row.bankName, row.accountLast4, row.currency.uppercase())
        return SafeToSpendAccount(item, row.balanceMinor.takeIf { confirmed }, identity in excluded, trackingGap)
    }

    fun commitments(
        today: LocalDate,
        end: LocalDate,
        zone: TimeZone,
        subscriptions: List<SharedSubscriptionEntity>,
        cards: List<SharedCardEntity>,
        statements: List<SharedCardStatementStatus>
    ): Pair<List<SafeToSpendCommitment>, List<SafeToSpendCardGap>> {
        val bills = mutableListOf<SafeToSpendCommitment>()
        val gaps = mutableSetOf<SafeToSpendCardGap>()
        for (statement in statements) {
            val remaining = statement.remainingMinor
            val due = statement.dueDateEpochMillis
            if (statement.needsStatement || statement.isPartial) {
                gaps += SafeToSpendCardGap(statement.bankName, statement.cardLast4, statement.currency)
            }
            if (remaining != null && remaining > 0 && due != null) {
                bills += SafeToSpendCommitment(
                    id = "card:${statement.bankName.length}:${statement.bankName}:${statement.cardLast4}",
                    name = statement.bankName, currency = statement.currency, amountMinor = remaining, dueOn = due,
                    cardLast4 = statement.cardLast4, bankName = statement.bankName
                )
            }
        }
        for (subscription in subscriptions) {
            if (!subscription.isExpense || subscription.state != "ACTIVE" || subscription.amountMinor <= 0) continue
            val scheduled = subscription.nextPaymentEpochMillis?.let { SubscriptionRecognition.day(it, zone) } ?: continue
            if (scheduled < today || scheduled > end) continue
            val bank = subscription.bankName?.takeUnless { it.isBlank() }
            fun matchesCard(name: String, last4: String): Boolean = last4 == subscription.accountLast4 &&
                (bank == null || canonicalBank(bank) == canonicalBank(name))
            val matchedCards = cards.filter { matchesCard(it.bankName, it.cardLast4) }
            val matchedStatements = statements.filter { matchesCard(it.bankName, it.cardLast4) }
            if (matchedCards.size > 1 || matchedStatements.size > 1) {
                gaps += matchedCards.map { SafeToSpendCardGap(it.bankName, it.cardLast4, it.currency) }
                gaps += matchedStatements.map { SafeToSpendCardGap(it.bankName, it.cardLast4, it.currency) }
                continue
            }
            val matchedCard = matchedCards.singleOrNull()
            if (matchedCard?.isActive == false) {
                if (bank == null) gaps += SafeToSpendCardGap(matchedCard.bankName, matchedCard.cardLast4, matchedCard.currency)
                continue
            }
            val statement = matchedStatements.singleOrNull()
            val due = if (statement == null) {
                scheduled.civilMillis()
            } else {
                val scheduledDay = scheduled.civilMillis()
                val closed = statement.statementDateEpochMillis
                // The owed amount on an entered statement already represents charges up to its closing day.
                if (closed != null && scheduledDay <= closed && statement.statementAmountMinor != null) continue
                val card = cards.firstOrNull { it.id == statement.cardId }
                val closingDay = card?.statementDay?.let { CardStatements.nextStatement(scheduledDay, it) } ?: scheduledDay
                val settlement = card?.dueDay?.let { CardStatements.dueAfter(closingDay, it) }
                if (settlement != null && settlement > end.civilMillis()) continue
                if (settlement == null || !statement.currency.equals(subscription.currency, true)) {
                    gaps += SafeToSpendCardGap(statement.bankName, statement.cardLast4, statement.currency)
                    continue
                }
                settlement
            }
            bills += SafeToSpendCommitment(
                id = "subscription:${subscription.id}", name = subscription.merchantName, currency = subscription.currency,
                amountMinor = subscription.amountMinor, dueOn = due, subscriptionId = subscription.id
            )
        }
        return bills to gaps.toList()
    }

    fun calculate(
        today: LocalDate,
        end: LocalDate,
        now: Long,
        accounts: List<SafeToSpendAccount>,
        bills: List<SafeToSpendCommitment>,
        budgets: List<SharedBudgetItem>,
        cardsNeedingStatement: List<SafeToSpendCardGap>
    ): SafeToSpendSnapshot {
        val endMillis = end.civilMillis()
        val todayMillis = today.civilMillis()
        if (end < today) return SafeToSpendSnapshot(endMillis, emptyList())
        val days = end.toEpochDays() - today.toEpochDays() + 1L
        val due = bills.filter { it.amountMinor > 0 && it.dueOn <= endMillis &&
            (it.cardLast4 != null || it.dueOn >= todayMillis) }.sortedBy { it.dueOn }
        val accountGroups = accounts.groupBy { it.account.currency.uppercase() }
        val billGroups = due.groupBy { it.currency.uppercase() }
        val cardGroups = cardsNeedingStatement.groupBy { it.currency.uppercase() }
        val caps = budgets.asSequence().filter {
            it.isActive && it.groupType == "LIMIT" && it.categoryBreakdowns.isEmpty() &&
                now >= it.startEpochMillis && now < it.endEpochMillis && it.limitMinor >= 0 && it.spentMinor >= 0
        }.groupBy { it.currency.uppercase() }.mapValues { (_, limits) ->
            limits.map {
                SafeToSpendBudget(it.id, it.name, (it.limitMinor - it.spentMinor).coerceAtLeast(0L), it.endEpochMillis)
            }.minWithOrNull(compareBy({ it.remainingMinor }, { it.id }))
        }
        val currencies = (accountGroups.keys + billGroups.keys + cardGroups.keys).sorted()
        return SafeToSpendSnapshot(endMillis, currencies.map { currency ->
            val rows = accountGroups[currency].orEmpty()
            val eligible = rows.filter { it.counted }
            val known = eligible.mapNotNull { it.amountMinor }
            val countedBalance = known.takeIf { it.isNotEmpty() }?.let(::sum)
            val obligations = billGroups[currency].orEmpty()
            val setAside = sum(obligations.map { it.amountMinor })
            val cash = if (countedBalance != null && setAside != null) add(countedBalance, -setAside) else null
            val budget = caps[currency]
            val result = cash?.let { free -> budget?.remainingMinor?.let { minOf(it, free) } ?: free }
            val cards = cardGroups[currency].orEmpty()
            SafeToSpendCurrency(
                currency = currency,
                amountMinor = result,
                perDayMinor = result?.takeIf { it > 0 }?.let { it / days },
                balanceMinor = countedBalance,
                commitmentsMinor = setAside,
                budget = budget,
                isCapped = budget != null && cash != null && budget.remainingMinor < cash,
                isPartial = cash == null || eligible.size != known.size || cards.isNotEmpty() || rows.any { it.isTrackingGap && !it.isExcluded },
                accounts = rows,
                commitments = obligations,
                cardsNeedingStatement = cards
            )
        })
    }

    private fun sum(amounts: List<Long>): Long? {
        val positive = amounts.filter { it >= 0 }.iterator()
        val negative = amounts.filter { it < 0 }.iterator()
        var result = 0L
        while (positive.hasNext() || negative.hasNext()) {
            val next = if (negative.hasNext() && (result >= 0 || !positive.hasNext())) negative.next() else positive.next()
            result = add(result, next) ?: return null
        }
        return result
    }

    private fun add(left: Long, right: Long): Long? {
        val result = left + right
        return result.takeUnless { ((left xor result) and (right xor result)) < 0 }
    }
}
