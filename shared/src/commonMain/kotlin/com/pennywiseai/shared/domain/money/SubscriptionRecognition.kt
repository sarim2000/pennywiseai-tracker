@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.time.Instant

enum class SubscriptionCadence(
    internal val months: Int,
    internal val evidenceCount: Int,
    internal val tolerance: Int,
    internal val grace: Int
) {
    MONTHLY(1, 3, 3, 10),
    WEEKLY(0, 4, 1, 3),
    QUARTERLY(3, 3, 5, 15),
    SEMI_ANNUAL(6, 2, 7, 20),
    ANNUAL(12, 2, 10, 30);

    fun advance(date: LocalDate, day: Int, cycles: Int): LocalDate {
        if (this == WEEKLY) return date.plus(cycles * 7, DateTimeUnit.DAY)
        val month = LocalDate(date.year, date.month, 1).plus(months * cycles, DateTimeUnit.MONTH)
        val last = month.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY).day
        return month.plus(day.coerceIn(1, last) - 1, DateTimeUnit.DAY)
    }

    companion object {
        internal fun parse(value: String?): SubscriptionCadence? = when (value?.trim()?.uppercase()?.replace('-', '_')?.replace(' ', '_')) {
            "WEEKLY" -> WEEKLY
            "MONTHLY" -> MONTHLY
            "QUARTERLY" -> QUARTERLY
            "SEMI_ANNUAL", "SEMIANNUAL" -> SEMI_ANNUAL
            "ANNUAL", "YEARLY" -> ANNUAL
            else -> null
        }
    }
}

/** A valid posted charge projected from the local ledger. */
data class SubscriptionCharge(
    val id: Long,
    val merchantName: String,
    val amountMinor: Long,
    val currency: String,
    val category: String,
    val bankName: String?,
    val accountLast4: String?,
    val occurredAtEpochMillis: Long
)

data class SubscriptionSuggestion(
    val key: String,
    val cadence: String,
    val anchorDay: Int,
    val nextDueEpochMillis: Long,
    val charges: List<SubscriptionCharge>
) {
    val latest: SubscriptionCharge get() = charges.last()
    val minimumMinor: Long get() = charges.minOf { it.amountMinor }
    val maximumMinor: Long get() = charges.maxOf { it.amountMinor }
}

internal object SubscriptionRecognition {
    const val LOOKBACK_DAYS = 800

    private val everyday = setOf(
        "Food & Dining", "Groceries", "Transportation", "Shopping", "Travel",
        "Personal Care", "Bank Charges", "Credit Card Payment", "Tax"
    )
    private val variable = setOf("Bills & Utilities", "Mobile")

    fun lookbackStart(now: Long, zone: TimeZone): Long =
        day(now, zone).minus(LOOKBACK_DAYS, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds()

    fun day(atMillis: Long, zone: TimeZone): LocalDate =
        Instant.fromEpochMilliseconds(atMillis).toLocalDateTime(zone).date

    /** Keep the stored first date, then roll forward from its calendar anchor. */
    fun scheduledDates(
        start: LocalDate, cadence: SubscriptionCadence?, anchor: Int?, today: LocalDate
    ): Sequence<LocalDate> {
        if (cadence == null) return sequenceOf(start).filter { it >= today }
        val elapsed = if (cadence == SubscriptionCadence.WEEKLY) {
            ((today.toEpochDays() - start.toEpochDays()) / 7).toInt()
        } else {
            ((today.year - start.year) * 12 + today.month.ordinal - start.month.ordinal) / cadence.months
        }
        return generateSequence(elapsed.coerceAtLeast(0)) { it + 1 }
            .map { if (it == 0) start else cadence.advance(start, anchor ?: start.day, it) }
            .dropWhile { it < today }
    }

    fun expectedIncomeDate(due: Long?, billingCadence: String?, anchor: Int?, today: LocalDate, zone: TimeZone): LocalDate? {
        val start = due?.let { day(it, zone) }?.takeIf { it.year in 1..9999 } ?: return null
        return scheduledDates(start, SubscriptionCadence.parse(billingCadence), anchor, today).firstOrNull()
    }

    private fun date(charge: SubscriptionCharge, zone: TimeZone): LocalDate = day(charge.occurredAtEpochMillis, zone)
    private fun key(merchant: String, currency: String): String =
        "${currency.uppercase()}|${merchant.lowercase().filter { it.isLetterOrDigit() }}"

    fun matchesSource(subscription: SharedSubscriptionEntity, charge: SubscriptionCharge): Boolean {
        fun meets(required: String?, actual: String?) =
            required.isNullOrBlank() || required.trim().equals(actual?.trim(), ignoreCase = true)
        return subscription.isExpense && charge.amountMinor > 0 &&
            key(charge.merchantName, charge.currency) == key(subscription.merchantName, subscription.currency) &&
            charge.merchantName.any { it.isLetterOrDigit() } &&
            meets(subscription.bankName, charge.bankName) && meets(subscription.accountLast4, charge.accountLast4)
    }

    fun duePayment(subscription: SharedSubscriptionEntity, charge: SubscriptionCharge, zone: TimeZone): Boolean {
        val due = subscription.nextPaymentEpochMillis ?: return false
        val cadence = SubscriptionCadence.parse(subscription.billingCadence) ?: return false
        if (!MoneyTotals.isActiveSubscription(subscription.state) || subscription.amountMinor <= 0 || !matchesSource(subscription, charge)) return false
        if (subscription.lastPaidAtEpochMillis?.let { charge.occurredAtEpochMillis <= it } == true) return false
        val window = if (cadence == SubscriptionCadence.WEEKLY) 1 else 5
        return abs(day(due, zone).toEpochDays() - date(charge, zone).toEpochDays()) <= window
    }

    /** Exact amounts can advance automatically; every different price needs an explicit action. */
    fun plausiblePriceChange(expected: Long, observed: Long): Boolean =
        expected > 0 && observed > 0 && expected != observed &&
            observed >= expected / 2 + expected % 2 &&
            (observed <= expected || observed - expected <= expected)

    /**
     * Multiple matching purchases in the same due window need manual selection.
     * A second configured bill that could own the same charge also blocks auto-matching.
     */
    fun reviewablePayment(
        bill: SharedSubscriptionEntity,
        all: List<SharedSubscriptionEntity>,
        charges: List<SubscriptionCharge>,
        zone: TimeZone
    ): SubscriptionCharge? {
        val eligible = charges.filter { SubscriptionRecognition.duePayment(bill, it, zone) }
        val exact = eligible.filter { it.amountMinor == bill.amountMinor }
        val selected = if (exact.isNotEmpty()) {
            exact.singleOrNull()
        } else {
            eligible.singleOrNull { SubscriptionRecognition.plausiblePriceChange(bill.amountMinor, it.amountMinor) }
        } ?: return null
        val competing = all.any { other ->
            if (other.id == bill.id) return@any false
            val alreadyCovered = other.lastPaidAtEpochMillis?.let { selected.occurredAtEpochMillis <= it } == true &&
                SubscriptionRecognition.matchesSource(other, selected)
            alreadyCovered || SubscriptionRecognition.duePayment(
                if (other.billingCadence == null) other.copy(billingCadence = "MONTHLY") else other,
                selected, zone
            )
        }
        return selected.takeUnless { competing }
    }

    fun nextDue(subscription: SharedSubscriptionEntity, zone: TimeZone): Long? {
        return nextDue(subscription.nextPaymentEpochMillis, subscription.billingCadence, subscription.billingAnchorDay, zone)
    }

    fun nextDue(due: Long?, billingCadence: String?, anchorDay: Int?, zone: TimeZone): Long? {
        if (due == null) return null
        val cadence = SubscriptionCadence.parse(billingCadence) ?: return null
        val current = day(due, zone)
        return cadence.advance(current, anchorDay ?: current.day, 1).atStartOfDayIn(zone).toEpochMilliseconds()
    }

    /** A recently paid cycle cannot be paid twice by reopening its already advanced schedule. */
    fun canMarkManuallyPaid(
        next: Long?, lastPaid: Long?, billingCadence: String?, now: Long, zone: TimeZone
    ): Boolean {
        if (next == null || lastPaid == null) return true
        val cycle = SubscriptionCadence.parse(billingCadence) ?: return true
        val today = day(now, zone)
        val payment = day(lastPaid, zone)
        val scheduled = day(next, zone)
        val nextCycle = cycle.advance(payment, payment.day, 1)
        return today >= nextCycle ||
            (today >= scheduled.minus(3, DateTimeUnit.DAY) && today >= payment.plus(3, DateTimeUnit.DAY))
    }

    fun suggestions(
        charges: List<SubscriptionCharge>,
        subscriptions: List<SharedSubscriptionEntity>,
        zone: TimeZone,
        today: LocalDate
    ): List<SubscriptionSuggestion> {
        val covered = subscriptions.filter { it.isExpense }.mapTo(mutableSetOf()) { key(it.merchantName, it.currency) }
        return charges.filter { it.amountMinor > 0 && it.merchantName.any(Char::isLetterOrDigit) && date(it, zone) <= today }
            .groupBy { key(it.merchantName, it.currency) }.asSequence()
            .filter { (id, _) -> id !in covered }
            .mapNotNull { (id, history) ->
                val newest = history.sortedByDescending { it.occurredAtEpochMillis }
                val category = newest.first().category
                if (category in everyday) return@mapNotNull null
                val recentAmounts = newest.take(3).filterIndexed { index, source ->
                    newest.take(index).none { closeAmount(it.amountMinor, source.amountMinor, 20) }
                }
                for (anchor in recentAmounts) {
                    val comparable = newest.dropWhile { it.id != anchor.id }
                        .filter { sameFundingSource(anchor, it) && closeAmount(it.amountMinor, anchor.amountMinor, 20) }
                        .distinctBy { date(it, zone) }
                    detect(id, comparable, zone, today, allowVariable = false)?.let { return@mapNotNull it }
                }
                val latest = newest.first()
                if (category in variable) {
                    val unique = newest.filter { sameFundingSource(latest, it) }.distinctBy { date(it, zone) }
                    detect(id, unique, zone, today, allowVariable = true)
                } else {
                    null
                }
            }.sortedBy { it.nextDueEpochMillis }.toList()
    }

    private fun sameFundingSource(anchor: SubscriptionCharge, other: SubscriptionCharge): Boolean =
        anchor.bankName.orEmpty().trim().equals(other.bankName.orEmpty().trim(), ignoreCase = true) &&
            anchor.accountLast4.orEmpty().trim().equals(other.accountLast4.orEmpty().trim(), ignoreCase = true)

    private fun closeAmount(a: Long, b: Long, denominator: Long): Boolean =
        abs(a - b) <= maxOf(a, b) / denominator

    private fun detect(
        key: String,
        newest: List<SubscriptionCharge>,
        zone: TimeZone,
        today: LocalDate,
        allowVariable: Boolean
    ): SubscriptionSuggestion? {
        val latest = newest.firstOrNull() ?: return null
        val firstDate = date(latest, zone)
        for (cadence in SubscriptionCadence.entries) {
            if (allowVariable && cadence != SubscriptionCadence.MONTHLY) continue
            if (today > cadence.advance(firstDate, firstDate.day, 1).plus(cadence.grace, DateTimeUnit.DAY)) continue
            val evidence = mutableListOf(latest)
            var frequent = false
            for (charge in newest.drop(1).take(11)) {
                val candidate = date(charge, zone)
                val previous = date(evidence.last(), zone)
                val fromPrevious = cadence.advance(previous, previous.day, -1)
                val fromLatest = cadence.advance(firstDate, firstDate.day, -evidence.size)
                val periodDays = previous.toEpochDays() - fromPrevious.toEpochDays()
                when {
                    abs(candidate.toEpochDays() - fromPrevious.toEpochDays()) <= cadence.tolerance ||
                        abs(candidate.toEpochDays() - fromLatest.toEpochDays()) <= cadence.tolerance -> evidence += charge
                    previous.toEpochDays() - candidate.toEpochDays() < periodDays / 2 -> {
                        frequent = true
                        break
                    }
                    else -> break
                }
            }
            if (frequent || evidence.size < cadence.evidenceCount) continue
            if (allowVariable) {
                val amounts = evidence.map { it.amountMinor }.sorted()
                val median = amounts[amounts.size / 2]
                if (amounts.any { abs(it - median) > median / 4 }) continue
            }
            val anchor = evidence.maxOf { date(it, zone).day }
            val due = maxOf(today, cadence.advance(firstDate, anchor, 1)).atStartOfDayIn(zone).toEpochMilliseconds()
            return SubscriptionSuggestion(key, cadence.name, anchor, due, evidence.reversed())
        }
        return null
    }
}
