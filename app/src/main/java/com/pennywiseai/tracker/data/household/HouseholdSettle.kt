package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventKind
import com.pennywiseai.tracker.domain.loan.SplitRules
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumByCurrency
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/** Who owes whom, from my side. */
data class SettleUp(
    /** Per currency, what my partner owes me; negative when I owe them. Settled currencies are left out. */
    val balances: Map<String, Money>,
    /** Settlements between us that weren't taken back, newest first. */
    val settlements: List<HouseholdEventEntity>,
    /** Entries whose amount, payer or split changed after the last settlement in their currency, which they predate. */
    val changedAfterSettling: List<HouseholdEntryEntity>,
)

/**
 * Settle-up (docs/household-protocol.md, "Settle-up") from the household tables
 * alone, so both phones show the same balance. Each entry's split rule is the
 * payer's share; the other member owes the rest, rounded down to the currency's
 * minor unit so the payer keeps the remainder. Settlements move money the other
 * way. Every figure stays in its own currency: nothing is converted or blended.
 */
object HouseholdSettle {
    /** An entry paid from joint money: no one owes anything for it. */
    const val JOINT = "joint"

    const val HALF = 50

    private const val UID = "[0-9a-f-]{36}"
    private val SETTLEMENT = Regex("settle:($UID):($UID):$UID")
    private val REVERSAL = Regex("reversal:(settle:$UID:$UID:$UID)")
    private val DEFAULT = Regex("($UID):(100|[1-9]?[0-9])")
    private val HUNDRED = BigDecimal(100)

    /** A new settlement: [from] paid [to]. */
    fun settlementUid(from: String, to: String) = "settle:$from:$to:${UUID.randomUUID()}"

    /** Whether [amount] can be recorded as paid in [currency]: positive and whole in its minor unit, so both phones keep it as is. */
    fun payable(amount: BigDecimal, currency: String) = amount.signum() > 0 && amount.stripTrailingZeros().scale() <= SplitRules.fractionDigits(currency)

    /** The amount and direction are still valid for an open balance read inside the write. */
    fun matchesDebt(balance: Money?, me: String, partner: String, from: String, to: String, amount: BigDecimal): Boolean {
        val outstanding = balance?.amount ?: return false
        if (amount.signum() <= 0 || amount > outstanding.abs()) return false
        return if (outstanding.signum() > 0) from == partner && to == me else from == me && to == partner
    }

    /** Keyed by the settlement it takes back, so two phones undoing one converge on one reversal. */
    fun reversalUid(settlementUid: String) = "reversal:$settlementUid"

    /** (from, to) of a settlement uid; null when it isn't one or names one member twice. */
    fun parties(uid: String): Pair<String, String>? =
        SETTLEMENT.matchEntire(uid)?.let { it.groupValues[1] to it.groupValues[2] }?.takeIf { it.first != it.second }

    /** The settlement a reversal uid takes back. */
    fun reversed(uid: String): String? = REVERSAL.matchEntire(uid)?.groupValues?.get(1)?.takeIf { parties(it) != null }

    /** (member, percent they bear) of a household default split. */
    fun parseDefault(split: String): Pair<String, Int>? = DEFAULT.matchEntire(split)?.let { it.groupValues[1] to it.groupValues[2].toInt() }

    /** The household default as stored: [percent] borne by [member], or null for half each. */
    fun defaultSplit(member: String, percent: Int): String? = if (percent == HALF) null else "$member:$percent"

    /** [member]'s share, in percent, of what either of us pays by the household default. */
    fun shareOf(defaultSplit: String?, member: String): Int {
        val (who, percent) = defaultSplit?.let(::parseDefault) ?: return HALF
        return if (who == member) percent else 100 - percent
    }

    /** The rule a new entry paid by [payer] carries: the household default as the payer's share; null is half each. */
    fun ruleFor(defaultSplit: String?, payer: String): String? = shareOf(defaultSplit, payer).takeIf { it != HALF }?.toString()

    /** The payer's share in percent; null when no one owes (joint money, or a rule this version can't read). */
    fun payerShare(rule: String?): Int? =
        if (rule.isNullOrEmpty()) HALF else rule.toIntOrNull()?.takeIf { it in 0..100 && it.toString() == rule }

    /** [new] as it replaces [old], stamped [now] when what it puts on the balance changed after it left its author's phone. */
    fun edited(old: HouseholdEntryEntity?, new: HouseholdEntryEntity, now: Long): HouseholdEntryEntity {
        val changed = old != null && old.revision > 0 && (
            old.amount.compareTo(new.amount) != 0 || old.currency != new.currency ||
                old.paidByMemberUid != new.paidByMemberUid || old.splitRule != new.splitRule
            )
        return if (changed) new.copy(editedAt = now) else new
    }

    /**
     * The balance between [me] and [partner]. My [unsent] entries and the later of each suggested duplicate
     * don't count, as in the household month, so both phones agree.
     */
    fun of(entries: List<HouseholdEntryEntity>, events: List<HouseholdEventEntity>, me: String, partner: String, unsent: Set<String> = emptySet()): SettleUp {
        val live = entries.filter { !it.tombstone && it.uid !in unsent }
        val waiting = HouseholdOverview.waiting(live)
        val pair = setOf(me, partner)
        val undone = events.filter { it.kind == HouseholdEventKind.REVERSAL }.mapNotNullTo(HashSet()) { reversed(it.uid) }
        val settlements = events
            .filter { it.kind == HouseholdEventKind.SETTLEMENT && it.uid !in undone && it.amount != null && it.currency != null }
            .filter { s -> parties(s.uid)?.let { setOf(it.first, it.second) } == pair }
            .sortedByDescending { it.at }
        val owed = live.filter { it.uid !in waiting }.mapNotNull { e ->
            val payer = e.paidByMemberUid ?: e.authorMemberUid
            val share = payerShare(e.splitRule)
            if (share == null || payer !in pair) return@mapNotNull null
            val part = e.amount.multiply(BigDecimal(100 - share)).divide(HUNDRED, SplitRules.fractionDigits(e.currency), RoundingMode.DOWN)
            e.currency to if (payer == me) part else part.negate()
        }
        val paid = settlements.map { s -> s.currency!! to if (parties(s.uid)!!.first == partner) s.amount!!.negate() else s.amount!! }
        val last = settlements.groupBy { it.currency!! }.mapValues { (_, s) -> s.first().at }
        return SettleUp(
            balances = (owed + paid).sumByCurrency({ it.first }, { it.second }).filterValues { it.amount.signum() != 0 },
            settlements = settlements,
            changedAfterSettling = live.filter { e ->
                val at = last[e.currency]
                at != null && e.editedAt != null && e.occurredAt <= at && e.editedAt > at
            }
        )
    }
}
