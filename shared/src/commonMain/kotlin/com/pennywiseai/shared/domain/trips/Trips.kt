@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.trips

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.MoneyTotals
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.SpendingPeriod
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * What a trip is and what it adds up to.
 *
 * - A trip holds the rows the user put in it, and only those. A row is in one trip at most;
 *   putting it in another moves it.
 * - Dates suggest existing rows for review. Opted-in trips attach eligible new
 *   spending automatically during the date window. The last day is optional.
 * - What it cost is spending as [PeriodSpending] counts it, per currency and never added
 *   across them, with card spend included (a trip paid by card still cost that much). A refund
 *   in the trip comes off it; a row excluded from analytics, income and transfers count nothing.
 * - A transfer between the user's own accounts is not spending, so it can't join a trip.
 */
object Trips {
    const val TRANSFER = "TRANSFER"

    /** Why a trip can't be saved like this, or null when it can. */
    fun tripProblem(
        name: String,
        startEpochMillis: Long?,
        endEpochMillis: Long?,
        automaticAssignment: Boolean = false
    ): String? = when {
        name.isBlank() -> "Give the trip a name."
        startEpochMillis == null && (endEpochMillis != null || automaticAssignment) -> "Pick the first day of the trip."
        startEpochMillis != null && endEpochMillis != null && endEpochMillis < startEpochMillis ->
            "The last day can't be before the first."
        else -> null
    }

    /** Whether a row of [transactionType] can be in a trip. */
    fun canJoin(transactionType: String): Boolean = transactionType != TRANSFER

    fun dayInWindow(start: Long?, end: Long?, day: Long): Boolean =
        start != null && day >= start && (end == null || day <= end)

    fun windowsOverlap(firstStart: Long?, firstEnd: Long?, secondStart: Long?, secondEnd: Long?): Boolean =
        firstStart != null && secondStart != null &&
            (firstEnd == null || firstEnd >= secondStart) && (secondEnd == null || secondEnd >= firstStart)

    fun automaticCandidate(transactionType: String, excludedFromAnalytics: Boolean): Boolean =
        !excludedFromAnalytics && (transactionType == "EXPENSE" || transactionType == "CREDIT")

    /** UTC midnight representing the civil day in [zone], including after a change in time zone. */
    internal fun storedDay(epochMillis: Long, zone: TimeZone): Long =
        Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone).date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()

    internal fun exclusionKey(transactionId: Long, transactionHash: String?): String =
        transactionHash?.takeIf { it.isNotBlank() }?.let { "hash:$it" } ?: "row:$transactionId"

    /**
     * What the trip's rows cost, one line per currency, by currency code: amounts in different
     * currencies can't be compared, so none is put first for being "larger".
     */
    fun spent(members: List<SharedRecentTransactionItem>): List<CurrencyTotal> =
        MoneyTotals.spendTotals(members, includeCardSpend = true).sortedBy { it.currency }

    /**
     * The rows [period] could add to a trip: those in it that can join and aren't in a trip yet,
     * newest first. A row in another trip stays there; it moves only when the user moves it.
     */
    fun candidates(
        rows: List<SharedRecentTransactionItem>,
        period: SpendingPeriod,
        inATrip: Set<Long>
    ): List<SharedRecentTransactionItem> =
        rows.filter { period.contains(it.occurredAtEpochMillis) && canJoin(it.transactionType) && it.transactionId !in inATrip }
            .sortedByDescending { it.occurredAtEpochMillis }

    /** Whether a candidate starts ticked: it is something a trip costs (spending, card spend or a refund). */
    fun suggested(row: SharedRecentTransactionItem): Boolean =
        PeriodSpending.spendMinor(row, includeCardSpend = true) != null
}

/** A trip, or a change to one, [Trips] refuses, or one that is gone; nothing was written. */
class InvalidTripException(message: String) : IllegalArgumentException(message)
