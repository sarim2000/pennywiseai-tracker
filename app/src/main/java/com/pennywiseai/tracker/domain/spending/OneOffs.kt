package com.pennywiseai.tracker.domain.spending

import java.math.BigDecimal
import java.math.RoundingMode

/** One payment a total counts: who was paid, and how much of it counts. */
data class Payment(val payee: String, val amount: BigDecimal)

/**
 * How much of [payments] (one currency, one period, [daysElapsed] days in) went on
 * once-only big payments, such as rent: they won't repeat this period, so
 * [projectedSpend] counts them once. A payment is one when its payee was paid just
 * once and it's the only payment so far, or it's over 3× the median payment and over
 * a week of the everyday spending (the smaller 80% of payments, by count).
 */
fun oneOffTotal(payments: List<Payment>, daysElapsed: Int): BigDecimal {
    val sizes = payments.map { it.amount }.sorted()
    if (sizes.isEmpty() || daysElapsed < 1) return BigDecimal.ZERO
    val median = sizes[(sizes.size - 1) / 2]
    val everyday = sizes.take(sizes.size * 4 / 5).fold(BigDecimal.ZERO, BigDecimal::add)
    return payments.groupBy { it.payee.trim().lowercase() }.values.mapNotNull { it.singleOrNull()?.amount }
        .filter { amount ->
            sizes.size == 1 || (amount > median * BigDecimal(3) && amount * BigDecimal(daysElapsed) > everyday * BigDecimal(7))
        }
        .fold(BigDecimal.ZERO, BigDecimal::add)
}

/**
 * What a period should end at: [oneOff] ([oneOffTotal]) counted once, the rest of
 * [spent] carried on at its daily pace. [daysElapsed] counts today. Whole units.
 */
// ponytail: known bills still to be paid aren't added; add them if forecasts read low before a due date.
fun projectedSpend(spent: BigDecimal, oneOff: BigDecimal, daysElapsed: Int, totalDays: Int): BigDecimal {
    // Refunds can take spent below the payments it holds.
    val once = oneOff.max(BigDecimal.ZERO).min(spent.max(BigDecimal.ZERO))
    return ((spent - once) * BigDecimal(totalDays)).divide(BigDecimal(daysElapsed), 10, RoundingMode.HALF_UP)
        .add(once).setScale(0, RoundingMode.HALF_UP)
}
