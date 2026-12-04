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

/** The signed copy the mailbox took, never the locally edited fields. */
internal fun HouseholdEntryEntity.publishedRecord(): EntryRecord? =
    releasedRecord?.let { RecordsJson.decode(it.toByteArray(Charsets.UTF_8)).single() as EntryRecord }
        ?: toRecord().takeIf { signature != null }

internal fun HouseholdEntryEntity.publishedEntry(): HouseholdEntryEntity? =
    publishedRecord()?.let { HouseholdApply.entry(null, it, householdId)?.copy(originTransactionId = originTransactionId, manual = manual, editedAt = editedAt.takeIf { signature != null }) }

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
    private const val PART_BYTES = Envelope.MAX_RECORDS_JSON_BYTES - 1024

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
        val creation = household.creationRecord?.let { RecordsJson.decode(it.toByteArray(Charsets.UTF_8)).single() as HouseholdNameRecord }
        creation?.let(out::add)
        if (nameSig != null && nameEditor != null) {
            val current = HouseholdNameRecord(household.name, household.timeZone, household.nameLamport, nameEditor, sig = b64(nameSig), split = household.defaultSplit.orEmpty())
            if (current != creation) out += current
        }
        members.forEach { m -> m.profileSignature?.let { out += ProfileRecord(m.uid, m.displayName, m.profileRevision, b64(it)) } }
        categories.forEach { c -> c.signature?.let { out += CategoryRecord(c.uid, c.name, c.lamport, c.editedByMemberUid, c.tombstone, b64(it)) } }
        budgets.filter { it.signature != null }.forEach { out += it.toRecord() }
        bills.filter { it.signature != null }.forEach { out += it.toRecord() }
        goals.filter { it.signature != null }.forEach { out += it.toRecord() }
        events.filter { it.signature != null }.forEach { out += it.toRecord() }
        entries.filter { full || it.authorMemberUid == requester }.forEach { entry ->
            if (entry.uid !in held || entry.releasedRecord != null) entry.publishedRecord()?.let(out::add)
        }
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
            require(n <= PART_BYTES) { "household record exceeds the mailbox limit" }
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
     * Progress is `snapshot ID:total parts:next part`. Null means the part does not
     * fit the current sequence, so neither its records nor progress should be applied.
     */
    fun advance(progress: String?, part: SnapshotPart): Pair<String?, Boolean>? {
        if (part.of <= 0 || part.part !in 0 until part.of) return null
        val prefix = "${part.snapshotId}:${part.of}:"
        if (part.part > 0 && progress != "$prefix${part.part}") return null
        if (part.part == 0 && progress?.startsWith("${part.snapshotId}:") == true) return null
        val next = part.part + 1
        return if (next == part.of) null to true else "$prefix$next" to false
    }
}
