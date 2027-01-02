package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import kotlinx.coroutines.flow.first
import java.time.LocalDate

/**
 * Budgets limited to an account follow it when it's renamed or merged [to] another (bank, last 4),
 * and keep it when it's deleted ([to] null), as its transactions stay filed under it. Call it
 * before the account changes: a debit card is found through its bank's account, so a delete or a
 * change of bank would drop its rows from the budget. Those cards are then named themselves.
 * [merged]: [to] is an account of its own, with its own past spending.
 */
internal suspend fun PennyWiseDatabase.moveScopedBudgets(
    bankName: String,
    accountLast4: String,
    to: Pair<String, String>?,
    merged: Boolean = false
) {
    val old = IgnoredAccountsStore.keyFor(bankName, accountLast4)
    val linkSurvives = to?.first == bankName
    val balances = accountBalanceDao().getAllLatestBalancesOnce()
    val cardKeys = if (linkSurvives) emptySet() else IgnoredAccountsStore.withLinkedCards(
        setOf(old), cardDao().getAllCards().first(), balances
    ) - old
    val target = to?.let { IgnoredAccountsStore.keyFor(it.first, it.second) }
    budgetDao().replaceScopeAccount(old, cardKeys + (target ?: old), mergedInto = target.takeIf { merged })
    // The bills it was paid with name it too (#1888).
    if (target != null) transactionDao().movePaysCard(old, target)
    // So does a loan's EMI (#2027), which pays nothing once the loan is deleted.
    subscriptionDao().moveLoanAccount(old, target)
    // Merged across profiles, past spending leaves one profile's budgets for the other's.
    if (merged) {
        val profiles = balances.filter { IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4) in setOf(old, target) }
            .map { it.profileId }.toSet()
        if (profiles.size > 1) budgetDao().restartProfileRollover(profiles, LocalDate.now())
    }
}
