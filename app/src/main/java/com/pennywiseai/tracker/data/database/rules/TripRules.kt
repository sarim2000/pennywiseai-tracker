package com.pennywiseai.tracker.data.database.rules

import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.compareTo
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TripExclusionEntity

enum class TripStatus { SCHEDULED, RUNNING, ENDED }

val TransactionGroupEntity.isTrip: Boolean get() = tripStart != null

/** Null for an ordinary group. An end of null means "until I stop it". */
fun TransactionGroupEntity.tripStatus(now: LocalDateTime): TripStatus? {
    val start = tripStart ?: return null
    val end = tripEnd
    return when {
        now < start -> TripStatus.SCHEDULED
        end != null && now > end -> TripStatus.ENDED
        else -> TripStatus.RUNNING
    }
}

/** Windows are inclusive at both ends; an open end reaches forward forever. */
fun TransactionGroupEntity.overlaps(other: TransactionGroupEntity): Boolean {
    val aStart = tripStart ?: return false
    val bStart = other.tripStart ?: return false
    val aEnd = tripEnd
    val bEnd = other.tripEnd
    val aEndsBeforeB = aEnd != null && aEnd < bStart
    val bEndsBeforeA = bEnd != null && bEnd < aStart
    return !aEndsBeforeB && !bEndsBeforeA
}

/** Saving a trip whose window overlaps [other]'s, named so the message can say which. */
class TripOverlapException(val other: String) : Exception("Trip overlaps $other")

/** What removing [tx] from [group] must remember: its hash, for a trip, when it has one (a manual row has none). */
fun tripExclusionFor(tx: TransactionEntity, group: TransactionGroupEntity?): TripExclusionEntity? =
    if (group != null && group.isTrip && tx.transactionHash.isNotBlank()) TripExclusionEntity(group.id, tx.transactionHash) else null

/** The outcome of saving a trip window: the trip to write, or the trip that blocks it. */
class TripSave(val trip: TransactionGroupEntity, val blocker: TransactionGroupEntity?)

/**
 * Plain rule: the window as picked; if it overlaps and starts today, retry once starting now (a
 * trip stopped earlier today, started again, any number of times a day). A past or future start
 * is never shifted. A refusal names the trip blocking the final check, a running or scheduled one
 * before an ended one.
 */
fun resolveTripSave(candidate: TransactionGroupEntity, others: List<TransactionGroupEntity>, now: LocalDateTime): TripSave {
    val start = candidate.tripStart ?: return TripSave(candidate, null)
    fun blockers(c: TransactionGroupEntity) = others.filter { it.id != c.id && c.overlaps(it) }
    val first = blockers(candidate)
    if (first.isEmpty()) return TripSave(candidate, null)
    val end = candidate.tripEnd
    if (start.toLocalDate() == now.toLocalDate() && start < now && (end == null || now <= end)) {
        val retry = candidate.copy(tripStart = now)
        val second = blockers(retry)
        if (second.isEmpty()) return TripSave(retry, null)
        return TripSave(retry, second.firstOrNull { it.tripStatus(now) != TripStatus.ENDED } ?: second.first())
    }
    return TripSave(candidate, first.firstOrNull { it.tripStatus(now) != TripStatus.ENDED } ?: first.first())
}
