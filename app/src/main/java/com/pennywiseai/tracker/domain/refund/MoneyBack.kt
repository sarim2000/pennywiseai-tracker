package com.pennywiseai.tracker.domain.refund

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal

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
    fun leftOn(purchase: TransactionEntity): BigDecimal =
        (purchase.amount - (purchase.refundedTotal ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)

    /** What of [refund] isn't linked yet: its amount less its live links, never below 0. */
    fun freeOn(refund: TransactionEntity): BigDecimal =
        (refund.amount - (refund.refundLinkedTotal ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)

    /**
     * Whether [txn] can take money back, as far as the row itself says: a live spend that
     * isn't split with people or linked to a loan (only part of it counts as yours there,
     * so a full refund would take off more than was counted). Goal links need the database:
     * the repository checks those.
     */
    fun canBePurchase(txn: TransactionEntity): Boolean =
        !txn.isDeleted && txn.loanId == null && txn.lentSharesTotal == null &&
            (txn.transactionType == TransactionType.EXPENSE || txn.transactionType == TransactionType.CREDIT)

    /**
     * The budget month [date] falls in, start and end inclusive, for a budget cycle that
     * starts on [cycleStartDay] (1 = calendar months). Money back comes off the spending of
     * the purchase's budget month, so the link sheet names that one.
     */
    fun budgetMonthOf(date: java.time.LocalDate, cycleStartDay: Int): Pair<java.time.LocalDate, java.time.LocalDate> =
        com.pennywiseai.tracker.domain.model.BudgetCycle.currentCycle(date, cycleStartDay)

    /**
     * Whether [purchase] counts in any spending total, so money back has something to come
     * off: not a card purchase while card spend isn't counted as an expense
     * ([countCreditAsExpense], #705), and not on an account in [ignoredAccounts]. Excluded
     * from analytics still counts here: it and its money back both count 0 (#1525 plan).
     */
    fun countsInTotals(purchase: TransactionEntity, countCreditAsExpense: Boolean, ignoredAccounts: Set<String>): Boolean =
        uncountedReason(purchase, countCreditAsExpense, ignoredAccounts) == null

    /** Why [purchase] counts in no spending total, or null when it counts. See [countsInTotals]. */
    fun uncountedReason(purchase: TransactionEntity, countCreditAsExpense: Boolean, ignoredAccounts: Set<String>): Uncounted? = when {
        com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore.isIgnored(ignoredAccounts, purchase.bankName, purchase.accountNumber) ->
            Uncounted.IGNORED_ACCOUNT
        purchase.transactionType == TransactionType.CREDIT && !countCreditAsExpense -> Uncounted.CARD_SPEND_NOT_COUNTED
        else -> null
    }

    /** Why a purchase counts nowhere, so money back has nothing to come off. */
    enum class Uncounted { CARD_SPEND_NOT_COUNTED, IGNORED_ACCOUNT }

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
            val back = stored.refundedTotal ?: BigDecimal.ZERO
            if (currencyChanged || !holdsAsPurchase(updated) || updated.amount < back) return true
        }
        if (linked.asRefund) {
            val given = stored.refundLinkedTotal ?: BigDecimal.ZERO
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
    fun <K> fill(left: BigDecimal, items: List<Pair<K, BigDecimal>>): List<Pair<K, BigDecimal>> {
        var remaining = left.max(BigDecimal.ZERO)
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
