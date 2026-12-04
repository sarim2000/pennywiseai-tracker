package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity

/**
 * The apply rules (docs/household-protocol.md, "Apply rules") as pure merges:
 * each takes the stored row and a verified record and returns the row to write,
 * or null to leave the store as it is. They depend only on the two inputs, so
 * duplicate, replayed and out-of-order delivery converge to the same rows. Two
 * different records at one revision or lamport tie-break on their signature bytes.
 * Nothing here touches personal tables.
 */
object HouseholdApply {

    /** Owner-only: a uid never changes author; a higher revision wins, a lower one or a replay is a no-op. */
    fun entry(existing: HouseholdEntryEntity?, r: EntryRecord, householdId: String): HouseholdEntryEntity? {
        if (existing != null && (existing.authorMemberUid != r.author || !newer(r.revision, r.sig, existing.revision, existing.signature))) return null
        if (r.revision < 1 || r.occurredAt < 0) return null
        // The stored row must re-encode to the signed bytes, so only canonical plain decimals and ISO 4217 codes.
        if (!AMOUNT.matches(r.amount) || !CURRENCY.matches(r.currency)) return null
        val amount = r.amount.toBigDecimal()
        if (amount.toPlainString() != r.amount) return null
        return HouseholdEntryEntity(
            uid = r.uid,
            householdId = householdId,
            authorMemberUid = r.author,
            revision = r.revision,
            tombstone = r.tombstone,
            amount = amount,
            currency = r.currency,
            merchant = r.merchant,
            householdCategoryUid = r.category.ifEmpty { null },
            occurredAt = r.occurredAt,
            paidByMemberUid = r.paidBy.ifEmpty { null },
            splitRule = r.splitRule.ifEmpty { null },
            jointFingerprint = r.fingerprint.ifEmpty { null },
            signature = unb64(r.sig),
            originTransactionId = existing?.originTransactionId // local-only, never overwritten
        )
    }

    /** Household-owned: highest (lamport, edited_by) wins. */
    fun category(existing: HouseholdCategoryEntity?, r: CategoryRecord, householdId: String): HouseholdCategoryEntity? {
        if (existing != null && !wins(r.lamport, r.editedBy, r.sig, existing.lamport, existing.editedByMemberUid, existing.signature)) return null
        return HouseholdCategoryEntity(r.uid, householdId, r.name, r.lamport, r.editedBy, r.tombstone, unb64(r.sig))
    }

    /** Only the creator's first signed record can establish the zone. Later records repeat it. */
    fun household(existing: HouseholdEntity, r: HouseholdNameRecord, creator: String?): HouseholdEntity? {
        if (existing.creationRecord == null) {
            if (r.editedBy != creator || r.lamport != 1L || runCatching { java.time.ZoneId.of(r.timeZone) }.isFailure) return null
            val creation = RecordsJson.encode(listOf(r)).toString(Charsets.UTF_8)
            return existing.copy(
                name = r.name, timeZone = r.timeZone, nameLamport = r.lamport, nameEditedBy = r.editedBy,
                nameSignature = unb64(r.sig), creationRecord = creation
            )
        }
        if (r.timeZone != existing.timeZone) return null
        val editor = existing.nameEditedBy
        if (editor != null && r.timeZone != existing.timeZone) return null
        if (editor != null && !wins(r.lamport, r.editedBy, r.sig, existing.nameLamport, editor, existing.nameSignature)) return null
        return existing.copy(name = r.name, nameLamport = r.lamport, nameEditedBy = r.editedBy, nameSignature = unb64(r.sig))
    }

    /** Owner-only display name: a higher revision wins; the first is 1. */
    fun profile(existing: HouseholdMemberEntity, r: ProfileRecord): HouseholdMemberEntity? {
        if (existing.uid != r.memberUid || r.revision < 1 || !newer(r.revision, r.sig, existing.profileRevision, existing.profileSignature)) return null
        return existing.copy(displayName = r.displayName, profileRevision = r.revision, profileSignature = unb64(r.sig))
    }

    private val AMOUNT = Regex("-?\\d{1,18}(\\.\\d{1,8})?")
    private val CURRENCY = Regex("[A-Z]{3}")

    private fun wins(lamport: Long, editor: String, sig: String, oldLamport: Long, oldEditor: String, oldSig: ByteArray?): Boolean {
        if (lamport != oldLamport) return lamport > oldLamport
        val byEditor = UidOrder.compare(editor, oldEditor)
        return if (byEditor != 0) byEditor > 0 else higher(sig, oldSig)
    }

    private fun newer(revision: Long, sig: String, oldRevision: Long, oldSig: ByteArray?) =
        revision > oldRevision || (revision == oldRevision && higher(sig, oldSig))

    /** Unsigned byte order; equal (the same record again) is not higher. */
    private fun higher(sig: String, oldSig: ByteArray?): Boolean {
        val x = unb64(sig)
        val y = oldSig ?: ByteArray(0)
        for (i in 0 until minOf(x.size, y.size)) {
            val c = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (c != 0) return c > 0
        }
        return x.size > y.size
    }
}
