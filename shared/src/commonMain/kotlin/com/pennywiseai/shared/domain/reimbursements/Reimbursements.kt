package com.pennywiseai.shared.domain.reimbursements

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.domain.money.CurrencyTotal
import com.pennywiseai.shared.domain.money.MoneyTotals

/**
 * Reimbursable expenses: money paid out that someone, often an employer, pays back (Android #1389).
 *
 * - A row is [PENDING] until it is paid back and [REIMBURSED] after. It is a label only: the
 *   row counts in spending, budgets and balances exactly as before, whatever its status, and
 *   marking it paid adds no income (the money that came back is its own transaction, if the
 *   user records it).
 * - Only money out can be one: an expense or card spend ([canCarry]). A transfer between the
 *   user's own accounts is neither, and neither is income.
 * - What is still owed is a figure per currency, never added across them ([pending]).
 */
object Reimbursements {
    const val PENDING = "PENDING"
    const val REIMBURSED = "REIMBURSED"

    /** Whether a row of [transactionType] can be a reimbursable expense: money out that isn't a transfer. */
    fun canCarry(transactionType: String): Boolean = transactionType == "EXPENSE" || transactionType == "CREDIT"

    /** [status] as stored: [PENDING], [REIMBURSED], or null for anything else (no status, or one this build doesn't know). */
    fun parse(status: String?): String? = status?.trim()?.uppercase()?.takeIf { it == PENDING || it == REIMBURSED }

    /** Whether [row] can be marked reimbursable: money out that isn't one already. */
    fun canMark(row: SharedRecentTransactionItem): Boolean =
        row.reimbursementStatus == null && row.transferPairId == null && canCarry(row.transactionType)

    /** The rows of [rows] a "mark all as reimbursable" would mark: exactly those [canMark] accepts. */
    fun markable(rows: List<SharedRecentTransactionItem>): List<SharedRecentTransactionItem> = rows.filter(::canMark)

    /** What is still waiting to be paid back, one line per currency, by currency code. */
    fun pending(rows: List<SharedRecentTransactionItem>): List<CurrencyTotal> =
        MoneyTotals.transactionTotals(rows.filter { it.reimbursementStatus == PENDING }).sortedBy { it.currency }
}
