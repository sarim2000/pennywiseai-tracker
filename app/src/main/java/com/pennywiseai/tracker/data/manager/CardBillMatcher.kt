package com.pennywiseai.tracker.data.manager

import com.pennywiseai.parser.core.CardPaymentReceipt
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.dao.UnrecognizedSmsDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.UnrecognizedSmsEntity
import com.pennywiseai.tracker.data.mapper.BuiltinCategoryNames
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Finds the bank debits that paid a card's bill (#1888). The debit's own wording rarely says
 * so, but the card texts "payment received" with the amount: that receipt is kept as a hidden
 * Unrecognized SMS row and matched to the one debit it can be.
 *
 * It only marks a row when it's sure, as a wrong mark hides real spending from a budget:
 * nothing happens when several rows fit, or when most of the card's purchases aren't tracked.
 */
@Singleton
class CardBillMatcher @Inject constructor(
    private val transactionDao: TransactionDao,
    private val unrecognizedSmsDao: UnrecognizedSmsDao,
    private val splitDao: TransactionSplitDao
) {
    /**
     * Keeps [body] and says so if it's a card's receipt. A row it already has, listed or hidden,
     * stays as it is.
     */
    suspend fun keep(sender: String, body: String, receivedAt: LocalDateTime): Boolean {
        if (CardPaymentReceipt.parse(sender, body) == null) return false
        // ponytail: the (sender, body) index drops a later receipt worded the same (Slice dates
        // none), so that month's bill counts as before; a receipts table would keep both.
        unrecognizedSmsDao.insert(
            UnrecognizedSmsEntity(sender = sender, smsBody = body, receivedAt = receivedAt, isDeleted = true)
        )
        return true
    }

    /**
     * Marks the debits behind the receipts since [since] (null for all) and returns how many.
     * Safe to run again: a marked row stays as it is.
     */
    suspend fun match(since: LocalDateTime? = null): Int {
        var marked = 0
        for (sms in unrecognizedSmsDao.getPaymentMessagesSince(since ?: LocalDate.EPOCH.atStartOfDay())) {
            val receipt = CardPaymentReceipt.parse(sms.sender, sms.smsBody) ?: continue
            val at = sms.receivedAt
            val card = paidCard(receipt, at) ?: continue
            val bill = transactionDao.getPossibleCardBills(receipt.currency, at.minusDays(DAYS_BEFORE), at.plusDays(DAYS_AFTER))
                .filter { it.amount.compareTo(receipt.amount) == 0 && !(it.bankName == receipt.bankName && it.accountNumber == card) }
                .filter { it.transactionType == TransactionType.TRANSFER || it.paysCard != null || it.mayBeBill() }
                .singleOrNull() ?: continue
            // A transfer is no spending already, but it is the payment: nothing else is.
            if (bill.transactionType != TransactionType.EXPENSE || bill.isDeleted) continue
            marked += transactionDao.setPaysCard(bill.id, IgnoredAccountsStore.keyFor(receipt.bankName, card))
        }
        return marked
    }

    /** [match] for a message that just came in: the receipts a debit saved now can belong to. */
    suspend fun matchRecent(): Int = match(since = LocalDateTime.now().minusDays(DAYS_BEFORE + DAYS_AFTER))

    /** The paid card's last 4, if its tracked purchases make up most of the bill: else the bill is what shows them. */
    private suspend fun paidCard(receipt: CardPaymentReceipt, at: LocalDateTime): String? {
        val purchases = transactionDao.getCardPurchases(receipt.bankName, receipt.currency, at.minusDays(BILLED_DAYS), at)
            .filter { receipt.cardLast4 == null || it.accountNumber == receipt.cardLast4 }
        val card = purchases.mapNotNull { it.accountNumber }.distinct().singleOrNull() ?: return null
        return card.takeIf { purchases.sumOf { it.amount } * TRACKED_SHARE >= receipt.amount }
    }

    /** Whether nothing says this debit was for something else: a shop, a loan, cash, or what the user filed it under. */
    private suspend fun TransactionEntity.mayBeBill(): Boolean =
        loanId == null && !NOT_A_BILL.containsMatchIn(merchantName) &&
            (category.contains("card", ignoreCase = true) || category in BILL_CATEGORIES.map(BuiltinCategoryNames::current)) &&
            !splitDao.hasSplits(id)

    private companion object {
        /** A bill covers a month's purchases and is due up to about three weeks later. */
        const val BILLED_DAYS = 62L
        const val DAYS_BEFORE = 3L
        const val DAYS_AFTER = 1L

        /** Purchases must come to at least half the bill. */
        val TRACKED_SHARE = BigDecimal(2)

        /** Where a bill payment lands by itself: CRED, a UPI id and most banks' wordings are "Others". */
        val BILL_CATEGORIES = listOf("Credit Card Payment", "Banking", "Others")

        /** What else "Banking" holds. */
        val NOT_A_BILL = Regex("""\b(atm|cash|withdraw\w*|loan|emi)\b""", RegexOption.IGNORE_CASE)
    }
}
