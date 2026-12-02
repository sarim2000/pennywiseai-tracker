package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.EPOCH
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.KEY_CHANGE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.REPLACE
import java.util.UUID

/**
 * The unit of upload (docs/household-protocol.md, "Envelopes"): a records batch
 * encrypted under the epoch key, or plaintext signed log entries. Signed by its
 * author over `tag(batch)`, the header fields and `SHA-256(bytes(nonce) || bytes(payload))`.
 */
class Envelope(
    val kind: Int,
    val householdId: String,
    val epoch: Long,
    val author: String,
    val batchId: String,
    val nonce: ByteArray,
    val payload: ByteArray,
    val signature: ByteArray
) {
    fun encode(): ByteArray = canonical {
        u8(PROTOCOL_VERSION).u8(kind).str(householdId).u64(epoch).str(author).str(batchId)
        bytes(nonce).bytes(payload).bytes(signature)
    }

    companion object {
        const val RECORDS = 1
        const val LOG = 2

        // A 256 KiB plaintext bucket leaves no room for the envelope in the 256 KiB mailbox frame.
        internal const val MAX_RECORDS_JSON_BYTES = 64 * 1024 - 4

        /** Plaintext sizes a records batch is padded to; anything larger must be split. */
        private val BUCKETS = listOf(1, 4, 16, 64).map { it * 1024 }

        private fun aad(kind: Int, householdId: String, epoch: Long, author: String, batchId: String) = canonical {
            tag("batch").u8(PROTOCOL_VERSION).u8(kind).str(householdId).u64(epoch).str(author).str(batchId)
        }

        private fun signedBytes(kind: Int, householdId: String, epoch: Long, author: String, batchId: String, nonce: ByteArray, payload: ByteArray) =
            aad(kind, householdId, epoch, author, batchId) + canonical { bytes(HouseholdCrypto.sha256(canonical { bytes(nonce).bytes(payload) })) }

        private fun build(kind: Int, householdId: String, epoch: Long, author: String, keys: HouseholdDeviceKeys, batchId: String, nonce: ByteArray, payload: ByteArray) =
            Envelope(kind, householdId, epoch, author, batchId, nonce, payload, keys.sign(signedBytes(kind, householdId, epoch, author, batchId, nonce, payload)))

        /** Seals under [state]'s current epoch; refused while a rotation is due, so no one who left can read it. */
        fun sealRecords(
            state: MembershipState,
            epochKey: ByteArray,
            author: String,
            keys: HouseholdDeviceKeys,
            records: List<BatchRecord>,
            batchId: String = UUID.randomUUID().toString()
        ): Envelope {
            check(state.canSeal(author)) { "publishing is held until the next epoch" }
            return sealAt(state.householdId, state.epoch, epochKey, author, keys, records, batchId)
        }

        /** Seals under any [epoch], unchecked; tests use it to play a misbehaving client. */
        internal fun sealAt(
            householdId: String,
            epoch: Long,
            epochKey: ByteArray,
            author: String,
            keys: HouseholdDeviceKeys,
            records: List<BatchRecord>,
            batchId: String = UUID.randomUUID().toString()
        ): Envelope {
            val json = RecordsJson.encode(records)
            val size = BUCKETS.firstOrNull { it >= json.size + 4 } ?: throw IllegalArgumentException("batch too large; split it")
            val plain = canonical { bytes(json) }.copyOf(size)
            val nonce = HouseholdCrypto.randomBytes(HouseholdCrypto.NONCE_BYTES)
            val sealed = HouseholdCrypto.seal(epochKey, nonce, plain, aad(RECORDS, householdId, epoch, author, batchId))
            return build(RECORDS, householdId, epoch, author, keys, batchId, nonce, sealed)
        }

        fun log(
            householdId: String,
            epoch: Long,
            author: String,
            keys: HouseholdDeviceKeys,
            entries: List<SignedLogEntry>,
            batchId: String = UUID.randomUUID().toString()
        ): Envelope {
            val payload = canonical {
                u32(entries.size)
                entries.forEach { bytes(it.body).bytes(it.encodedSignatures()) }
            }
            return build(LOG, householdId, epoch, author, keys, batchId, ByteArray(0), payload)
        }

        fun decode(bytes: ByteArray): Envelope {
            val r = CanonicalReader(bytes)
            if (r.u8() != PROTOCOL_VERSION) reject("unknown envelope version")
            return Envelope(r.u8(), r.str(), r.u64(), r.str(), r.str(), r.bytes(), r.bytes(), r.bytes()).also { r.end() }
        }
    }

    internal fun verifiedBy(member: Member) =
        member.signedBy(signedBytes(kind, householdId, epoch, author, batchId, nonce, payload), signature)

    internal fun logEntries(): List<SignedLogEntry> {
        if (nonce.isNotEmpty()) reject("log envelope with a nonce")
        val r = CanonicalReader(payload)
        val count = r.u32()
        // Each entry takes at least two length prefixes, so a count the payload can't hold is a lie.
        if (count == 0 || count > payload.size / 8) reject("bad log entry count")
        return List(count) { SignedLogEntry.decode(r.bytes(), r.bytes()) }.also { r.end() }
    }

    internal fun openRecords(epochKey: ByteArray): List<BatchRecord> {
        val plain = HouseholdCrypto.open(epochKey, nonce, payload, aad(kind, householdId, epoch, author, batchId))
        // An unpadded batch would show the mailbox its real size.
        if (plain.size !in BUCKETS) reject("records batch not padded")
        return RecordsJson.decode(CanonicalReader(plain).bytes())
    }
}

/** What a verified envelope carries. */
sealed interface Received {
    /** Log entries newly applied on top of the old state (replays left out); store [entries] and keep [state]. */
    class Log(val state: MembershipState, val entries: List<SignedLogEntry>) : Received

    /**
     * Records whose signatures and writers check out; merge each with [HouseholdApply]. A [SnapshotPart]'s
     * records are checked too, against their own writers.
     */
    class Records(val author: String, val records: List<BatchRecord>) : Received
}

/**
 * Receiving steps 1–4 of docs/household-protocol.md for one envelope, in mailbox
 * order. Throws [HouseholdRejectedException] (drop it), [HouseholdWaitException]
 * (keep it in the inbox until the log catches up) or [HouseholdForkException]
 * (stop syncing the household).
 *
 * @param epochKey my unwrapped key for an epoch, or null when it wasn't wrapped to me.
 */
fun receiveEnvelope(bytes: ByteArray, state: MembershipState, epochKey: (Long) -> ByteArray?): Received {
    val env = Envelope.decode(bytes)
    if (env.householdId != state.householdId) reject("envelope for another household")
    return when (env.kind) {
        Envelope.LOG -> {
            val entries = env.logEntries()
            val kinds = entries.map { it.entry.kind }
            kinds.forEachIndexed { i, k ->
                if (k == REPLACE && kinds.getOrNull(i - 1) != ADD) reject("REPLACE must directly follow its ADD in the same envelope")
            }
            if ((REPLACE in kinds || KEY_CHANGE in kinds) && kinds.last() != EPOCH) {
                reject("REPLACE and KEY_CHANGE must be followed by a new epoch in the same envelope")
            }
            val after = try {
                entries.fold(state) { s, e -> s.apply(e) }
            } catch (fork: HouseholdForkException) {
                // Only an envelope a current member really signed may stop the household.
                val author = state.members[env.author]?.takeIf { !it.retired } ?: reject("fork from a non-member")
                if (!env.verifiedBy(author)) reject("bad envelope signature")
                throw fork
            }
            // The log may introduce the author (genesis) or retire it (its own LEAVE), so check against the result.
            val author = after.members[env.author] ?: reject("log envelope from a stranger")
            if (!env.verifiedBy(author)) reject("bad envelope signature")
            val applied = entries.filter { it.entry.seq > state.headSeq }
            if (applied.any { it.entry.kind == KEY_CHANGE || it.entry.kind == REPLACE } &&
                (applied.last().entry.kind != EPOCH || after.rotationDue || after.epoch <= state.epoch)
            ) {
                reject("membership change requires a newly applied epoch")
            }
            Received.Log(after, applied)
        }
        Envelope.RECORDS -> {
            val author = state.members[env.author] ?: throw HouseholdWaitException()
            if (author.retired) reject("author has left")
            // Before the signature: a key brought in by KEY_CHANGE always comes with a new epoch.
            if (env.epoch > state.epoch) throw HouseholdWaitException()
            if (!env.verifiedBy(author)) reject("bad envelope signature")
            // In mailbox order a batch after a rotation was uploaded after it, and the mailbox refuses those.
            if (env.epoch < state.epoch) reject("stale epoch")
            val key = epochKey(env.epoch) ?: reject("epoch ${env.epoch} not wrapped to me")
            val records = env.openRecords(key)
            for (rec in records) {
                when (rec) {
                    is HouseholdRecord -> {
                        if (rec.writer != env.author) reject("record written by someone other than the envelope author")
                        if (!author.signedBy(rec.signedBytes(state.householdId), unb64(rec.sig))) reject("bad record signature")
                    }
                    // Relayed exactly as signed, so the writer may be anyone the log ever named, under any key they held.
                    is SnapshotPart -> for (inner in rec.records) {
                        val writer = state.members[inner.writer] ?: reject("snapshot record by a stranger")
                        if (!writer.signedByAnyKey(inner.signedBytes(state.householdId), unb64(inner.sig))) reject("bad snapshot record signature")
                    }
                    is CatchupRequest -> Unit // covered by the envelope signature
                }
            }
            Received.Records(env.author, records)
        }
        else -> reject("unknown envelope kind")
    }
}
