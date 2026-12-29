package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** How often a payee was paid in the month before a period ([PayeeHistory]). */
enum class PayeeRhythm {
    /** Not paid, or for a very different amount. */
    UNKNOWN,

    /** Paid once a month, about the same: rent, an EMI. */
    MONTHLY,

    /** Paid again within two weeks: a weekly shop. */
    OFTEN
}

/** One payment a total counts: who was paid, and how much of it counts. */
data class Payment(
    val payee: String,
    val amount: BigDecimal,
    val rhythm: PayeeRhythm = PayeeRhythm.UNKNOWN,
    /** [amount] by the budget line it counts toward, for a caller that takes refunds off per line. */
    val byLine: Map<String, BigDecimal> = emptyMap()
)

/** What each payee was paid in the [DAYS] days before a period. */
class PayeeHistory private constructor(private val byPayee: Map<String, List<TransactionEntity>>) {

    /** Judged by past payments of about [tx]'s size: a shop's usual orders say nothing about a laptop from it. */
    fun rhythmOf(tx: TransactionEntity): PayeeRhythm {
        val two = BigDecimal(2)
        val alike = byPayee[payeeKey(tx.merchantName)].orEmpty()
            .filter { it.currency == tx.currency && it.amount * two >= tx.amount && it.amount <= tx.amount * two }
        val gaps = (alike + tx).zipWithNext { a, b -> ChronoUnit.DAYS.between(a.dateTime.toLocalDate(), b.dateTime.toLocalDate()) }
        return when {
            gaps.any { it <= OFTEN_WITHIN_DAYS } -> PayeeRhythm.OFTEN
            alike.any { (tx.amount - it.amount).abs() * BigDecimal(4) <= it.amount } -> PayeeRhythm.MONTHLY
            else -> PayeeRhythm.UNKNOWN
        }
    }

    companion object {
        const val DAYS = 31L
        private const val OFTEN_WITHIN_DAYS = 14L

        val EMPTY = PayeeHistory(emptyMap())

        /** From [rows], which should reach [DAYS] days back from [periodStart]. */
        fun before(periodStart: LocalDate, rows: List<TransactionEntity>) = PayeeHistory(
            rows.filter {
                val day = it.dateTime.toLocalDate()
                it.transactionType != TransactionType.INCOME && day < periodStart && day >= periodStart.minusDays(DAYS)
            }.sortedBy { it.dateTime }.groupBy { payeeKey(it.merchantName) }
        )
    }
}

private fun payeeKey(name: String) = name.trim().lowercase()

/**
 * The [payments] (one currency, one period, [daysElapsed] days in) that won't repeat
 * this period, such as rent, so [projectedSpend] counts them once. The payee was paid just
 * once, and is one paid monthly; or, for a payee not seen last month, this is the only
 * other payment so far, or it's over 3× the median payment and over a week of the everyday
 * spending (the smaller 80% of payments, by count).
 */
fun oneOffs(payments: List<Payment>, daysElapsed: Int): List<Payment> {
    if (payments.isEmpty() || daysElapsed < 1) return emptyList()
    val once = payments.groupBy { payeeKey(it.payee) }.values.mapNotNull { it.singleOrNull() }
    val bills = once.filter { it.rhythm == PayeeRhythm.MONTHLY }
    val sizes = (payments - bills.toSet()).map { it.amount }.sorted()
    val median = sizes.getOrElse((sizes.size - 1) / 2) { BigDecimal.ZERO }
    val everyday = sizes.take(sizes.size * 4 / 5).fold(BigDecimal.ZERO, BigDecimal::add)
    val big = once.filter {
        it.rhythm == PayeeRhythm.UNKNOWN && (
            sizes.size == 1 ||
                (it.amount > median * BigDecimal(3) && it.amount * BigDecimal(daysElapsed) > everyday * BigDecimal(7))
            )
    }
    return bills + big
}

/** What [oneOffs] add up to. */
fun oneOffTotal(payments: List<Payment>, daysElapsed: Int): BigDecimal =
    oneOffs(payments, daysElapsed).fold(BigDecimal.ZERO) { sum, payment -> sum + payment.amount }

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
