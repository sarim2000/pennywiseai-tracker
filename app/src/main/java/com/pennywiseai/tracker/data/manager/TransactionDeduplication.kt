package com.pennywiseai.tracker.data.manager

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import com.pennywiseai.tracker.data.database.rules.ledgerType
import com.pennywiseai.tracker.data.mapper.toEntity
import java.time.Duration
import java.time.ZoneId
import com.pennywiseai.tracker.data.database.entity.TransactionType as SavedType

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
        notificationAliases: Set<String>,
        resolveAccount: (ParsedTransaction) -> ParsedTransaction = { it },
    ): Boolean {
        val incomingIsNotification = incoming.smsSender in notificationAliases
        return nearby.any { saved ->
            if ((saved.smsSender in notificationAliases) == incomingIsNotification) return@any false
            // Two UPI references are two payments, however alike the rest is.
            if (hasUpiReference(saved) && hasUpiReference(incoming) && saved.reference != incoming.reference) return@any false
            isSameReference(saved, incoming, resolveAccount) || isSameSourceCharge(saved, incoming, resolveAccount)
        }
    }

    /**
     * Both channels quote the bank's reference, while their merchant wording differs. The two
     * sides of a transfer share a reference and amount too, so the bank and the direction must agree.
     */
    private fun isSameReference(
        saved: TransactionEntity,
        incoming: TransactionEntity,
        resolveAccount: (ParsedTransaction) -> ParsedTransaction
    ): Boolean {
        if (incoming.reference.isNullOrBlank() || saved.reference != incoming.reference) return false
        val source = sourceTransaction(saved)?.let(resolveAccount)?.toEntity() ?: saved
        return source.amount.compareTo(incoming.amount) == 0 && source.currency == incoming.currency &&
            source.bankName == incoming.bankName &&
            (source.transactionType == SavedType.INCOME) == (incoming.transactionType == SavedType.INCOME) &&
            accountsMatch(source.accountNumber, incoming.accountNumber)
    }

    /**
     * [saved] and [incoming] are one charge on one account, judged by the account the saved
     * row's message came from. A Set account rule can send unrelated source accounts to the
     * same destination, so its message is read again and given the same user-confirmed
     * aliases as the incoming row.
     */
    fun isSameSourceCharge(
        saved: TransactionEntity,
        incoming: TransactionEntity,
        resolveAccount: (ParsedTransaction) -> ParsedTransaction = { it }
    ): Boolean {
        val source = sourceTransaction(saved)?.let(resolveAccount)?.toEntity() ?: saved
        return source.amount.compareTo(incoming.amount) == 0 && isSameCharge(source, incoming) &&
            accountsMatch(source.accountNumber, incoming.accountNumber)
    }

    private fun sourceTransaction(saved: TransactionEntity): ParsedTransaction? {
        val sender = saved.smsSender ?: return null
        val body = saved.smsBody ?: return null
        val timestamp = saved.dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return BankParserFactory.getParsers(sender).firstNotNullOfOrNull { parser ->
            runCatching { parser.parse(body, sender, timestamp) }.getOrNull()?.takeUnless { it.type == TransactionType.BALANCE_UPDATE }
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
            val keeper = cluster.minWith(transactionQualityComparator) ?: return@map emptyList()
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
