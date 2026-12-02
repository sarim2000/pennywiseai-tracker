package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventKind
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import java.math.BigDecimal
import java.util.UUID

internal fun HouseholdGoalEntity.toRecord() = GoalRecord(
    uid = uid,
    name = name,
    amount = target.toPlainString(),
    currency = currency,
    deadline = deadline?.toString().orEmpty(),
    lamport = lamport,
    editedBy = editedByMemberUid,
    tombstone = tombstone,
    sig = signature?.let(::b64).orEmpty()
)

/** A shared goal and what's been put toward it, all in the goal's one currency. */
data class SharedGoal(
    val goal: HouseholdGoalEntity,
    val saved: BigDecimal,
    /** Member uid → what they put in. */
    val byMember: Map<String, BigDecimal>,
    /** Contributions that count, newest first. */
    val contributions: List<HouseholdEventEntity>,
)

/**
 * Shared goals (docs/household-protocol.md, "Shared goals") from the household tables
 * alone, so every phone shows the same saved amount. A contribution counts in the
 * goal's currency only: one made in another currency carries the converted amount
 * its phone froze, and anything else is left out rather than summed across currencies.
 */
object HouseholdGoals {
    private val CONTRIBUTION = Regex("goal:([0-9a-f-]{36}):[0-9a-f-]{36}")
    private val REVERSAL = Regex("reversal:(goal:[0-9a-f-]{36}:[0-9a-f-]{36})(?::([0-9a-f-]{36}))?")

    /** A new contribution to [goalUid]; only its author mints it. */
    fun contributionUid(goalUid: String) = "goal:$goalUid:${UUID.randomUUID()}"

    /** The goal a contribution uid is for. */
    fun goalOf(uid: String): String? = CONTRIBUTION.matchEntire(uid)?.groupValues?.get(1)

    /** Keyed by contribution and author so a different signer can't occupy the owner's reversal slot. */
    fun reversalUid(contributionUid: String, author: String) = "reversal:$contributionUid:$author"

    /** Older preview builds omitted the author suffix; their reversals still need a matching contributor. */
    fun reversed(uid: String, author: String): String? = REVERSAL.matchEntire(uid)?.let { match ->
        val signer = match.groupValues[2]
        match.groupValues[1].takeIf { signer.isEmpty() || signer == author }
    }

    /** Live goals with what's saved, soonest deadline first (none last). */
    fun of(goals: List<HouseholdGoalEntity>, events: List<HouseholdEventEntity>): List<SharedGoal> {
        val undone = events.filter { it.kind == HouseholdEventKind.REVERSAL }.mapNotNullTo(HashSet()) { event ->
            reversed(event.uid, event.authorMemberUid)?.let { it to event.authorMemberUid }
        }
        val byGoal = events.filter {
            it.kind == HouseholdEventKind.CONTRIBUTION && it.amount != null && (it.uid to it.authorMemberUid) !in undone
        }.groupBy { goalOf(it.uid) }
        return goals.filter { !it.tombstone }.map { goal ->
            val counted = byGoal[goal.uid].orEmpty().filter { it.currency == goal.currency }.sortedByDescending { it.at }
            val byMember = counted.groupBy { it.authorMemberUid }.mapValues { (_, c) -> c.fold(BigDecimal.ZERO) { sum, e -> sum + e.amount!! } }
            SharedGoal(goal, byMember.values.fold(BigDecimal.ZERO, BigDecimal::add), byMember, counted)
        }.sortedWith(compareBy(nullsLast()) { it: SharedGoal -> it.goal.deadline }.thenBy { it.goal.name.lowercase() })
    }
}
