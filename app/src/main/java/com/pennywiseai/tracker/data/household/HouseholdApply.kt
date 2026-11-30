package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity

/**
 * The apply rules (docs/household-protocol.md, "Apply rules") as pure merges:
 * each takes the stored row and a verified record and returns the row to write,
 * or null to leave the store as it is. They depend only on the two inputs, so
 * duplicate, replayed and out-of-order delivery converge to the same rows.
 * Nothing here touches personal tables.
 */
object HouseholdApply {

    /** Owner-only: a uid never changes author; a higher revision wins, equal or lower is a no-op. */
    fun entry(existing: HouseholdEntryEntity?, r: EntryRecord, householdId: String): HouseholdEntryEntity? {
        if (existing != null && (existing.authorMemberUid != r.author || existing.revision >= r.revision)) return null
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
        if (existing != null && !wins(r.lamport, r.editedBy, existing.lamport, existing.editedByMemberUid)) return null
        return HouseholdCategoryEntity(r.uid, householdId, r.name, r.lamport, r.editedBy, r.tombstone, unb64(r.sig))
    }

    /**
     * Household name and time zone: highest (lamport, edited_by) wins, whatever the
     * arrival order. The time zone is set at creation and every later record repeats it.
     */
    fun household(existing: HouseholdEntity, r: HouseholdNameRecord): HouseholdEntity? {
        val editor = existing.nameEditedBy
        if (editor != null && !wins(r.lamport, r.editedBy, existing.nameLamport, editor)) return null
        return existing.copy(name = r.name, timeZone = r.timeZone, nameLamport = r.lamport, nameEditedBy = r.editedBy, nameSignature = unb64(r.sig))
    }

    /** Owner-only display name: a higher revision wins; the first is 1. */
    fun profile(existing: HouseholdMemberEntity, r: ProfileRecord): HouseholdMemberEntity? {
        if (existing.uid != r.memberUid || r.revision <= existing.profileRevision) return null
        return existing.copy(displayName = r.displayName, profileRevision = r.revision, profileSignature = unb64(r.sig))
    }

    private val AMOUNT = Regex("-?\\d{1,18}(\\.\\d{1,8})?")
    private val CURRENCY = Regex("[A-Z]{3}")

    private fun wins(lamport: Long, editor: String, oldLamport: Long, oldEditor: String) =
        lamport > oldLamport || (lamport == oldLamport && UidOrder.compare(editor, oldEditor) > 0)
}
