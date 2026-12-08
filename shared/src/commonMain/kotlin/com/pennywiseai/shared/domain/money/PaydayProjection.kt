package com.pennywiseai.shared.domain.money

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

data class PaydayProjectionRow(
    val currency: String,
    val balanceMinor: Long?,
    val lowestMinor: Long?,
    val lowestOn: Long?,
    val belowZeroFrom: Long?,
    val incomeName: String?,
    val incomeOn: Long?,
    val monthEnd: Long,
    val billsCount: Int,
    val isPartial: Boolean
)

internal data class PaydayBalance(val currency: String, val amountMinor: Long?)

internal data class PaydayIncome(val name: String, val currency: String, val on: LocalDate)

internal data class PaydayBill(
    val name: String,
    val currency: String,
    val amountMinor: Long,
    val on: LocalDate,
    val isStatement: Boolean = false,
    val settlementOn: LocalDate? = null,
    val cardCurrency: String? = null
)

/** Estimates the effect of scheduled outflows through month-end or strictly before the next income. */
internal object PaydayProjection {
    fun calculate(
        today: LocalDate,
        monthEnd: LocalDate,
        balances: List<PaydayBalance>,
        bills: List<PaydayBill>,
        incomes: List<PaydayIncome>,
        missingStatementCurrencies: Set<String> = emptySet()
    ): List<PaydayProjectionRow> {
        val latestIncome = today.plus(45, DateTimeUnit.DAY)
        return balances.groupBy { it.currency }.entries.sortedBy { it.key }.mapNotNull { (currency, held) ->
            val nextIncome = incomes.asSequence()
                .filter { it.currency == currency && it.on in today..latestIncome }
                .minWithOrNull(compareBy({ it.on }, { it.name }))
            val end = nextIncome?.on ?: monthEnd.plus(1, DateTimeUnit.DAY)
            val due = bills.asSequence()
                .filter { it.amountMinor > 0 && it.currency == currency && (it.isStatement || it.on >= today) }
                .filter { it.cardCurrency == null || it.cardCurrency == currency }
                .map { bill -> maxOf(today, bill.settlementOn ?: bill.on) to bill.amountMinor }
                .filter { (on, _) -> on < end }
                .sortedBy { (on, _) -> on }
                .toList()
            val missingStatement = currency in missingStatementCurrencies
            if (due.isEmpty() && nextIncome == null && !missingStatement) return@mapNotNull null

            val amounts = held.mapNotNull { it.amountMinor }
            val start = if (amounts.isEmpty()) null else sumBalances(amounts)
            var running = start
            var lowOn = today
            var below = today.takeIf { (start ?: 0L) < 0L }
            for ((on, amount) in due) {
                val prior = running ?: break
                running = addExact(prior, -amount)
                lowOn = on
                if (below == null && running != null && running < 0L) below = on
            }

            PaydayProjectionRow(
                currency = currency,
                balanceMinor = start,
                lowestMinor = running,
                lowestOn = lowOn.civilMillis().takeIf { running != null },
                belowZeroFrom = below?.civilMillis().takeIf { running != null },
                incomeName = nextIncome?.name,
                incomeOn = nextIncome?.on?.civilMillis(),
                monthEnd = monthEnd.civilMillis(),
                billsCount = due.size,
                isPartial = missingStatement || amounts.size != held.size || running == null
            )
        }
    }

    private fun sumBalances(amounts: List<Long>): Long? {
        // Opposite-signed amounts offset first, so only a truly unrepresentable balance is omitted.
        val positive = amounts.filter { it >= 0L }.iterator()
        val negative = amounts.filter { it < 0L }.iterator()
        var result = 0L
        while (positive.hasNext() || negative.hasNext()) {
            val next = if (negative.hasNext() && (result >= 0L || !positive.hasNext())) negative.next() else positive.next()
            result = addExact(result, next) ?: return null
        }
        return result
    }

    private fun addExact(total: Long, next: Long): Long? {
        val sum = total + next
        return sum.takeUnless { ((total xor sum) and (next xor sum)) < 0L }
    }
}

/** Midnight UTC represents a civil date across the Kotlin and Swift bridge. */
internal fun LocalDate.civilMillis(): Long = toEpochDays() * 86_400_000L
