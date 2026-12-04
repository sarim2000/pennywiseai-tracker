package com.pennywiseai.tracker.data.household

import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import java.math.BigDecimal
import kotlin.math.abs

/**
 * The joint-account safety net (docs/household-protocol.md, "Joint accounts"). A
 * keyed hash of what the bank SMS said, so a partner can tell two entries are
 * the same debit. It hides the bank and last 4 from the mailbox, not from members:
 * anyone holding the epoch key can test guesses, which is why it is set only for
 * a joint account, whose details its owners already share. A match only
 * *suggests* a duplicate; nothing is ever merged automatically, because two
 * identical coffees are legitimate.
 */
object JointFingerprint {
    /** Two reports of one debit are suggested as duplicates when their parsed times are this close. */
    const val WINDOW_MS = 60 * 60 * 1000L

    /** Derived from the epoch key (never the key itself): HKDF with `info = tag(fingerprint) || str(household_id)`. */
    fun key(epochKey: ByteArray, householdId: String): ByteArray =
        HouseholdCrypto.hkdf(epochKey, ByteArray(32), canonical { tag("fingerprint").str(householdId) }, HouseholdCrypto.KEY_BYTES)

    /**
     * Lowercase hex HMAC-SHA256 over the parsed bank, account last 4, amount,
     * currency and direction. The amount is scale-normalised, so "Rs.500" and
     * "Rs.500.00" match; the time window is checked on the entries' times.
     */
    fun of(key: ByteArray, bank: String, last4: String, amount: BigDecimal, currency: String, direction: String): String =
        HouseholdCrypto.hmacSha256(
            key,
            canonical {
                tag("fingerprint").str(bank.trim().lowercase()).str(last4.trim()).str(amount.stripTrailingZeros().toPlainString())
                str(currency.uppercase()).str(direction)
            }
        ).toHex()

    /**
     * Pairs of live entries, by different members, with the same fingerprint and
     * times within [WINDOW_MS]. One member's own entries are never paired: their
     * phone has already de-duplicated its SMS, so two of them are two purchases.
     */
    fun suggestedDuplicates(entries: List<HouseholdEntryEntity>): List<Pair<String, String>> {
        val live = entries.filter { !it.tombstone && !it.jointFingerprint.isNullOrEmpty() }.sortedBy { it.uid }
        val byFingerprint = live.groupBy { it.jointFingerprint }
        return live.flatMap { a ->
            byFingerprint.getValue(a.jointFingerprint)
                .filter { b -> a.uid < b.uid && a.authorMemberUid != b.authorMemberUid && abs(a.occurredAt - b.occurredAt) <= WINDOW_MS }
                .map { b -> a.uid to b.uid }
        }
    }
}
