package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipKind

/**
 * One member's phone for protocol tests: the membership state plus in-memory
 * stand-ins for the household_entry / household_category tables and the inbox.
 */
class SimulatedPhone(val householdId: String, val uid: String, val keys: HouseholdDeviceKeys = SoftwareKeys()) {
    var state = MembershipState(householdId)
    val entries = mutableMapOf<String, HouseholdEntryEntity>()
    val categories = mutableMapOf<String, HouseholdCategoryEntity>()
    val inbox = mutableListOf<ByteArray>()
    val rejected = mutableListOf<String>()
    private val epochKeys = mutableMapOf<Long, ByteArray>()

    fun epochKey(epoch: Long): ByteArray? =
        epochKeys[epoch] ?: state.epochKey(epoch, uid, keys)?.also { epochKeys[epoch] = it }

    /** Receives envelopes in the given order, retrying waiting ones whenever the log moves. */
    fun receive(vararg envelopes: ByteArray) {
        envelopes.forEach { receiveOne(it) }
    }

    private fun receiveOne(bytes: ByteArray) {
        try {
            when (val r = receiveEnvelope(bytes, state, ::epochKey)) {
                is Received.Log -> {
                    state = r.state
                    inbox.toList().also { inbox.clear() }.forEach { receiveOne(it) }
                }
                is Received.Records -> r.records.forEach(::merge)
            }
        } catch (e: HouseholdWaitException) {
            inbox += bytes
        } catch (e: HouseholdRejectedException) {
            rejected += e.message.orEmpty()
        }
    }

    private fun merge(r: BatchRecord) {
        when (r) {
            is SnapshotPart -> if (r.forMember == uid) r.records.forEach(::merge)
            is EntryRecord -> HouseholdApply.entry(entries[r.uid], r, householdId)?.let { entries[r.uid] = it }
            is CategoryRecord -> HouseholdApply.category(categories[r.uid], r, householdId)?.let { categories[r.uid] = it }
            else -> Unit
        }
    }

    fun publish(vararg records: BatchRecord): ByteArray =
        Envelope.sealRecords(state, epochKey(state.epoch)!!, uid, keys, records.toList()).encode()

    /** Seals under any epoch, as a misbehaving client would. */
    fun publishAt(epoch: Long, vararg records: HouseholdRecord): ByteArray =
        Envelope.sealAt(householdId, epoch, epochKey(epoch) ?: ByteArray(32), uid, keys, records.toList()).encode()

    fun publishLog(vararg entries: SignedLogEntry): ByteArray = Envelope.log(householdId, state.epoch, uid, keys, entries.toList()).encode()

    fun entry(uid: String, revision: Long, amount: String, currency: String, merchant: String, tombstone: Boolean = false) =
        EntryRecord(uid, this.uid, revision, tombstone, amount, currency, merchant, occurredAt = 1_780_000_000_000).signed(householdId, keys)

    /** Comparable view of what the phone shows, without byte-array identity. */
    fun view(): List<String> =
        entries.values.sortedBy { it.uid }.map { "${it.uid}|${it.authorMemberUid}|${it.revision}|${it.tombstone}|${it.amount.toPlainString()} ${it.currency}|${it.merchant}|${it.signature!!.toHex()}" } +
            categories.values.sortedBy { it.uid }.map { "${it.uid}|${it.name}|${it.lamport}|${it.editedByMemberUid}" }

    companion object {
        /** Genesis by [a] with [b]: CREATE(a), ADD(b), EPOCH 1, as one log envelope. */
        fun genesis(a: SimulatedPhone, b: SimulatedPhone, at: Long): ByteArray {
            var s = MembershipState(a.householdId)
            val create = s.next(HouseholdMembershipKind.CREATE, a.uid, at, a.keys.signingPublic, a.keys.agreementPublic)
            val e0 = SignedLogEntry.of(create, create.sign(a.uid, 1, a.keys)).also { s = s.apply(it) }
            val add = s.next(HouseholdMembershipKind.ADD, b.uid, at, b.keys.signingPublic, b.keys.agreementPublic)
            val e1 = SignedLogEntry.of(add, add.sign(a.uid, 0, a.keys), add.sign(b.uid, 1, b.keys)).also { s = s.apply(it) }
            val epoch = s.nextEpoch(at).first
            val e2 = SignedLogEntry.of(epoch, epoch.sign(a.uid, 0, a.keys))
            return a.publishLog(e0, e1, e2)
        }
    }
}
