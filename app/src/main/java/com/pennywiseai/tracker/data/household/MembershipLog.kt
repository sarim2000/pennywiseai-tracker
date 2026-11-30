package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.ADD
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.CREATE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.EPOCH
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.KEY_CHANGE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.LEAVE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.REMOVE
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind.REPLACE

/** One membership log entry body: the bytes that are hashed and signed. */
class LogEntry(
    val householdId: String,
    val seq: Long,
    val prevHash: ByteArray,
    val kind: HouseholdMembershipKind,
    /** Empty for `EPOCH`, which has no subject. */
    val subject: String,
    val subjectSign: ByteArray = ByteArray(0),
    val subjectAgree: ByteArray = ByteArray(0),
    val epoch: Long,
    val createdAt: Long,
    /** `EPOCH` only: recipient uid → wrapped epoch key. */
    val wraps: Map<String, ByteArray> = emptyMap(),
    /** `EPOCH` only: SHA-256 of the epoch key, so every recipient can tell it got the same key. */
    val keyHash: ByteArray = ByteArray(0)
) {
    val body: ByteArray by lazy {
        canonical {
            tag("log").str(householdId).u64(seq).bytes(prevHash).str(kind.name)
            str(subject).bytes(subjectSign).bytes(subjectAgree).u64(epoch).u64(createdAt)
            bytes(if (kind == EPOCH) encodeWraps() else ByteArray(0))
        }
    }

    private fun encodeWraps() = canonical {
        bytes(keyHash).u32(wraps.size)
        wraps.toSortedMap(UidOrder).forEach { (uid, wrapped) -> str(uid).bytes(wrapped) }
    }

    /** A signature over [body]: `key 0` with the signer's pinned key, `key 1` with this entry's [subjectSign]. */
    fun sign(signer: String, key: Int, keys: HouseholdDeviceKeys) = LogSignature(signer, key, keys.sign(body))

    companion object {
        fun parse(body: ByteArray): LogEntry {
            val r = CanonicalReader(body)
            r.tag("log")
            val householdId = r.str()
            val seq = r.u64()
            val prevHash = r.bytes()
            val kindName = r.str()
            val kind = HouseholdMembershipKind.entries.firstOrNull { it.name == kindName } ?: reject("unknown log kind")
            val subject = r.str()
            val subjectSign = r.bytes()
            val subjectAgree = r.bytes()
            val epoch = r.u64()
            val createdAt = r.u64()
            val wrapBytes = r.bytes()
            r.end()
            val wraps = LinkedHashMap<String, ByteArray>()
            var keyHash = ByteArray(0)
            if (kind == EPOCH) {
                val w = CanonicalReader(wrapBytes)
                keyHash = w.bytes()
                repeat(w.u32()) {
                    val uid = w.str()
                    if (wraps.put(uid, w.bytes()) != null) reject("duplicate wrap")
                }
                w.end()
                if (wraps.keys.toList() != wraps.keys.sortedWith(UidOrder)) reject("wraps not sorted")
            } else if (wrapBytes.isNotEmpty()) {
                reject("wraps on a non-epoch entry")
            }
            return LogEntry(householdId, seq, prevHash, kind, subject, subjectSign, subjectAgree, epoch, createdAt, wraps, keyHash)
                .also { if (!it.body.contentEquals(body)) reject("non-canonical log entry") }
        }
    }
}

class LogSignature(val signer: String, val key: Int, val der: ByteArray)

/** A log entry as stored and sent: its body and its signature list. */
class SignedLogEntry(val body: ByteArray, val signatures: List<LogSignature>) {
    val entry: LogEntry by lazy { LogEntry.parse(body) }
    val hash: ByteArray by lazy { HouseholdCrypto.sha256(body) }

    fun encodedSignatures(): ByteArray = canonical {
        val sorted = signatures.sortedWith(compareBy<LogSignature, String>(UidOrder) { it.signer }.thenBy { it.key })
        u32(sorted.size)
        sorted.forEach { str(it.signer).u8(it.key).bytes(it.der) }
    }

    companion object {
        fun of(entry: LogEntry, vararg signatures: LogSignature) = SignedLogEntry(entry.body, signatures.toList())

        fun decode(body: ByteArray, signatures: ByteArray): SignedLogEntry {
            val r = CanonicalReader(signatures)
            val count = r.u32()
            if (count > 16) reject("too many signatures")
            val list = List(count) { LogSignature(r.str(), r.u8(), r.bytes()) }
            r.end()
            // Strictly sorted by (signer, key), so the stored list is the bytes received.
            list.zipWithNext().forEach { (x, y) ->
                val c = UidOrder.compare(x.signer, y.signer)
                if (c > 0 || (c == 0 && x.key >= y.key)) reject("signatures not sorted")
            }
            return SignedLogEntry(body, list)
        }
    }
}

/** A device in the household as the log describes it. */
class Member(
    val uid: String,
    val signingKey: ByteArray,
    val agreementKey: ByteArray,
    /**
     * Signing keys rotated away by `KEY_CHANGE`. Never valid for a live envelope, record or fork; kept
     * for records a catch-up snapshot relays as they were signed.
     */
    val pastSigningKeys: List<ByteArray> = emptyList(),
    /** Set by `LEAVE` or `REPLACE`: no longer a member, keys unpinned. */
    val retired: Boolean = false
) {
    /** Verifies with the current signing key only, so a key rotated away can't sign anything new. */
    fun signedBy(data: ByteArray, signature: ByteArray) = HouseholdCrypto.verify(signingKey, data, signature)

    /** For records a catch-up relays as they were signed: also keys rotated away by `KEY_CHANGE`. */
    fun signedByAnyKey(data: ByteArray, signature: ByteArray) =
        signedBy(data, signature) || pastSigningKeys.any { HouseholdCrypto.verify(it, data, signature) }
}

/**
 * Who is in the household, their pinned keys and the epoch keys, folded from the
 * signed log in `seq` order. It is rebuilt from `household_membership_log` by
 * [apply]ing every stored entry; nothing here is last-writer-wins.
 */
class MembershipState private constructor(
    val householdId: String,
    /** Every device the log ever named, retired ones included. */
    val members: Map<String, Member>,
    /** Hash of each applied entry, by seq. */
    private val hashes: List<ByteArray>,
    val epoch: Long,
    /** epoch → the `EPOCH` entry that carries its wraps and key hash. */
    private val epochs: Map<Long, LogEntry>,
    private val last: Pair<HouseholdMembershipKind, String?>?,
    /** A member left, was replaced or changed keys in this epoch: nothing new is sealed until the next `EPOCH`. */
    val rotationDue: Boolean,
    /** The state before the head entry, so a conflicting entry is judged by the rules at its own seq. */
    private val previous: MembershipState?
) {
    constructor(householdId: String) : this(householdId, emptyMap(), emptyList(), 0, emptyMap(), null, false, null)

    val headSeq: Long get() = hashes.size - 1L
    val headHash: ByteArray get() = hashes.lastOrNull() ?: ByteArray(0)
    val active: List<Member> get() = members.values.filter { !it.retired }

    fun isActive(uid: String) = members[uid]?.retired == false

    fun hasEpoch(epoch: Long) = epoch in epochs

    /** Whether [uid] may seal records now: a member, under an epoch no one who left still holds. */
    fun canSeal(uid: String) = epoch > 0 && !rotationDue && isActive(uid)

    /**
     * My epoch key for [epoch], or null when it wasn't wrapped to me. A wrap that doesn't open, or opens to
     * a key other than the one the entry committed to, means a member handed out different keys: a fork.
     */
    fun epochKey(epoch: Long, myUid: String, keys: HouseholdDeviceKeys): ByteArray? {
        val entry = epochs[epoch] ?: return null
        val wrapped = entry.wraps[myUid] ?: return null
        val key = try {
            HouseholdCrypto.unwrapEpochKey(wrapped, householdId, epoch, myUid, keys)
        } catch (e: HouseholdRejectedException) {
            throw HouseholdForkException()
        }
        if (!HouseholdCrypto.sha256(key).contentEquals(entry.keyHash)) throw HouseholdForkException()
        return key
    }

    private fun before(seq: Long): MembershipState {
        var s = this
        while (s.headSeq >= seq) s = s.previous!!
        return s
    }

    /** The next entry's frame: seq, prev hash and epoch filled in. */
    fun next(
        kind: HouseholdMembershipKind,
        subject: String,
        createdAt: Long,
        subjectSign: ByteArray = ByteArray(0),
        subjectAgree: ByteArray = ByteArray(0),
        wraps: Map<String, ByteArray> = emptyMap(),
        keyHash: ByteArray = ByteArray(0)
    ) = LogEntry(householdId, headSeq + 1, headHash, kind, subject, subjectSign, subjectAgree, if (kind == EPOCH) epoch + 1 else epoch, createdAt, wraps, keyHash)

    /** A new random epoch key wrapped to every current member, and the `EPOCH` entry carrying it. */
    fun nextEpoch(createdAt: Long): Pair<LogEntry, ByteArray> {
        val key = HouseholdCrypto.randomBytes(HouseholdCrypto.KEY_BYTES)
        val wrapped = active.associate { it.uid to HouseholdCrypto.wrapEpochKey(key, householdId, epoch + 1, it.uid, it.agreementKey) }
        return next(EPOCH, "", createdAt, wraps = wrapped, keyHash = HouseholdCrypto.sha256(key)) to key
    }

    /**
     * Verifies [signed] against the log so far and returns the state after it.
     * Throws [HouseholdRejectedException] for an entry that breaks a rule,
     * [HouseholdForkException] for a different entry at an applied seq that was valid there and is signed
     * by a member still holding that signing key, and
     * [HouseholdWaitException] for one past the head.
     */
    fun apply(signed: SignedLogEntry): MembershipState {
        val e = signed.entry
        if (e.householdId != householdId) reject("log entry for another household")
        if (e.seq <= headSeq) {
            if (hashes[e.seq.toInt()].contentEquals(signed.hash)) return this
            // A fork only if it was valid where it sits and a current member signed it with their current key.
            // Junk, or a key retired by LEAVE, REPLACE or KEY_CHANGE (a lost phone), must not stop syncing.
            before(e.seq).apply(signed)
            val bySitting = signed.signatures.any { s ->
                isActive(s.signer) && HouseholdCrypto.verify(members.getValue(s.signer).signingKey, e.body, s.der)
            }
            if (!bySitting) reject("conflicting log entry not signed by a current member")
            throw HouseholdForkException()
        }
        if (e.seq > headSeq + 1) throw HouseholdWaitException()
        if (!e.prevHash.contentEquals(headHash)) reject("prev_hash is not the head")
        if (e.epoch != (if (e.kind == EPOCH) epoch + 1 else epoch)) reject("wrong epoch")
        if ((e.seq == 0L) != (e.kind == CREATE)) reject("CREATE must be the genesis entry")
        if ((e.seq == 1L && e.kind != ADD) || (e.seq == 2L && e.kind != EPOCH)) reject("genesis is CREATE, ADD, EPOCH")

        val hasKeys = e.kind in setOf(CREATE, ADD, KEY_CHANGE)
        if (hasKeys) {
            HouseholdCrypto.decodePoint(e.subjectSign)
            HouseholdCrypto.decodePoint(e.subjectAgree)
        } else if (e.subjectSign.isNotEmpty() || e.subjectAgree.isNotEmpty()) {
            reject("${e.kind} carries no keys")
        }

        // Every listed signature must verify; key 0 only for a current member.
        val sigs = signed.signatures
        for (s in sigs) {
            val ok = when (s.key) {
                0 -> isActive(s.signer) && HouseholdCrypto.verify(members.getValue(s.signer).signingKey, e.body, s.der)
                1 -> s.signer == e.subject && hasKeys && HouseholdCrypto.verify(e.subjectSign, e.body, s.der)
                else -> false
            }
            if (!ok) reject("bad signature by ${s.signer}")
        }
        val bySubject = sigs.filter { it.signer == e.subject }.map { it.key }.toSet()
        val otherSigner = sigs.firstOrNull { it.key == 0 && it.signer != e.subject }?.signer
        val subjectIsMember = isActive(e.subject)

        val updated = members.toMutableMap()
        var newEpochs = epochs
        when (e.kind) {
            CREATE -> {
                if (1 !in bySubject) reject("CREATE needs the creator's signature")
                updated[e.subject] = Member(e.subject, e.subjectSign, e.subjectAgree)
            }
            ADD -> {
                if (e.subject in members) reject("ADD of a uid the log already knows")
                if (1 !in bySubject || otherSigner == null) reject("ADD needs a member's and the subject's signatures")
                updated[e.subject] = Member(e.subject, e.subjectSign, e.subjectAgree)
            }
            EPOCH -> {
                if (e.subject.isNotEmpty()) reject("EPOCH has no subject")
                if (sigs.none { it.key == 0 }) reject("EPOCH needs a member's signature")
                if (e.wraps.keys != active.map { it.uid }.toSet()) reject("EPOCH must wrap to exactly the current members")
                if (e.keyHash.size != 32) reject("EPOCH needs its key hash")
                e.wraps.values.forEach {
                    if (it.size != HouseholdCrypto.WRAP_BYTES) reject("bad wrapped key")
                    HouseholdCrypto.decodePoint(it.copyOf(HouseholdCrypto.POINT_BYTES))
                }
                newEpochs = epochs + (e.epoch to e)
            }
            KEY_CHANGE -> {
                if (!subjectIsMember) reject("KEY_CHANGE of a non-member")
                if (bySubject != setOf(0, 1)) reject("KEY_CHANGE needs the old and the new key")
                val old = members.getValue(e.subject)
                updated[e.subject] = Member(e.subject, e.subjectSign, e.subjectAgree, old.pastSigningKeys + old.signingKey)
            }
            REPLACE -> {
                if (!subjectIsMember || otherSigner == null) reject("REPLACE needs another member's signature")
                if (last?.first != ADD || last.second != otherSigner) reject("REPLACE must follow its signer's ADD")
                updated[e.subject] = members.getValue(e.subject).retire()
            }
            LEAVE -> {
                if (!subjectIsMember || 0 !in bySubject) reject("LEAVE needs the member's own signature")
                updated[e.subject] = members.getValue(e.subject).retire()
            }
            REMOVE -> reject("REMOVE is reserved")
        }
        val due = when (e.kind) {
            EPOCH -> false
            LEAVE, REPLACE, KEY_CHANGE -> true
            else -> rotationDue
        }
        return MembershipState(householdId, updated, hashes + signed.hash, e.epoch, newEpochs, e.kind to otherSigner, due, this)
    }

    private fun Member.retire() = Member(uid, signingKey, agreementKey, pastSigningKeys, retired = true)
}

/**
 * The same seq arrived with a different entry (the mailbox showed phones different chains), or an epoch
 * handed this phone a key other than the one it committed to. Stop syncing.
 */
class HouseholdForkException : Exception("membership log fork")

/** Needs log entries or keys this phone doesn't have yet; keep it in the inbox. */
class HouseholdWaitException : Exception("waiting for the membership log")
