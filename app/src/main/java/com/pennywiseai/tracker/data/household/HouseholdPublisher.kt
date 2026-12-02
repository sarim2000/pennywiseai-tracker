package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdShareDelay
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * What my own shared entries should look like, given my transactions. A pure
 * diff, so every write path (SMS, notification, manual add, edit, rules,
 * delete) is covered by comparing the result instead of hooking each one.
 *
 * - Only EXPENSE and CREDIT from a shared account publish (the caller's query
 *   picks them); INCOME, TRANSFER and INVESTMENT never do.
 * - A new one waits for its account's delay; one held for "ask me" waits for a tap.
 * - An edit to a published entry goes out now: the delay is for holding a
 *   purchase back, and that one already left.
 * - Deleted, turned into a type that never publishes, or marked Mine: never
 *   left the phone → dropped; published → a tombstone, now.
 * - No longer shared (account turned off, Play gate) but still a real expense:
 *   unpublished → dropped; published → left as it is. Turning sharing off stops
 *   what's next, it doesn't recall what was shared.
 */
internal object HouseholdPublisher {

    /** A transaction a shared account would publish, in wire form. */
    data class Candidate(
        val transactionId: Long,
        val amount: String,
        val currency: String,
        val merchant: String,
        val occurredAt: Long,
        val delay: HouseholdShareDelay,
        /** The household category uid my local category maps to. */
        val category: String? = null
    )

    /** One of my live (not tombstoned) entries; [originGone] when its transaction was deleted or stopped being spend. */
    data class Mine(val entry: HouseholdEntryEntity, val originGone: Boolean)

    sealed interface Op {
        /** Write [entry] and (re)queue it; [notBefore] null holds it, [keepQueuedTime] keeps an existing row's time. */
        data class Queue(val entry: HouseholdEntryEntity, val notBefore: Long?, val keepQueuedTime: Boolean) : Op

        /** Never left the phone: delete the entry and its outbox row. */
        data class Drop(val uid: String) : Op

        /** Consent was removed. Retain any previously accepted copy and suppress the draft. */
        data class Withdraw(val uid: String) : Op
    }

    /** Its transaction was deleted, stopped being spend, or the owner marked it Mine ([choice] false). */
    fun originGone(deleted: Boolean?, type: TransactionType?, choice: Boolean? = null) =
        deleted != false || (type != TransactionType.EXPENSE && type != TransactionType.CREDIT) || choice == false

    /** [split] is the rule a new entry starts with (the household default); an edit keeps the entry's own. */
    fun plan(householdId: String, me: String, candidates: List<Candidate>, mine: List<Mine>, now: Long, split: String? = null): List<Op> {
        val ops = mutableListOf<Op>()
        val byOrigin = mine.filter { it.entry.originTransactionId != null }.associateBy { it.entry.originTransactionId }
        val wanted = HashSet<Long>()
        for (c in candidates) {
            wanted += c.transactionId
            val existing = byOrigin[c.transactionId]?.entry
            if (existing == null) {
                val entry = HouseholdEntryEntity(
                    uid = UUID.randomUUID().toString(),
                    householdId = householdId,
                    authorMemberUid = me,
                    revision = 0,
                    amount = BigDecimal(c.amount),
                    currency = c.currency,
                    merchant = c.merchant,
                    occurredAt = c.occurredAt,
                    householdCategoryUid = c.category,
                    splitRule = split,
                    originTransactionId = c.transactionId
                )
                ops += Op.Queue(entry, c.delay.millis?.let { now + it }, keepQueuedTime = false)
            } else if (existing.amount.toPlainString() != c.amount || existing.currency != c.currency ||
                existing.merchant != c.merchant || existing.occurredAt != c.occurredAt || existing.householdCategoryUid != c.category
            ) {
                val edited = existing.copy(
                    amount = BigDecimal(c.amount), currency = c.currency, merchant = c.merchant, occurredAt = c.occurredAt, householdCategoryUid = c.category
                )
                val published = existing.releasedRecord != null || existing.signature != null
                ops += Op.Queue(edited, if (published) now else c.delay.millis?.let { now + it }, keepQueuedTime = !published)
            }
        }
        for (m in mine) {
            if (m.entry.originTransactionId in wanted) continue
            val entry = m.entry
            val published = entry.releasedRecord != null || entry.signature != null
            when {
                !published && !entry.possiblyReleased -> ops += Op.Drop(entry.uid)
                m.originGone -> ops += Op.Queue(
                    entry.copy(
                        tombstone = true, amount = BigDecimal.ZERO, currency = "XXX", merchant = "",
                        householdCategoryUid = null, occurredAt = 0, paidByMemberUid = null, splitRule = null, jointFingerprint = null
                    ),
                    now,
                    keepQueuedTime = false
                )
                else -> ops += Op.Withdraw(entry.uid)
            }
        }
        return ops
    }

    /**
     * A merchant as it leaves the phone: any word with 4+ digits (a reference, card or account number in a
     * narration, alphanumeric or grouped), and any run of short digit groups with 4+ digits in all, masked.
     */
    fun wireMerchant(merchant: String): String = merchant
        .replace(GROUPED_DIGITS) { match ->
            if (match.value.count(Char::isDigit) >= 4) match.value.replace(DIGITS, "XXXX") else match.value
        }
        .replace(WORD) { if (it.value.count(Char::isDigit) >= 4) "XXXX" else it.value }

    private val DIGITS = Regex("\\p{Nd}+")
    private val GROUPED_DIGITS = Regex("\\p{Nd}+(?:(?:[ \\t.:\\-]+\\p{Nd}+|/\\p{Nd}{2,}))+")
    private val WORD = Regex("[\\p{L}\\p{Nd}]+")


    /**
     * An amount as the wire carries it: a plain decimal of at most 8 fraction
     * digits that re-encodes to itself, so every receiver accepts it.
     */
    fun wireAmount(amount: BigDecimal): String {
        var a = if (amount.scale() > 8) amount.setScale(8, RoundingMode.HALF_UP) else amount
        a = a.stripTrailingZeros()
        if (a.scale() < 0) a = a.setScale(0)
        return a.toPlainString()
    }
}
