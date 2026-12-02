package com.pennywiseai.shared.domain.trips

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.MoneyTotals
import com.pennywiseai.shared.domain.money.PeriodSpending
import com.pennywiseai.shared.domain.money.SpendingPeriod

/**
 * What a trip is and what it adds up to.
 *
 * - A trip holds the rows the user put in it, and only those. A row is in one trip at most;
 *   putting it in another moves it.
 * - Its dates are optional and only suggest rows ([candidates]); editing them never changes
 *   which rows are in it. Both days are included, and a trip in the past works the same.
 * - What it cost is spending as [PeriodSpending] counts it, per currency and never added
 *   across them, with card spend included (a trip paid by card still cost that much). A refund
 *   in the trip comes off it; a row excluded from analytics, income and transfers count nothing.
 * - A transfer between the user's own accounts is not spending, so it can't join a trip.
 */
object Trips {
    const val TRANSFER = "TRANSFER"

    /** Why a trip can't be saved like this, or null when it can. */
    fun tripProblem(name: String, startEpochMillis: Long?, endEpochMillis: Long?): String? = when {
        name.isBlank() -> "Give the trip a name."
        (startEpochMillis == null) != (endEpochMillis == null) -> "Pick both the first and the last day, or neither."
        startEpochMillis != null && endEpochMillis != null && endEpochMillis < startEpochMillis ->
            "The last day can't be before the first."
        else -> null
    }

    /** Whether a row of [transactionType] can be in a trip. */
    fun canJoin(transactionType: String): Boolean = transactionType != TRANSFER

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
