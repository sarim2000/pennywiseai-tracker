package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind
import java.nio.ByteBuffer
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/*
 * In-person pairing (docs/household-protocol.md, "Pairing"). A, the inviter, shows
 * QR1; B scans it and shows QR2; A scans that. Both phones then show a 6-digit code
 * bound to both identities, and both people confirm it. The content key never
 * travels in a QR: A wraps it to B in the genesis log it uploads afterwards.
 */

/** Why a pairing step was refused; the screen says which. */
class PairingException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** Not a household pairing code, or one from the wrong step (e.g. the phone's own). */
        NOT_A_CODE,

        /** A code from another pairing attempt. */
        WRONG_INVITE,

        /** QR1 is older than 5 minutes. */
        EXPIRED,

        /** A signature in QR2 doesn't verify. */
        BAD_SIGNATURE
    }
}

/** QR1, the inviter's offer. Single use, 5 minutes. */
class PairingInvite(
    val inviteId: ByteArray,
    val householdId: String,
    val challenge: ByteArray,
    val issuedAt: Long,
    val memberUid: String,
    val signingKey: ByteArray,
    val agreementKey: ByteArray,
    val tokenHash: ByteArray
) {
    val bytes: ByteArray by lazy {
        canonical {
            tag("qr").u8(VERSION).u8(KIND_INVITE).bytes(inviteId).str(householdId).bytes(challenge).u64(issuedAt)
            str(memberUid).bytes(signingKey).bytes(agreementKey).bytes(tokenHash)
        }
    }

    companion object {
        fun decode(data: ByteArray): PairingInvite = Pairing.read(data, KIND_INVITE) {
            PairingInvite(bytes(), str(), bytes(), u64(), str(), bytes(), bytes(), bytes())
        }.also {
            if (it.inviteId.size != 16 || it.challenge.size != 32 || it.tokenHash.size != 32) reject("bad invite")
            HouseholdCrypto.decodePoint(it.signingKey)
            HouseholdCrypto.decodePoint(it.agreementKey)
        }
    }
}

/** QR2, the joiner's answer: its identity, its signature on the `ADD` that pins it, and on the mailbox roster. */
class PairingReply(
    val inviteId: ByteArray,
    val memberUid: String,
    val signingKey: ByteArray,
    val agreementKey: ByteArray,
    val tokenHash: ByteArray,
    val addSignature: ByteArray,
    val registerSignature: ByteArray
) {
    val bytes: ByteArray by lazy {
        canonical {
            tag("qr").u8(VERSION).u8(KIND_REPLY).bytes(inviteId).str(memberUid).bytes(signingKey).bytes(agreementKey)
            bytes(tokenHash).bytes(addSignature).bytes(registerSignature)
        }
    }

    companion object {
        fun decode(data: ByteArray): PairingReply = Pairing.read(data, KIND_REPLY) {
            PairingReply(bytes(), str(), bytes(), bytes(), bytes(), bytes(), bytes())
        }.also {
            if (it.tokenHash.size != 32) reject("bad reply")
            HouseholdCrypto.decodePoint(it.signingKey)
            HouseholdCrypto.decodePoint(it.agreementKey)
        }
    }
}

private const val VERSION = 1
private const val KIND_INVITE = 1
private const val KIND_REPLY = 2

/** The pure protocol steps, apart from the mailbox and the database so both phones can be tested on the JVM. */
internal object Pairing {
    const val EXPIRY_MS = 5 * 60_000L

    /** QR text is base64url without padding; whitespace from a paste is ignored. */
    fun text(bytes: ByteArray) = b64(bytes)

    fun <T> read(data: ByteArray, kind: Int, body: CanonicalReader.() -> T): T = CanonicalReader(data).run {
        tag("qr")
        if (u8() != VERSION || u8() != kind) reject("wrong pairing code")
        body().also { end() }
    }

    fun parse(text: String): ByteArray = unb64(text.filterNot(Char::isWhitespace))

    /** Both phones hold QR1 to its 5 minutes: the mailbox's challenge runs out on the same clock. */
    fun checkFresh(invite: PairingInvite, now: Long) {
        if (now - invite.issuedAt > EXPIRY_MS) throw PairingException(PairingException.Reason.EXPIRED)
    }

    /** Six digits from `SHA-256(tag(sas) || T)`, where T binds QR1 and B's identity. */
    fun code(invite: PairingInvite, uid: String, signingKey: ByteArray, agreementKey: ByteArray): String {
        val t = canonical { tag("pair").bytes(invite.bytes).str(uid).bytes(signingKey).bytes(agreementKey) }
        val h = HouseholdCrypto.sha256(canonical { tag("sas").raw(t) })
        val n = ByteBuffer.wrap(h, 0, 4).int.toLong() and 0xffffffffL
        return (n % 1_000_000).toString().padStart(6, '0')
    }

    /** Genesis entries 0 and 1, which both phones compute from QR1 and B's identity alone. */
    fun genesis(invite: PairingInvite, uid: String, signingKey: ByteArray, agreementKey: ByteArray): Pair<LogEntry, LogEntry> {
        val create = MembershipState(invite.householdId)
            .next(HouseholdMembershipKind.CREATE, invite.memberUid, invite.issuedAt, invite.signingKey, invite.agreementKey)
        // ADD's frame depends only on CREATE's body, so B can build and sign it before anyone signed CREATE.
        val add = LogEntry(
            invite.householdId, 1, HouseholdCrypto.sha256(create.body), HouseholdMembershipKind.ADD,
            uid, signingKey, agreementKey, epoch = 0, createdAt = invite.issuedAt
        )
        return create to add
    }

    /** The bytes both devices sign for the mailbox: A's and B's device ids and token hashes under the challenge. */
    fun roster(invite: PairingInvite, bSigningKey: ByteArray, bTokenHash: ByteArray): ByteArray = HouseholdMailbox.roster(
        invite.householdId,
        b64(invite.challenge),
        listOf(
            HouseholdMailbox.deviceId(invite.signingKey) to invite.tokenHash.toHex(),
            HouseholdMailbox.deviceId(bSigningKey) to bTokenHash.toHex()
        )
    )

    /** B: answers [invite] with its own identity; returns QR2 and the code to compare. */
    fun reply(invite: PairingInvite, uid: String, keys: HouseholdDeviceKeys, tokenHash: ByteArray): Pair<PairingReply, String> {
        val (_, add) = genesis(invite, uid, keys.signingPublic, keys.agreementPublic)
        val reply = PairingReply(
            invite.inviteId, uid, keys.signingPublic, keys.agreementPublic, tokenHash,
            add.sign(uid, 1, keys).der, keys.sign(roster(invite, keys.signingPublic, tokenHash))
        )
        return reply to code(invite, uid, keys.signingPublic, keys.agreementPublic)
    }

    /** A: checks QR2 against its own open [invite]; returns the code to compare. */
    fun check(invite: PairingInvite, reply: PairingReply, now: Long): String {
        checkFresh(invite, now)
        if (!reply.inviteId.contentEquals(invite.inviteId)) throw PairingException(PairingException.Reason.WRONG_INVITE)
        val (_, add) = genesis(invite, reply.memberUid, reply.signingKey, reply.agreementKey)
        val roster = roster(invite, reply.signingKey, reply.tokenHash)
        if (!HouseholdCrypto.verify(reply.signingKey, add.body, reply.addSignature) ||
            !HouseholdCrypto.verify(reply.signingKey, roster, reply.registerSignature)
        ) {
            throw PairingException(PairingException.Reason.BAD_SIGNATURE)
        }
        return code(invite, reply.memberUid, reply.signingKey, reply.agreementKey)
    }

    /** A, after both people confirmed the code: genesis `CREATE(A)`, `ADD(B)`, `EPOCH 1`. */
    fun genesisLog(invite: PairingInvite, reply: PairingReply, keys: HouseholdDeviceKeys, now: Long): List<SignedLogEntry> {
        val me = invite.memberUid
        val (create, add) = genesis(invite, reply.memberUid, reply.signingKey, reply.agreementKey)
        val e0 = SignedLogEntry.of(create, create.sign(me, 1, keys))
        val e1 = SignedLogEntry.of(add, add.sign(me, 0, keys), LogSignature(reply.memberUid, 1, reply.addSignature))
        val epoch = MembershipState(invite.householdId).apply(e0).apply(e1).nextEpoch(now).first
        return listOf(e0, e1, SignedLogEntry.of(epoch, epoch.sign(me, 0, keys)))
    }
}

/**
 * The pairing ceremony on this phone: talks to the mailbox and stores the
 * household once both people confirmed the code. Nothing is kept between steps
 * but the objects handed back, so closing the screen abandons a pairing.
 */
@Singleton
class HouseholdPairing @Inject constructor(
    private val sync: HouseholdSync,
    private val mailbox: HouseholdMailbox
) {
    private val keys get() = sync.keys

    /** A's open invite: QR1 and the token it will register. */
    class Invitation internal constructor(val invite: PairingInvite, internal val token: String) {
        val text = Pairing.text(invite.bytes)
        val expiresAt = invite.issuedAt + Pairing.EXPIRY_MS
    }

    /** A after scanning QR2: the code both people compare. */
    class Accepted internal constructor(val invitation: Invitation, internal val reply: PairingReply, val code: String) {
        /** The genesis log and its envelope, built once: a retry after a lost response must upload the same bytes, not a rival log. */
        internal var genesis: Pair<List<SignedLogEntry>, ByteArray>? = null
    }

    /** B after scanning QR1: QR2 to show and the code both people compare. */
    class Joining internal constructor(internal val invite: PairingInvite, internal val memberUid: String, internal val token: String, reply: PairingReply, val code: String) {
        val text = Pairing.text(reply.bytes)
    }

    /** A: a fresh invite. Needs the mailbox, which picks the household id and a 5-minute challenge. */
    suspend fun invite(): Invitation {
        val ch = mailbox.challenge()
        val token = HouseholdMailbox.newToken()
        val invite = PairingInvite(
            HouseholdCrypto.randomBytes(16), ch.householdId, unb64(ch.challenge), System.currentTimeMillis(),
            UUID.randomUUID().toString(), keys.signingPublic, keys.agreementPublic, tokenHash(token)
        )
        return Invitation(invite, token)
    }

    /** A: QR2 scanned or pasted. */
    fun accept(invitation: Invitation, text: String): Accepted {
        val reply = decode { PairingReply.decode(Pairing.parse(text)) }
        return Accepted(invitation, reply, Pairing.check(invitation.invite, reply, System.currentTimeMillis()))
    }

    /** B: QR1 scanned or pasted. Nothing is stored until B confirms the code. */
    fun join(text: String): Joining {
        val invite = decode { PairingInvite.decode(Pairing.parse(text)) }
        // A dead invite would leave this phone waiting for a household nobody registers.
        Pairing.checkFresh(invite, System.currentTimeMillis())
        val me = UUID.randomUUID().toString()
        val token = HouseholdMailbox.newToken()
        val (reply, code) = Pairing.reply(invite, me, keys, tokenHash(token))
        return Joining(invite, me, token, reply, code)
    }

    /**
     * A: the codes matched. Registers the household, uploads the genesis log and stores the household.
     * Safe to retry within the 5 minutes: the mailbox takes the same roster again.
     */
    suspend fun confirm(accepted: Accepted, name: String, timeZone: String, displayName: String) {
        val invite = accepted.invitation.invite
        val reply = accepted.reply
        val now = System.currentTimeMillis()
        Pairing.checkFresh(invite, now)
        val (genesis, envelope) = accepted.genesis ?: Pairing.genesisLog(invite, reply, keys, now)
            .let { it to Envelope.log(invite.householdId, 0, invite.memberUid, keys, it).encode() }
            .also { accepted.genesis = it }
        val roster = Pairing.roster(invite, reply.signingKey, reply.tokenHash)
        try {
            mailbox.create(
                invite.householdId,
                b64(invite.challenge),
                listOf(
                    HouseholdMailbox.Device(b64(HouseholdMailbox.spki(invite.signingKey)), invite.tokenHash.toHex(), b64(keys.sign(roster))),
                    HouseholdMailbox.Device(b64(HouseholdMailbox.spki(reply.signingKey)), reply.tokenHash.toHex(), b64(reply.registerSignature))
                )
            )
        } catch (e: HouseholdMailbox.MailboxException) {
            if (e.status == 401 || e.status == 410) throw PairingException(PairingException.Reason.EXPIRED)
            throw e
        }
        val token = accepted.invitation.token
        mailbox.put(invite.householdId, token, 0, envelope)
        sync.adopt(HouseholdEntity(id = invite.householdId, name = name, myMemberUid = invite.memberUid, epoch = 0, timeZone = timeZone, createdAt = now), token, genesis, displayName)
    }

    /**
     * B: the codes matched. Stores the household; the first sync waits for A to register it and fetches the log,
     * which must open with the entries 0 and 1 B computed from the code it confirmed.
     */
    suspend fun confirm(joining: Joining, displayName: String) {
        val invite = joining.invite
        Pairing.checkFresh(invite, System.currentTimeMillis())
        val (create, add) = Pairing.genesis(invite, joining.memberUid, keys.signingPublic, keys.agreementPublic)
        // Name and time zone arrive in A's first batch; until then the local zone stands in.
        val household = HouseholdEntity(
            id = invite.householdId, name = "", myMemberUid = joining.memberUid, epoch = 0,
            timeZone = java.util.TimeZone.getDefault().id, createdAt = System.currentTimeMillis()
        )
        sync.adopt(household, joining.token, emptyList(), displayName, expectedGenesis = listOf(create.body, add.body).map(HouseholdCrypto::sha256))
    }

    private fun tokenHash(token: String) = HouseholdMailbox.tokenHash(token).hexToBytes()

    private inline fun <T> decode(block: () -> T): T = try {
        block()
    } catch (e: HouseholdRejectedException) {
        throw PairingException(PairingException.Reason.NOT_A_CODE)
    }
}
