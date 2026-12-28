package com.pennywiseai.tracker.data.trip

import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TripExclusionEntity
import com.pennywiseai.tracker.data.database.rules.overlaps
import java.time.LocalDateTime

private fun TransactionGroupEntity.contains(at: LocalDateTime): Boolean {
    val start = tripStart ?: return false
    val end = tripEnd
    return !at.isBefore(start) && (end == null || !at.isAfter(end))
}

/** The other trip whose window overlaps [candidate]'s, or null when it is free to save. */
fun findOverlappingTrip(candidate: TransactionGroupEntity, all: List<TransactionGroupEntity>): TransactionGroupEntity? =
    all.firstOrNull { it.id != candidate.id && candidate.overlaps(it) }

private val TransactionType.isTripSpending get() = this == TransactionType.EXPENSE || this == TransactionType.CREDIT

/** The running trip of [groups] that a new row of [type] dated [at] will join by itself ([withTripGroup]), or null. */
fun tripClaiming(
    groups: List<TransactionGroupEntity>,
    type: TransactionType,
    isRecurring: Boolean,
    at: LocalDateTime,
    now: LocalDateTime = LocalDateTime.now()
): TransactionGroupEntity? =
    if (type.isTripSpending && !isRecurring) groups.firstOrNull { it.contains(now) && it.contains(at) } else null

/**
 * Whether a newly saved row joins [trip]: spending only (expense or card spend),
 * inside the window, not already grouped, not a subscription/EMI (`isRecurring`
 * is set by the subscription match) or loan row, and not excluded by hash.
 */
fun joinsTrip(tx: TransactionEntity, trip: TransactionGroupEntity, excludedHashes: Set<String>): Boolean =
    tx.groupId == null &&
        tx.loanId == null &&
        !tx.isRecurring &&
        tx.transactionType.isTripSpending &&
        trip.contains(tx.dateTime) &&
        tx.transactionHash !in excludedHashes

/**
 * Puts each of [transactions] into the running trip when it qualifies. One cheap
 * read for the batch (two when something qualifies); no writes, no DataStore, so
 * it is safe inside a Room transaction. Restores never call this.
 */
suspend fun TransactionDao.withTripGroup(
    transactions: List<TransactionEntity>,
    now: LocalDateTime = LocalDateTime.now()
): List<TransactionEntity> {
    if (transactions.isEmpty()) return transactions
    val trip = getRunningTrip(now) ?: return transactions
    if (transactions.none { joinsTrip(it, trip, emptySet()) }) return transactions
    val excluded = getTripExclusions(trip.id).toSet()
    return transactions.map { if (joinsTrip(it, trip, excluded)) it.copy(groupId = trip.id) else it }
}

/**
 * A trip picked by dates covers whole days: from the start of [start] to the last instant of [end].
 * A date the user didn't change keeps its stored timestamp ([storedStart] / [storedEnd]) exactly,
 * so renaming a trip stopped at 14:30 doesn't widen it back to end of day and restart it.
 */
fun tripWindowOf(
    start: java.time.LocalDate,
    end: java.time.LocalDate?,
    storedStart: LocalDateTime? = null,
    storedEnd: LocalDateTime? = null
): Pair<LocalDateTime, LocalDateTime?> {
    val s = storedStart?.takeIf { it.toLocalDate() == start } ?: start.atStartOfDay()
    val e = end?.let { d -> storedEnd?.takeIf { it.toLocalDate() == d } ?: d.atTime(java.time.LocalTime.MAX) }
    return s to e
}

/**
 * The next instant after [now] at which a trip's status flips (its start, or just past its end),
 * across [groups]; null when nothing will change.
 */
fun nextTripBoundary(groups: List<TransactionGroupEntity>, now: LocalDateTime): LocalDateTime? =
    groups.flatMap { g -> listOfNotNull(g.tripStart, g.tripEnd?.plusNanos(1)) }
        .filter { it.isAfter(now) }
        .minOrNull()

/**
 * During a rebuild only a message whose row the rebuild deleted stays out of a trip (it was out
 * deliberately); one the app never saved joins like any new message. Rows are paired the way the
 * rebuild pairs them, by (sender, body). [rebuilt] is empty outside a rebuild.
 */
fun joinsTripOnScan(smsSender: String?, smsBody: String?, rebuilt: Set<Pair<String, String>>): Boolean =
    smsSender == null || smsBody == null || (smsSender to smsBody) !in rebuilt

/** In a MERGE restore an imported trip that overlaps one already kept becomes an ordinary group. */
fun demoteIfOverlapping(imported: TransactionGroupEntity, keptTrips: List<TransactionGroupEntity>): TransactionGroupEntity =
    if (findOverlappingTrip(imported, keptTrips) != null) imported.copy(tripStart = null, tripEnd = null) else imported

/**
 * Without Pro a trip's dates can't be set or changed: starting one, moving its start or end, or
 * re-enabling "until I stop it". Name and note edits, Stop and switching the trip off stay free.
 */
fun tripEditNeedsPro(stored: TransactionGroupEntity, enabled: Boolean, newStart: LocalDateTime?, newEnd: LocalDateTime?): Boolean =
    enabled && (stored.tripStart == null || newStart != stored.tripStart || newEnd != stored.tripEnd)
