package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventKind
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException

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
            // Local-only, never overwritten.
            originTransactionId = existing?.originTransactionId,
            manual = existing?.manual ?: false,
            editedAt = existing?.editedAt
        )
    }

    /** Household-owned: highest (lamport, edited_by) wins. */
    fun category(existing: HouseholdCategoryEntity?, r: CategoryRecord, householdId: String): HouseholdCategoryEntity? {
        if (r.lamport !in 1..MAX_LAMPORT) return null
        if (existing != null && !wins(r.lamport, r.editedBy, r.sig, existing.lamport, existing.editedByMemberUid, existing.signature)) return null
        return HouseholdCategoryEntity(r.uid, householdId, r.name, r.lamport, r.editedBy, r.tombstone, unb64(r.sig))
    }

    /**
     * Household-owned budget line: highest (lamport, edited_by) wins. Only the uid derived from its category
     * and currency is accepted, so one line can't be split into rival rows; the limit is a canonical,
     * non-negative plain decimal.
     */
    fun budget(existing: HouseholdBudgetEntity?, r: BudgetRecord, householdId: String): HouseholdBudgetEntity? {
        if (r.uid != HouseholdCategories.budgetUid(r.category, r.currency) || r.amount.startsWith("-") || r.lamport !in 1..MAX_LAMPORT) return null
        if (!AMOUNT.matches(r.amount) || !CURRENCY.matches(r.currency)) return null
        val amount = r.amount.toBigDecimal()
        if (amount.toPlainString() != r.amount) return null
        if (existing != null && !wins(r.lamport, r.editedBy, r.sig, existing.lamport, existing.editedByMemberUid, existing.signature)) return null
        return HouseholdBudgetEntity(r.uid, householdId, r.category, r.currency, amount, r.lamport, r.editedBy, r.tombstone, unb64(r.sig))
    }

    /**
     * Household-owned bill: highest (lamport, edited_by) wins, so a reassign or an end settles the same way
     * everywhere. Its amount is "" (varies) or a canonical non-negative plain decimal, its first due date an
     * ISO date with a four-digit year and its period 1 to 12 months.
     */
    fun bill(existing: HouseholdBillEntity?, r: BillRecord, householdId: String): HouseholdBillEntity? {
        if (r.lamport !in 1..MAX_LAMPORT || r.name.isBlank() || r.name.length > MAX_NAME || r.assignee.isBlank() || r.everyMonths !in 1..12) return null
        if (!CURRENCY.matches(r.currency)) return null
        val amount = if (r.amount.isEmpty()) null else plainAmount(r.amount)?.takeIf { it.signum() >= 0 } ?: return null
        val firstDue = isoDate(r.firstDue) ?: return null
        if (existing != null && !wins(r.lamport, r.editedBy, r.sig, existing.lamport, existing.editedByMemberUid, existing.signature)) return null
        return HouseholdBillEntity(r.uid, householdId, r.name, amount, r.currency, firstDue, r.everyMonths, r.assignee, r.lamport, r.editedBy, r.tombstone, unb64(r.sig))
    }

    /**
     * Append-only event keyed by its occurrence: of two for one occurrence a payment beats a skip, then the
     * earliest `at` wins (then the lower author uid), whatever the arrival order. Unknown kinds, keys that don't
     * fit the kind, malformed amounts, and an `at` before [MIN_AT] (a clock that never set, which would
     * otherwise win forever) are ignored. A settlement moves a positive amount, whole in its currency's minor unit, between two different members,
     * and never changes once stored; a reversal carries no amount.
     */
    fun event(existing: HouseholdEventEntity?, r: EventRecord, householdId: String): HouseholdEventEntity? {
        val kind = HouseholdEventKind.entries.find { it.name == r.kind } ?: return null
        if (r.at < MIN_AT) return null
        val amount = if (r.amount.isEmpty()) null else plainAmount(r.amount)?.takeIf { it.signum() >= 0 } ?: return null
        // An amount always has its currency, and a skip has neither.
        if ((amount == null) != r.currency.isEmpty() || (amount != null && (r.skipped || !CURRENCY.matches(r.currency)))) return null
        // Only a contribution carries an original amount: positive, in another currency than the goal's.
        val original = if (!r.converted) {
            null
        } else {
            plainAmount(r.originalAmount)?.takeIf { it.signum() > 0 && CURRENCY.matches(r.originalCurrency) && r.originalCurrency != r.currency } ?: return null
        }
        val fits = when (kind) {
            HouseholdEventKind.BILL_PAID -> OCCURRENCE.matchEntire(r.uid)?.let { isoDate(it.groupValues[1]) } != null
            HouseholdEventKind.SETTLEMENT -> HouseholdSettle.parties(r.uid) != null && amount != null && HouseholdSettle.payable(amount, r.currency)
            HouseholdEventKind.REVERSAL -> amount == null && !r.skipped &&
                (HouseholdSettle.reversed(r.uid) != null || HouseholdGoals.reversed(r.uid, r.author) != null)
            HouseholdEventKind.CONTRIBUTION -> HouseholdGoals.goalOf(r.uid) != null && amount != null && HouseholdSettle.payable(amount, r.currency)
        }
        if (!fits || (original != null && kind != HouseholdEventKind.CONTRIBUTION)) return null
        // Only its author's phone mints a settlement's or contribution's random uid, so a second record for one is a rewrite: the first stands.
        if (existing != null && (kind == HouseholdEventKind.SETTLEMENT || kind == HouseholdEventKind.CONTRIBUTION)) return null
        if (existing != null && !settles(r.skipped, r.at, r.author, r.sig, existing.skipped, existing.at, existing.authorMemberUid, existing.signature)) return null
        return HouseholdEventEntity(
            r.uid, householdId, kind, r.author, r.skipped, amount, r.currency.ifEmpty { null }, r.at, unb64(r.sig),
            originalAmount = original, originalCurrency = r.originalCurrency.ifEmpty { null }
        )
    }

    /**
     * Household-owned shared goal: highest (lamport, edited_by) wins. Its name is 1–80 characters, its target a
     * canonical positive plain decimal and its deadline "" or an ISO date. Its currency never changes, so every
     * contribution keeps counting.
     */
    fun goal(existing: HouseholdGoalEntity?, r: GoalRecord, householdId: String): HouseholdGoalEntity? {
        if (r.lamport !in 1..MAX_LAMPORT || r.name.isBlank() || r.name.length > MAX_NAME || !CURRENCY.matches(r.currency)) return null
        if (existing != null && existing.currency != r.currency) return null
        val target = plainAmount(r.amount)?.takeIf { it.signum() > 0 } ?: return null
        val deadline = if (r.deadline.isEmpty()) null else isoDate(r.deadline) ?: return null
        if (existing != null && !wins(r.lamport, r.editedBy, r.sig, existing.lamport, existing.editedByMemberUid, existing.signature)) return null
        return HouseholdGoalEntity(r.uid, householdId, r.name, target, r.currency, deadline, r.lamport, r.editedBy, r.tombstone, unb64(r.sig))
    }

    /** Only the creator's first signed record can establish the zone. Later records repeat it. */
    fun household(existing: HouseholdEntity, r: HouseholdNameRecord, creator: String?): HouseholdEntity? {
        if (r.split.isNotEmpty() && HouseholdSettle.parseDefault(r.split) == null) return null
        if (existing.creationRecord == null) {
            if (r.editedBy != creator || r.lamport != 1L || runCatching { java.time.ZoneId.of(r.timeZone) }.isFailure) return null
            val creation = RecordsJson.encode(listOf(r)).toString(Charsets.UTF_8)
            return existing.copy(
                name = r.name, timeZone = r.timeZone, nameLamport = r.lamport, nameEditedBy = r.editedBy,
                nameSignature = unb64(r.sig), creationRecord = creation, defaultSplit = r.split.ifEmpty { null }
            )
        }
        if (r.timeZone != existing.timeZone) return null
        val editor = existing.nameEditedBy
        if (r.lamport !in 1..MAX_LAMPORT) return null
        if (editor != null && !wins(r.lamport, r.editedBy, r.sig, existing.nameLamport, editor, existing.nameSignature)) return null
        return existing.copy(
            name = r.name, nameLamport = r.lamport, nameEditedBy = r.editedBy,
            nameSignature = unb64(r.sig), defaultSplit = r.split.ifEmpty { null }
        )
    }

    /** Owner-only display name: a higher revision wins; the first is 1. */
    fun profile(existing: HouseholdMemberEntity, r: ProfileRecord): HouseholdMemberEntity? {
        if (existing.uid != r.memberUid || r.revision < 1 || !newer(r.revision, r.sig, existing.profileRevision, existing.profileSignature)) return null
        return existing.copy(displayName = r.displayName, profileRevision = r.revision, profileSignature = unb64(r.sig))
    }

    private val AMOUNT = Regex("-?\\d{1,18}(\\.\\d{1,8})?")
    private val CURRENCY = Regex("[A-Z]{3}")

    /** `bill:{bill uid}:{due date}`. */
    private val OCCURRENCE = Regex("bill:[0-9a-f-]{36}:(\\d{4}-\\d{2}-\\d{2})")

    private const val MAX_NAME = 80

    /** 2026-01-01T00:00Z: no mark is older than shared bills. */
    const val MIN_AT = 1_767_225_600_000L

    /** A plain decimal that re-encodes to itself, so the stored row re-signs to the same bytes. */
    private fun plainAmount(s: String): BigDecimal? = if (AMOUNT.matches(s)) s.toBigDecimal().takeIf { it.toPlainString() == s } else null

    /** [amount] as the wire carries it, or null when it isn't positive there or the partner's phone would refuse it. */
    internal fun wire(amount: BigDecimal): BigDecimal? = plainAmount(HouseholdPublisher.wireAmount(amount))?.takeIf { it.signum() > 0 }

    /** Four-digit years only, so every due date stays in reach of an occurrence key and the date picker. */
    private fun isoDate(s: String): LocalDate? = try {
        LocalDate.parse(s).takeIf { s.length == 10 && it.toString() == s }
    } catch (e: DateTimeParseException) {
        null
    }

    /** Far beyond any real edit count, so the next local edit (highest seen + 1) can't overflow and lose. */
    private const val MAX_LAMPORT = 1L shl 53

    private fun wins(lamport: Long, editor: String, sig: String, oldLamport: Long, oldEditor: String, oldSig: ByteArray?): Boolean {
        if (lamport != oldLamport) return lamport > oldLamport
        val byEditor = UidOrder.compare(editor, oldEditor)
        return if (byEditor != 0) byEditor > 0 else higher(sig, oldSig)
    }

    private fun settles(skipped: Boolean, at: Long, author: String, sig: String, oldSkipped: Boolean, oldAt: Long, oldAuthor: String, oldSig: ByteArray?): Boolean {
        if (skipped != oldSkipped) return !skipped
        if (at != oldAt) return at < oldAt
        val byAuthor = UidOrder.compare(author, oldAuthor)
        return if (byAuthor != 0) byAuthor < 0 else higher(sig, oldSig)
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
