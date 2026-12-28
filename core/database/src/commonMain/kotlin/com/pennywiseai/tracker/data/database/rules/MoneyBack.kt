package com.pennywiseai.tracker.data.database.rules

import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import com.pennywiseai.core.decimal.minus
import com.pennywiseai.core.decimal.plus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType

/**
 * Money back (#1525): the rules for linking incoming transactions to the purchases they
 * paid back. A link's amount comes off the purchase in its own month and doesn't count on
 * the incoming side (see `countedAmount()`); balances don't change.
 */
object MoneyBack {

    /**
     * How far back the payment's "What did it pay back?" sheet lists purchases that aren't
     * waiting to be paid back. Every purchase before a payment would be the user's whole
     * history; an older one can still be linked from its own screen.
     */
    const val PURCHASE_WINDOW_DAYS = 60L

    /** The most purchases that sheet lists. */
    const val PURCHASE_CANDIDATE_LIMIT = 300

    /** What's still to come back on [purchase]: its amount less its live links, never below 0. */
    fun leftOn(purchase: TransactionEntity): Decimal =
        (purchase.amount - (purchase.refundedTotal ?: Decimals.ZERO)).max(Decimals.ZERO)

    /** What of [refund] isn't linked yet: its amount less its live links, never below 0. */
    fun freeOn(refund: TransactionEntity): Decimal =
        (refund.amount - (refund.refundLinkedTotal ?: Decimals.ZERO)).max(Decimals.ZERO)

    /**
     * Whether [txn] can take money back, as far as the row itself says: a live spend that
     * isn't split with people or linked to a loan (only part of it counts as yours there,
     * so a full refund would take off more than was counted). Goal links need the database:
     * the repository checks those.
     */
    fun canBePurchase(txn: TransactionEntity): Boolean =
        !txn.isDeleted && txn.loanId == null && txn.lentSharesTotal == null &&
            (txn.transactionType == TransactionType.EXPENSE || txn.transactionType == TransactionType.CREDIT)

    /** Whether [txn] can pay a purchase back: live money received that isn't a loan repayment or a transfer leg. */
    fun canBeRefund(txn: TransactionEntity): Boolean =
        !txn.isDeleted && txn.loanId == null && txn.transferPairId == null &&
            txn.transactionType == TransactionType.INCOME

    /** [canBePurchase] whether or not the row is deleted: a deleted row keeps its links for an undo. */
    fun holdsAsPurchase(txn: TransactionEntity): Boolean = canBePurchase(txn.copy(isDeleted = false))

    /** [canBeRefund] whether or not the row is deleted. */
    fun holdsAsRefund(txn: TransactionEntity): Boolean = canBeRefund(txn.copy(isDeleted = false))

    /** Which sides of a row have links to live rows ([RefundLinkDao.hasLiveLinks]). */
    data class LinkSides(val asPurchase: Boolean, val asRefund: Boolean)

    /**
     * Whether writing [updated] over [stored] would break the money back linked to it: a
     * linked purchase stays money out, unsplit and off loans, in its currency, at least what
     * came back for it; a linked refund stays plain money in, in its currency, at least its
     * linked part, and moves no budget itself (its link already takes it off the purchase).
     * [linked] says which sides have links to live rows: a link to a row in the trash blocks
     * no edit, and restoring that row drops the link if it no longer fits
     * ([com.pennywiseai.tracker.data.database.dao.RefundLinkDao.dropBrokenLinks]). The amounts
     * are the live totals, as a deleted row's link takes nothing. The detail screen
     * refuses such an edit ("Unlink it first").
     */
    fun editBreaksLinks(stored: TransactionEntity, updated: TransactionEntity, linked: LinkSides): Boolean {
        val currencyChanged = !stored.currency.equals(updated.currency, ignoreCase = true)
        if (linked.asPurchase) {
            val back = stored.refundedTotal ?: Decimals.ZERO
            if (currencyChanged || !holdsAsPurchase(updated) || updated.amount < back) return true
        }
        if (linked.asRefund) {
            val given = stored.refundLinkedTotal ?: Decimals.ZERO
            if (currencyChanged || !holdsAsRefund(updated) || updated.amount < given || updated.budgetImpactType != null) return true
        }
        return false
    }

    /**
     * Shares [left] out over [items] in order: each takes the smaller of its own capacity and
     * what's still left, and nothing is taken once [left] runs out. Items that would take
     * nothing are left out. The picker sheet fills a purchase this way, in the order the user
     * ticks; the 75→76 migration and old-backup restores share a payment over the expenses it
     * paid back, oldest first.
     */
    fun <K> fill(left: Decimal, items: List<Pair<K, Decimal>>): List<Pair<K, Decimal>> {
        var remaining = left.max(Decimals.ZERO)
        return buildList {
            for ((key, capacity) in items) {
                if (remaining.signum() <= 0) break
                val take = capacity.min(remaining)
                if (take.signum() <= 0) continue
                add(key to take)
                remaining -= take
            }
        }
    }
}
