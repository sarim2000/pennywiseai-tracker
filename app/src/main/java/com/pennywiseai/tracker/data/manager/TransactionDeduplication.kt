package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.utils.isPairedTransferLeg
import com.pennywiseai.tracker.utils.ledgerType
import java.time.Duration
import kotlin.math.abs

object TransactionDeduplication {
    /** A credit-limit figure in the SMS: "Avl Limit: INR 57888.3", "Available Limit: INR 3,30,022.99". */
    private val limitFigure = Regex(
        """(?:Limit|Lmt)\b[^0-9]{0,15}([0-9][0-9,]*(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Whether [stored] — an earlier read of the same SMS as [fresh] — carries an
     * amount an older parser is known to have got wrong, so it's safe to correct
     * in place. Two known artifacts:
     *  - dropped decimals: "Rs.11348.7" stored as 11348 (#886)
     *  - the card's available limit stored as the amount (#888)
     * Anything else may be the user's own edit, and is left alone.
     */
    fun isParseArtifact(stored: TransactionEntity, fresh: TransactionEntity): Boolean {
        if (stored.amount.compareTo(fresh.amount) == 0 && stored.currency == fresh.currency) return false

        if (stored.currency == fresh.currency &&
            stored.amount.compareTo(fresh.amount.setScale(0, java.math.RoundingMode.DOWN)) == 0
        ) return true

        val body = stored.smsBody ?: return false
        return limitFigure.findAll(body).any { match ->
            val limit = match.groupValues[1].replace(",", "").toBigDecimalOrNull() ?: return@any false
            stored.amount.compareTo(limit) == 0 ||
                stored.amount.compareTo(limit.setScale(0, java.math.RoundingMode.DOWN)) == 0
        }
    }

    private val upiReferencePattern = Regex("""\d{12}""")
    val UPI_DUPLICATE_WINDOW: Duration = Duration.ofHours(24)

    fun hasUpiReference(transaction: TransactionEntity): Boolean =
        transaction.reference?.let { upiReferencePattern.matches(it) } == true

    fun isSameUpiTransaction(
        existing: TransactionEntity,
        incoming: TransactionEntity,
        window: Duration = UPI_DUPLICATE_WINDOW
    ): Boolean {
        if (!hasUpiReference(existing) || !hasUpiReference(incoming)) return false
        if (existing.reference != incoming.reference) return false
        // A paired transfer leg is stored as TRANSFER but is still the debit or credit its SMS reported (#1536).
        if (existing.ledgerType() != incoming.ledgerType()) return false
        if (existing.currency != incoming.currency) return false
        if (existing.amount.compareTo(incoming.amount) != 0) return false
        if (!accountsMatch(existing.accountNumber, incoming.accountNumber)) return false

        // Allow up to 24 hours (UPI_DUPLICATE_WINDOW) for unique UPI references to handle carrier delays
        val gap = Duration.between(existing.dateTime, incoming.dateTime).abs()
        return gap <= window
    }

    // Notification-vs-SMS cross-channel check: the same charge can carry a
    // different sender code and body text per channel, so content hashes
    // diverge. Callers pre-filter candidates by amount and time window; bank
    // and merchant identity decide. Merchant names are mapper-normalized on
    // both sides, so raw vs title-case renders still compare equal.
    fun isSameCharge(
        existing: TransactionEntity,
        incoming: TransactionEntity
    ): Boolean {
        if (existing.bankName != incoming.bankName) return false
        // Equal numbers in different currencies are different charges (a
        // multi-currency provider can post £0.24 and €0.24 together).
        if (existing.currency != incoming.currency) return false
        return existing.merchantName.equals(incoming.merchantName, ignoreCase = true)
    }

    /**
     * Cross-channel check: when a bank both texts and pushes an app notification
     * for the same charge, whichever is saved second must not book it again. The
     * two carry different senders (shortcode vs app alias), so their hashes never
     * match. Callers run this inside the same lock as the insert, so an SMS and a
     * notification arriving together can't both pass before either is saved.
     *
     * Only a row from the *other* channel counts — two identical SMS charges a
     * minute apart are two real purchases — and the accounts must agree, so an
     * equal withdrawal from a different account is kept.
     */
    fun isBookedByOtherChannel(
        incoming: TransactionEntity,
        nearby: List<TransactionEntity>,
        notificationAliases: Set<String>
    ): Boolean {
        val incomingIsNotification = incoming.smsSender in notificationAliases
        return nearby.any {
            (it.smsSender in notificationAliases) != incomingIsNotification &&
                isSameCharge(it, incoming) &&
                accountsMatch(it.accountNumber, incoming.accountNumber)
        }
    }

    fun shouldReplaceWithIncoming(
        existing: TransactionEntity,
        incoming: TransactionEntity
    ): Boolean {
        if (!isSameUpiTransaction(existing, incoming)) return false
        // The incoming SMS knows nothing of the pairing; replacing the leg would split the pair.
        if (existing.isPairedTransferLeg) return false

        val existingIsPartnerBank = existing.bankName.equals("State Bank of India", ignoreCase = true)
        val incomingIsPartnerBank = incoming.bankName.equals("State Bank of India", ignoreCase = true)
        if (existingIsPartnerBank && !incomingIsPartnerBank) return true
        if (!existingIsPartnerBank && incomingIsPartnerBank) return false

        return existing.balanceAfter == null && incoming.balanceAfter != null
    }

    fun duplicateIdsToDelete(transactions: List<TransactionEntity>): List<Long> =
        duplicatesToKeepers(transactions).keys.toList()

    /** Each duplicate's id → the id of the row kept in its place, in deletion order. */
    fun duplicatesToKeepers(transactions: List<TransactionEntity>): Map<Long, Long> {
        return transactions
            .filter { !it.isDeleted && hasUpiReference(it) }
            .groupBy {
                DuplicateKey(
                    reference = it.reference.orEmpty(),
                    amount = it.amount.stripTrailingZeros().toPlainString(),
                    accountNumber = it.accountNumber.orEmpty(),
                    transactionType = it.transactionType.name,
                    currency = it.currency
                )
            }
            .values
            .map { group -> duplicateIdsFromGroup(group) }
            .flatten()
            .toMap()
    }

    private fun duplicateIdsFromGroup(group: List<TransactionEntity>): List<Pair<Long, Long>> {
        val duplicateClusters = mutableListOf<MutableList<TransactionEntity>>()

        group.sortedWith(compareBy<TransactionEntity> { it.dateTime }.thenBy { it.id })
            .forEach { transaction ->
                val matchingCluster = duplicateClusters.firstOrNull { cluster ->
                    isSameUpiTransaction(cluster.first(), transaction)
                }

                if (matchingCluster == null) {
                    duplicateClusters += mutableListOf(transaction)
                } else {
                    matchingCluster += transaction
                }
            }

        return duplicateClusters.map { cluster ->
            val keeper = cluster.minWith(transactionQualityComparator)
            cluster
                .filter { it.id != keeper.id }
                .sortedWith(compareBy<TransactionEntity> { it.dateTime }.thenBy { it.id })
                .map { it.id to keeper.id }
        }.flatten()
    }

    private val transactionQualityComparator = compareBy<TransactionEntity>(
        { it.bankName.equals("State Bank of India", ignoreCase = true) },
        { it.balanceAfter == null },
        { it.dateTime },
        { it.id }
    )

    sealed interface CrossChannelVerdict {
        data object Distinct : CrossChannelVerdict
        data class ConfidentDuplicate(val reason: String) : CrossChannelVerdict
    }

    private val upiRefDigitsRegex = Regex("""\d{10,16}""")
    private val emailDoubtWindow: Duration = Duration.ofHours(3)
    private val emailTightWindow: Duration = Duration.ofMinutes(15)
    private val emailLenientWindow: Duration = Duration.ofHours(2)
    private val highValueLenientThreshold = java.math.BigDecimal("500")
    private val refWindow: Duration = Duration.ofHours(48)

    fun selectSortedCrossChannelCandidates(
        incoming: TransactionEntity,
        candidates: List<TransactionEntity>
    ): List<TransactionEntity> = candidates.sortedBy {
        abs(Duration.between(it.dateTime, incoming.dateTime).toMillis())
    }

    /**
     * Bidirectional SMS <-> Email deduplication evaluator (zero-prompt automatic mode).
     * Returns [CrossChannelVerdict.ConfidentDuplicate] when cross-channel signals agree, or
     * [CrossChannelVerdict.Distinct] when separate or contradictory.
     */
    fun evaluateSmsEmailMatch(
        existing: TransactionEntity,
        incoming: TransactionEntity,
        incomingIsEmail: Boolean,
        incomingDateOnlyPrecision: Boolean = false,
        existingLinkedAccounts: Set<String> = emptySet(),
        incomingLinkedAccounts: Set<String> = emptySet()
    ): CrossChannelVerdict {
        val existingIsEmail = EmailChannelTag.isEmailSender(existing.smsSender)
        if (existingIsEmail == incomingIsEmail) return CrossChannelVerdict.Distinct

        if (!existing.currency.equals(incoming.currency, ignoreCase = true)) {
            return CrossChannelVerdict.Distinct
        }
        if (existing.amount.compareTo(incoming.amount) != 0) {
            return CrossChannelVerdict.Distinct
        }
        if (!areDirectionsCompatible(existing.transactionType, incoming.transactionType)) {
            return CrossChannelVerdict.Distinct
        }
        if (!banksCompatible(existing.bankName, incoming.bankName)) {
            return CrossChannelVerdict.Distinct
        }

        val existingRef = existing.reference?.trim().orEmpty()
        val incomingRef = incoming.reference?.trim().orEmpty()
        val existingIsUpi = isUniqueUpiRef(existingRef)
        val incomingIsUpi = isUniqueUpiRef(incomingRef)

        val gap = Duration.between(existing.dateTime, incoming.dateTime).abs()
        val gapMinutes = abs(gap.toMinutes())

        // Exact UPI ref check across up to 48 hours
        if (existingIsUpi && incomingIsUpi && existingRef == incomingRef && gap <= refWindow) {
            return CrossChannelVerdict.ConfidentDuplicate("Matching UPI reference $existingRef")
        }

        // Deleted rows never match unless an exact UPI ref above proved they were the same charge.
        if (existing.isDeleted) return CrossChannelVerdict.Distinct

        val merchantSimilarity = compareMerchantsWithBodies(
            merchantA = existing.merchantName,
            bodyA = existing.smsBody,
            merchantB = incoming.merchantName,
            bodyB = incoming.smsBody
        )

        // Lenient rule for higher-value INR transactions (> ₹500): even when card/account
        // digits or payment-gateway/bank refs differ, matching merchant/VPA identity within
        // 2 hours strongly indicates the SMS and Email belong to the same transaction.
        val isHighValueInr = existing.currency.equals("INR", ignoreCase = true) &&
            existing.amount > highValueLenientThreshold
        if (isHighValueInr &&
            merchantSimilarity == MerchantMatch.STRONG &&
            gap <= emailLenientWindow
        ) {
            return CrossChannelVerdict.ConfidentDuplicate(
                "High-value INR (>500), matching merchant/VPA identity, same amount, and ${gapMinutes}m window"
            )
        }

        // Differing 10-16 digit unique references prove two distinct transactions.
        if (existingIsUpi && incomingIsUpi && existingRef != incomingRef) {
            return CrossChannelVerdict.Distinct
        }
        if (!existingIsUpi && !incomingIsUpi &&
            existingRef.isNotBlank() &&
            incomingRef.isNotBlank() &&
            existingRef != incomingRef
        ) {
            return CrossChannelVerdict.Distinct
        }

        val existingAccounts = buildSet {
            existing.accountNumber?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            existingLinkedAccounts.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.forEach(::add)
        }
        val incomingAccounts = buildSet {
            incoming.accountNumber?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            incomingLinkedAccounts.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.forEach(::add)
        }
        val exactAccountMatch = existingAccounts.isNotEmpty() &&
            incomingAccounts.isNotEmpty() &&
            existingAccounts.intersect(incomingAccounts).isNotEmpty()
        val conflictingAccountNumbers = existingAccounts.isNotEmpty() &&
            incomingAccounts.isNotEmpty() &&
            existingAccounts.intersect(incomingAccounts).isEmpty()

        // Exact non-UPI reference within 3h (as long as unlinked accounts do not conflict)
        if (!existingIsUpi && !incomingIsUpi &&
            existingRef.isNotBlank() &&
            existingRef == incomingRef &&
            !conflictingAccountNumbers &&
            gap <= emailDoubtWindow
        ) {
            return CrossChannelVerdict.ConfidentDuplicate("Matching reference $existingRef within ${gapMinutes}m")
        }

        val sameCalendarDay = existing.dateTime.toLocalDate() == incoming.dateTime.toLocalDate()
        val existingEmailDateOnly = existingIsEmail && looksDateOnlyTimestamp(existing)
        val emailSideDateOnly = if (incomingIsEmail) incomingDateOnlyPrecision else existingEmailDateOnly

        // Smart rule 1: compatible/non-conflicting account + strong merchant/VPA/body identity match
        // within 2 hours (or same calendar day when the email only carried a date) across all amounts.
        val withinSmartWindow = gap <= emailLenientWindow || (emailSideDateOnly && sameCalendarDay)
        if (!conflictingAccountNumbers &&
            merchantSimilarity == MerchantMatch.STRONG &&
            withinSmartWindow
        ) {
            return CrossChannelVerdict.ConfidentDuplicate(
                "Matching merchant/VPA identity, same amount, and ${if (emailSideDateOnly) "same date" else "${gapMinutes}m"} window"
            )
        }

        // Smart rule 2: same bank + exact/card-linked account + exact amount + tight 15m window
        // even when one channel omits or masks the merchant display name (e.g. Account/Mandate alerts).
        if (exactAccountMatch && gap <= emailTightWindow) {
            return CrossChannelVerdict.ConfidentDuplicate(
                "Same bank, account/card, exact amount, and ${gapMinutes}m tight window"
            )
        }

        return CrossChannelVerdict.Distinct
    }

    private enum class MerchantMatch { STRONG, GENERIC_OR_UNKNOWN, DIFFERENT }

    private fun isUniqueUpiRef(ref: String): Boolean = upiRefDigitsRegex.matches(ref)

    private fun looksDateOnlyTimestamp(tx: TransactionEntity): Boolean {
        val t = tx.dateTime.toLocalTime()
        return (t.hour == 12 || t.hour == 0) && t.minute == 0 && t.second == 0
    }

    private fun areDirectionsCompatible(a: TransactionType, b: TransactionType): Boolean {
        if (a == b) return true
        val debitTypes = setOf(TransactionType.EXPENSE, TransactionType.CREDIT, TransactionType.TRANSFER)
        return a in debitTypes && b in debitTypes
    }

    private fun banksCompatible(bankA: String?, bankB: String?): Boolean {
        val a = normalizeBankStem(bankA)
        val b = normalizeBankStem(bankB)
        if (a.isEmpty() || b.isEmpty()) return true
        return a == b || a.contains(b) || b.contains(a)
    }

    private fun normalizeBankStem(bank: String?): String =
        bank.orEmpty()
            .lowercase()
            .replace("bank", "")
            .replace(Regex("""[^a-z0-9]"""), "")
            .trim()

    private fun compareMerchantsWithBodies(
        merchantA: String?,
        bodyA: String?,
        merchantB: String?,
        bodyB: String?
    ): MerchantMatch {
        val a = normalizeMerchantTokens(merchantA)
        val b = normalizeMerchantTokens(merchantB)
        val aJoined = a.joinToString(" ")
        val bJoined = b.joinToString(" ")
        if (a.isNotEmpty() && b.isNotEmpty()) {
            if (aJoined == bJoined || aJoined.contains(bJoined) || bJoined.contains(aJoined)) {
                return MerchantMatch.STRONG
            }
            if (a.intersect(b).isNotEmpty()) {
                return MerchantMatch.STRONG
            }
        }

        // Cross-body VPA / token match: e.g. Email merchant "Chai Point" has VPA "paytmqr1234@ptys"
        // in its body, while SMS stores merchantName = "paytmqr1234@ptys" (or vice versa).
        val normBodyA = bodyA.orEmpty().lowercase()
        val normBodyB = bodyB.orEmpty().lowercase()
        if (a.any { token -> token.length >= 4 && normBodyB.contains(token) } ||
            b.any { token -> token.length >= 4 && normBodyA.contains(token) }
        ) {
            return MerchantMatch.STRONG
        }

        if (a.isEmpty() || b.isEmpty()) return MerchantMatch.GENERIC_OR_UNKNOWN
        return MerchantMatch.DIFFERENT
    }

    private fun normalizeMerchantTokens(raw: String?): Set<String> {
        val s = raw.orEmpty().trim()
        if (s.isBlank() ||
            s.equals("Unknown", ignoreCase = true) ||
            s.equals("Unknown Merchant", ignoreCase = true) ||
            s.startsWith("Account **", ignoreCase = true)
        ) {
            return emptySet()
        }
        return s.lowercase()
            .replace("@", " ")
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 3 && it !in setOf("vpa", "upi", "ltd", "pvt", "pay", "bank", "account") }
            .toSet()
    }

    private fun accountsMatch(existingAccount: String?, incomingAccount: String?): Boolean {
        return existingAccount.isNullOrBlank() ||
            incomingAccount.isNullOrBlank() ||
            existingAccount == incomingAccount
    }

    private data class DuplicateKey(
        val reference: String,
        val amount: String,
        val accountNumber: String,
        val transactionType: String,
        val currency: String
    )
}
