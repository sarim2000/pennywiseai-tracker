package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipLogEntity
import java.util.UUID

/** Stored rows back to the records their writers signed. Unsigned rows (never published) have none. */
internal fun HouseholdEntryEntity.toRecord() = EntryRecord(
    uid = uid,
    author = authorMemberUid,
    revision = revision,
    tombstone = tombstone,
    amount = amount.toPlainString(),
    currency = currency,
    merchant = merchant,
    category = householdCategoryUid.orEmpty(),
    occurredAt = occurredAt,
    paidBy = paidByMemberUid.orEmpty(),
    splitRule = splitRule.orEmpty(),
    fingerprint = jointFingerprint.orEmpty(),
    sig = signature?.let(::b64).orEmpty()
)

internal fun HouseholdBudgetEntity.toRecord() = BudgetRecord(
    uid = uid,
    category = categoryUid,
    currency = currency,
    amount = amount.toPlainString(),
    lamport = lamport,
    editedBy = editedByMemberUid,
    tombstone = tombstone,
    sig = signature?.let(::b64).orEmpty()
)

/**
 * Full catch-up (docs/household-protocol.md, "Catch-up"): what an answering peer
 * sends, split into parts that fit the mailbox, and how the requester tracks
 * that one snapshot arrived whole.
 */
internal object HouseholdSnapshot {

    /** Inner JSON per part, so the padded plaintext stays at 64 KiB and its envelope fits the largest bucket. */
    private const val PART_BYTES = 60 * 1024

    /**
     * Scope comes from the log, not the request: a member there since genesis, or a
     * re-paired phone (an `ADD` directly followed by a `REPLACE`), gets everything.
     */
    fun fullScope(log: List<HouseholdMembershipLogEntity>, uid: String): Boolean =
        log.any { it.seq <= 1 && it.subjectMemberUid == uid } ||
            log.zipWithNext().any { (a, b) -> a.kind == HouseholdMembershipKind.ADD && a.subjectMemberUid == uid && b.kind == HouseholdMembershipKind.REPLACE }

    /**
     * Every released record [requester] may have, relayed exactly as signed. My own
     * entries still waiting in the outbox ([held]) are left out: they reach everyone
     * when they publish.
     */
    fun records(
        requester: String,
        full: Boolean,
        household: HouseholdEntity,
        members: List<HouseholdMemberEntity>,
        entries: List<HouseholdEntryEntity>,
        categories: List<HouseholdCategoryEntity>,
        held: Set<String>,
        budgets: List<HouseholdBudgetEntity> = emptyList(),
        bills: List<HouseholdBillEntity> = emptyList(),
        events: List<HouseholdEventEntity> = emptyList(),
        goals: List<HouseholdGoalEntity> = emptyList()
    ): List<HouseholdRecord> {
        val out = mutableListOf<HouseholdRecord>()
        val nameSig = household.nameSignature
        val nameEditor = household.nameEditedBy
        if (nameSig != null && nameEditor != null) {
            out += HouseholdNameRecord(household.name, household.timeZone, household.nameLamport, nameEditor, split = household.defaultSplit.orEmpty(), sig = b64(nameSig))
        }
        members.forEach { m -> m.profileSignature?.let { out += ProfileRecord(m.uid, m.displayName, m.profileRevision, b64(it)) } }
        categories.forEach { c -> c.signature?.let { out += CategoryRecord(c.uid, c.name, c.lamport, c.editedByMemberUid, c.tombstone, b64(it)) } }
        budgets.filter { it.signature != null }.forEach { out += it.toRecord() }
        bills.filter { it.signature != null }.forEach { out += it.toRecord() }
        goals.filter { it.signature != null }.forEach { out += it.toRecord() }
        events.filter { it.signature != null }.forEach { out += it.toRecord() }
        entries.filter { it.signature != null && it.uid !in held && (full || it.authorMemberUid == requester) }.forEach { out += it.toRecord() }
        return out
    }

    /** One snapshot under a fresh id, in parts; an empty one is still one part, so the requester can finish. */
    fun parts(requestId: String, requester: String, records: List<HouseholdRecord>): List<SnapshotPart> {
        val snapshotId = UUID.randomUUID().toString()
        val chunks = chunks(records).ifEmpty { listOf(emptyList()) }
        return chunks.mapIndexed { i, chunk -> SnapshotPart(requestId, snapshotId, requester, i, chunks.size, chunk) }
    }

    /** Records split so each batch's JSON stays under [PART_BYTES]. */
    fun <R : HouseholdRecord> chunks(records: List<R>): List<List<R>> {
        val chunks = mutableListOf<MutableList<R>>()
        var size = 0
        for (r in records) {
            val n = RecordsJson.encode(listOf(r)).size
            if (chunks.isEmpty() || size + n > PART_BYTES) {
                chunks += mutableListOf<R>()
                size = 0
            }
            chunks.last() += r
            size += n
        }
        return chunks
    }

    /**
     * The requester's progress through one snapshot, stored as `snapshot_id:next part`.
     * Parts of one snapshot arrive in order (one peer uploads them in a row); a part 0
     * starts over with that snapshot. Returns the new progress and whether it's complete.
     */
    fun advance(progress: String?, part: SnapshotPart): Pair<String?, Boolean> {
        val next = when {
            part.part == 0 -> 1
            progress == "${part.snapshotId}:${part.part}" -> part.part + 1
            else -> return progress to false
        }
        return if (next >= part.of) null to true else "${part.snapshotId}:$next" to false
    }
}
