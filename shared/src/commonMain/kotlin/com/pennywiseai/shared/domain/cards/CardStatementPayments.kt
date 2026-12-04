package com.pennywiseai.shared.domain.cards

import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.canonicalBank
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedCardStatementPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.money.civilMillis
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus

data class SharedCardPaymentTransaction(
    val transactionId: Long,
    val amountMinor: Long,
    val occurredAtEpochMillis: Long,
    val merchantName: String
)

data class SharedCardStatementPaymentCandidate(
    val debit: SharedCardPaymentTransaction,
    val possibleCounterparts: List<SharedCardPaymentTransaction>
)

data class SharedCardStatementLinkedPayment(
    val debit: SharedCardPaymentTransaction,
    val counterpart: SharedCardPaymentTransaction?,
    val statementDateEpochMillis: Long
)

data class SharedCardStatementStatus(
    val cardId: Long?,
    val bankName: String,
    val cardLast4: String,
    val currency: String,
    val statementDateEpochMillis: Long?,
    val statementAmountMinor: Long?,
    val paidMinor: Long,
    val remainingMinor: Long?,
    val dueDateEpochMillis: Long?,
    val isOverdue: Boolean,
    val needsStatement: Boolean,
    val isPartial: Boolean,
    val linkedPayments: List<SharedCardStatementLinkedPayment> = emptyList()
)

internal class CardStatementPaymentChangeException :
    IllegalArgumentException("Unlink the card statement payment before changing its transaction.")

/** Statement evidence changes how much is still due. It never rewrites a recorded balance. */
internal object CardStatementPayments {
    private const val MATCH_WINDOW = 3 * 86_400_000L
    private val purchaseCredit = Regex("refund|revers|cash\\s?back|charge\\s?back", RegexOption.IGNORE_CASE)

    fun isPayerDebit(row: SharedTransactionEntity, card: SharedCardEntity): Boolean =
        row.transactionType == "EXPENSE" && row.transferPairId == null && !row.isDeleted && !row.isRefund &&
            row.reimbursementStatus == null && row.amountMinor > 0 && row.currency.equals(card.currency, true) &&
            !row.bankName.isNullOrBlank() && !row.isOn(card)

    fun isPossibleCounterpart(debit: SharedTransactionEntity, receipt: SharedTransactionEntity, card: SharedCardEntity): Boolean =
        receipt.transactionType == "INCOME" && receipt.transferPairId == null && debit.id != receipt.id &&
            isIncomingPayment(receipt, card) && couldBeSamePayment(debit, receipt)

    fun payerAccount(row: SharedTransactionEntity, account: SharedAccountBalanceEntity): Boolean =
        !account.isCreditCard && !account.accountType.equals("CREDIT", true) && !account.accountType.equals("LOAN", true) &&
            account.currency.equals(row.currency, true) &&
            row.bankName == account.bankName && row.accountLast4.orEmpty() == account.accountLast4

    fun paymentStart(cards: List<SharedCardEntity>, zone: TimeZone): Long? = cards.asSequence()
        .filter { it.cardType == "CREDIT" && (it.statementAmountMinor ?: 0L) > 0L }
        .mapNotNull { it.statementDateEpochMillis?.let { day -> firstPaymentAt(day, zone) } }
        .minOrNull()

    fun firstPaymentAt(statementDateEpochMillis: Long, zone: TimeZone): Long? =
        CardStatements.civilDate(statementDateEpochMillis)?.plus(1, DateTimeUnit.DAY)?.atStartOfDayIn(zone)?.toEpochMilliseconds()

    /** Archived civil dates lack their original zone. UTC+14 is the earliest possible next day. */
    fun isPossibleArchivedPosting(statementDateEpochMillis: Long, postedAtEpochMillis: Long): Boolean =
        CardStatements.civilDate(statementDateEpochMillis) != null && postedAtEpochMillis >= statementDateEpochMillis + 36_000_000L

    fun transactionItem(row: SharedTransactionEntity) = SharedCardPaymentTransaction(row.id, row.amountMinor, row.occurredAtEpochMillis, row.merchantName)

    fun statuses(
        cards: List<SharedCardEntity>,
        accounts: List<SharedAccountBalanceEntity>,
        transactions: List<SharedTransactionEntity>,
        links: List<SharedCardStatementPaymentEntity>,
        today: LocalDate,
        zone: TimeZone,
        includeInactive: Boolean = false
    ): List<SharedCardStatementStatus> {
        val rows = transactions.filterNot { it.isDeleted }.associateBy { it.id }
        val byCard = links.groupBy { it.cardId }
        val allCreditCards = cards.filter { it.cardType == "CREDIT" }.groupBy { Triple(canonicalBank(it.bankName), it.cardLast4, it.currency.uppercase()) }
        val recognized = allCreditCards.values.mapNotNull { matching ->
            val first = matching.first()
            val account = accounts.filter { it.isCreditCard && it.isOn(first) && it.currency.equals(first.currency, true) }
            if (matching.size != 1 || account.size > 1) {
                return@mapNotNull unknown(first.bankName, first.cardLast4, first.currency)
            }
            val status = status(first, account.singleOrNull(), accounts, rows, byCard[first.id].orEmpty(), today, zone)
            status.takeIf { first.isActive || includeInactive || (it.remainingMinor ?: 0L) > 0L }
        }
        val unmanaged = accounts.filter { account ->
            account.isCreditCard && account.balanceMinor > 0 &&
                Triple(canonicalBank(account.bankName), account.accountLast4, account.currency.uppercase()) !in allCreditCards
        }
        return recognized + unmanaged.map { unknown(it.bankName, it.accountLast4, it.currency) }
    }

    private fun status(
        card: SharedCardEntity,
        account: SharedAccountBalanceEntity?,
        accounts: List<SharedAccountBalanceEntity>,
        rows: Map<Long, SharedTransactionEntity>,
        links: List<SharedCardStatementPaymentEntity>,
        today: LocalDate,
        zone: TimeZone
    ): SharedCardStatementStatus {
        val todayMillis = today.civilMillis()
        val statement = card.statementDateEpochMillis?.takeIf { it <= todayMillis && CardStatements.civilDate(it) != null }
        val amount = card.statementAmountMinor?.takeIf { statement != null && it >= 0 }
        val due = statement?.let { date -> card.dueDay?.let { CardStatements.dueAfter(date, it) } }
        val latestStatement = card.statementDay?.let { CardStatements.latestStatement(todayMillis, it) }
        val validLinks = links.mapNotNull { link ->
            val debit = rows[link.transactionId]?.takeIf {
                isPayerDebit(it, card) && it.amountMinor == link.amountMinor && link.currency.equals(card.currency, true) &&
                    isPossibleArchivedPosting(link.statementDateEpochMillis, it.occurredAtEpochMillis)
            }
            val receipt = link.counterpartTransactionId?.let(rows::get)
            val validReceipt = receipt == null || (debit != null && isPossibleCounterpart(debit, receipt, card) &&
                isPossibleArchivedPosting(link.statementDateEpochMillis, receipt.occurredAtEpochMillis))
            if (debit != null && validReceipt) link to debit else null
        }
        val explicit = validLinks.filter { (link, _) -> link.statementDateEpochMillis == statement }.map { it.second }
        val ownedReceipts = validLinks.mapNotNullTo(mutableSetOf()) { (link, _) -> link.counterpartTransactionId }
        val unpairedDebits = validLinks.filter { (link, _) -> link.counterpartTransactionId == null }.map { it.second }
        val pairedReceipts = ownedReceipts.mapNotNull(rows::get)
        var partial = links.count { it.statementDateEpochMillis == statement } != explicit.size || explicit.any { debit ->
            val payer = accounts.singleOrNull { payerAccount(debit, it) }
            payer == null || (payer.openingBalanceMinor == null && payer.timestampEpochMillis < debit.occurredAtEpochMillis)
        }
        var remaining = amount
        if (amount != null && statement != null) {
            var unpaid = amount
            for (debit in explicit) unpaid -= minOf(unpaid, debit.amountMinor)
            val start = firstPaymentAt(statement, zone) ?: Long.MAX_VALUE
            val end = today.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds()
            val seenPairs = mutableSetOf<String>()
            for (receipt in rows.values) {
                if (receipt.id in ownedReceipts || receipt.occurredAtEpochMillis < start || receipt.occurredAtEpochMillis >= end ||
                    !isIncomingPayment(receipt, card) || receipt.transferPairId?.let { !seenPairs.add(it) } == true
                ) continue
                val possibleDebits = unpairedDebits.filter { couldBeSamePayment(it, receipt) }
                val possibleRepeats = pairedReceipts.filter {
                    couldBeSamePayment(it, receipt) && !differentTrustedReferences(it, receipt)
                }
                if (possibleDebits.isNotEmpty() || possibleRepeats.isNotEmpty()) {
                    // A reference can reconcile a later confirmation. An ambiguous one does
                    // not contribute a second payment while it still needs review.
                    val exact = possibleDebits.count { sameReference(it, receipt) } + possibleRepeats.count { sameReference(it, receipt) }
                    if (exact != 1 || possibleDebits.size + possibleRepeats.size != 1) partial = true
                    continue
                }
                unpaid -= minOf(unpaid, receipt.amountMinor)
            }
            remaining = unpaid
        }
        val recordedOutstanding = account?.balanceMinor ?: card.lastBalanceMinor
        val owes = (recordedOutstanding ?: 0L) > 0 || (remaining ?: 0L) > 0
        val unknown = card.isActive && recordedOutstanding == null && amount == null
        val needsStatement = unknown || (owes && (amount == null || due == null ||
            (latestStatement != null && statement != null && latestStatement > statement)))
        val linked = links.mapNotNull { link ->
            val debit = rows[link.transactionId] ?: return@mapNotNull null
            val counterpart = link.counterpartTransactionId?.let(rows::get)?.let(::transactionItem)
            SharedCardStatementLinkedPayment(transactionItem(debit), counterpart, link.statementDateEpochMillis)
        }.sortedByDescending { it.debit.occurredAtEpochMillis }
        return SharedCardStatementStatus(
            card.id, card.bankName, card.cardLast4, card.currency, statement, amount,
            if (amount == null || remaining == null) 0 else amount - remaining, remaining, due,
            isOverdue = due != null && due < todayMillis && remaining != null && remaining > 0,
            needsStatement = needsStatement, isPartial = partial || needsStatement, linkedPayments = linked
        )
    }

    private fun unknown(bank: String, suffix: String, currency: String) = SharedCardStatementStatus(
        cardId = null, bankName = bank, cardLast4 = suffix, currency = currency, statementDateEpochMillis = null,
        statementAmountMinor = null, paidMinor = 0L, remainingMinor = null, dueDateEpochMillis = null,
        isOverdue = false, needsStatement = true, isPartial = true
    )

    private fun isIncomingPayment(row: SharedTransactionEntity, card: SharedCardEntity): Boolean =
        !row.isDeleted && !row.isRefund && row.reimbursementStatus == null && row.amountMinor > 0 &&
            row.currency.equals(card.currency, true) && row.isOn(card) && when (row.transactionType) {
                "TRANSFER" -> row.isTransferIn && !row.transferPairId.isNullOrBlank()
                "INCOME" -> listOfNotNull(row.merchantName, row.category, row.note).none(purchaseCredit::containsMatchIn)
                else -> false
            }

    private fun couldBeSamePayment(debit: SharedTransactionEntity, receipt: SharedTransactionEntity): Boolean {
        val elapsed = maxOf(debit.occurredAtEpochMillis, receipt.occurredAtEpochMillis) -
            minOf(debit.occurredAtEpochMillis, receipt.occurredAtEpochMillis)
        return elapsed in 0L..MATCH_WINDOW && debit.amountMinor == receipt.amountMinor && debit.currency.equals(receipt.currency, true)
    }

    private fun sameReference(debit: SharedTransactionEntity, receipt: SharedTransactionEntity): Boolean =
        trustedReference(debit)?.equals(trustedReference(receipt), true) == true

    private fun differentTrustedReferences(first: SharedTransactionEntity, second: SharedTransactionEntity): Boolean {
        val a = trustedReference(first) ?: return false
        val b = trustedReference(second) ?: return false
        return !a.equals(b, true)
    }

    private fun trustedReference(row: SharedTransactionEntity): String? =
        row.reference?.trim()?.takeIf { it.length >= 6 && it.any(Char::isDigit) }

    private fun SharedTransactionEntity.isOn(card: SharedCardEntity): Boolean =
        accountLast4 == card.cardLast4 && bankName?.let(::canonicalBank) == canonicalBank(card.bankName)

    private fun SharedAccountBalanceEntity.isOn(card: SharedCardEntity): Boolean =
        accountLast4 == card.cardLast4 && canonicalBank(bankName) == canonicalBank(card.bankName)
}
