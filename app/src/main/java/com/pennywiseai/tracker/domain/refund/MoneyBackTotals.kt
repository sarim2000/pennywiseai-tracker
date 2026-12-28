package com.pennywiseai.tracker.domain.refund

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MoneyBack
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.domain.model.BudgetCycle
import java.time.LocalDate

/** Where money back ([com.pennywiseai.tracker.data.database.rules.MoneyBack]) shows in the app's totals. */
object MoneyBackTotals {
    /**
     * The budget month [date] falls in, start and end inclusive, for a budget cycle that
     * starts on [cycleStartDay] (1 = calendar months). Money back comes off the spending of
     * the purchase's budget month, so the link sheet names that one.
     */
    fun budgetMonthOf(date: LocalDate, cycleStartDay: Int): Pair<LocalDate, LocalDate> =
        BudgetCycle.currentCycle(date, cycleStartDay)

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
        IgnoredAccountsStore.isIgnored(ignoredAccounts, purchase.bankName, purchase.accountNumber) ->
            Uncounted.IGNORED_ACCOUNT
        purchase.transactionType == TransactionType.CREDIT && !countCreditAsExpense -> Uncounted.CARD_SPEND_NOT_COUNTED
        else -> null
    }

    /** Why a purchase counts nowhere, so money back has nothing to come off. */
    enum class Uncounted { CARD_SPEND_NOT_COUNTED, IGNORED_ACCOUNT }
}
