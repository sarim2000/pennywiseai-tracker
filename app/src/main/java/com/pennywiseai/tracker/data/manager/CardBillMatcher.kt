package com.pennywiseai.tracker.data.manager

import com.pennywiseai.parser.core.CardPaymentReceipt
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.UnrecognizedSmsDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Finds the bank debits that paid a card's bill (#1888). The debit's own wording rarely says
 * so, but the card texts "payment received" with the amount: that receipt is kept as a hidden
 * Unrecognized SMS row and matched to the one debit it can be.
 *
 * It only marks a row when it's sure, as a wrong mark hides real spending from a budget:
 * nothing happens when several debits fit, or when the card's purchases aren't tracked.
 */
@Singleton
class CardBillMatcher @Inject constructor(
    private val transactionDao: TransactionDao,
    private val unrecognizedSmsDao: UnrecognizedSmsDao
) {
    /** Keeps [body] if it's a card's receipt. A row it already has, listed or hidden, stays as it is. */
    suspend fun keep(sender: String, body: String, receivedAt: LocalDateTime) {
        if (CardPaymentReceipt.parse(sender, body) == null) return
        // ponytail: the (sender, body) index drops a later receipt worded the same (Slice dates
        // none), so that month's bill counts as before; a receipts table would keep both.
        unrecognizedSmsDao.insert(
            UnrecognizedSmsEntity(sender = sender, smsBody = body, receivedAt = receivedAt, isDeleted = true)
        )
    }

    /** Marks the debits behind the receipts since [since]. Safe to run again: a marked row stays as it is. */
    suspend fun match(since: LocalDateTime) {
        for (sms in unrecognizedSmsDao.getPaymentMessagesSince(since)) {
            val receipt = CardPaymentReceipt.parse(sms.sender, sms.smsBody) ?: continue
            val at = sms.receivedAt
            val used = transactionDao.getCardsUsedBetween(receipt.bankName, at.minusDays(BILLED_DAYS), at)
            val card = if (receipt.cardLast4 != null) used.find { it == receipt.cardLast4 } else used.singleOrNull()
            if (card == null) continue
            val debit = transactionDao.getExpensesBetween(receipt.currency, at.minusDays(DAYS_BEFORE), at.plusDays(DAYS_AFTER))
                .singleOrNull { it.amount.compareTo(receipt.amount) == 0 && it.mayPay(receipt.bankName, card) } ?: continue
            transactionDao.setPaysCard(debit.id, IgnoredAccountsStore.keyFor(receipt.bankName, card))
        }
    }

    /** A debit that names a shop, a loan or the card itself isn't the bill, even at the same amount. */
    private fun TransactionEntity.mayPay(bank: String, card: String): Boolean =
        loanId == null && !(bankName == bank && accountNumber == card) &&
            SharedCategoryMapping.getCategory(merchantName) in BILL_CATEGORIES

    companion object {
        /** A bill covers a month's purchases and is due up to about three weeks later. */
        private const val BILLED_DAYS = 62L
        private const val DAYS_BEFORE = 3L
        private const val DAYS_AFTER = 1L

        /** What a bill payment's merchant reads as; CRED, a UPI id or a bank's name is "Others". */
        private val BILL_CATEGORIES = setOf("Credit Card Payment", "Banking", "Others")

        /** How far back a live SMS looks: past the longest gap between a debit and its receipt. */
        const val LIVE_DAYS = DAYS_BEFORE + DAYS_AFTER
    }
}
