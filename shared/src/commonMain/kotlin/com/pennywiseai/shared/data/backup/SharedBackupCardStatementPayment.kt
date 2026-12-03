package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.domain.cards.CardStatementPayments

/** A statement payment keeps portable ledger positions and the matching card, never local row IDs. */
data class SharedBackupCardStatementPayment(
    val cardBankName: String = "",
    val cardLast4: String = "",
    val currency: String = "",
    val statementDateEpochMillis: Long = 0L,
    val amountMinor: Long = 0L,
    val sourceTransactionIndex: Int = -1,
    val counterpartTransactionIndex: Int? = null
)

internal fun SharedBackupTables.hasValidCardStatementPayments(): Boolean {
    val payments = extras?.cardStatementPayments.orEmpty()
    if (payments.isEmpty()) return true
    val cards = extras?.cards.orEmpty().groupBy { it.bankName to it.cardLast4 }
    val billShares = extras?.billShares.orEmpty().mapNotNull { it.sourceTransactionIndex }
    val otherAllocations = (goalSourcePositions.values + loanSourcePositions.values + billShares).toSet()
    val seen = mutableSetOf<Int>()
    // Before insertion all archived rows have id 0. The validator needs their distinct positions.
    fun unusedSource(position: Int) = transactions.getOrNull(position)?.takeIf {
        position !in otherAllocations && transactionSplits.getOrNull(position).orEmpty().isEmpty() && seen.add(position)
    }?.copy(id = position.toLong() + 1)
    return payments.all { payment ->
        val card = cards[payment.cardBankName to payment.cardLast4]?.singleOrNull() ?: return@all false
        val debit = unusedSource(payment.sourceTransactionIndex) ?: return@all false
        if (payment.amountMinor != debit.amountMinor || card.cardType != "CREDIT" ||
            !payment.currency.equals(card.currency, ignoreCase = true) ||
            !CardStatementPayments.isPayerDebit(debit, card) ||
            !CardStatementPayments.isPossibleArchivedPosting(payment.statementDateEpochMillis, debit.occurredAtEpochMillis)
        ) return@all false
        val counterpart = payment.counterpartTransactionIndex ?: return@all true
        val receipt = unusedSource(counterpart) ?: return@all false
        CardStatementPayments.isPossibleCounterpart(debit, receipt, card) &&
            CardStatementPayments.isPossibleArchivedPosting(payment.statementDateEpochMillis, receipt.occurredAtEpochMillis)
    }
}
