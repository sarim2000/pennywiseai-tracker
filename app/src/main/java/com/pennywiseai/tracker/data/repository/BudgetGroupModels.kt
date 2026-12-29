package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.data.database.entity.isCardBill
import com.pennywiseai.tracker.domain.model.BudgetScopeName
import com.pennywiseai.tracker.domain.model.BudgetScopes
import com.pennywiseai.tracker.domain.spending.PayeeHistory
import java.math.BigDecimal
import java.time.LocalDate

/**
 * One bucket a budget group tracks when creating/updating it. A category bucket
 * has `matchType == null` and is matched by [name] against transaction category;
 * a type bucket sets [matchType] to a `TransactionType.name` (e.g. "INVESTMENT")
 * and is matched by transaction type, with [name] used only as the display label.
 */
data class BudgetBucketInput(
    val name: String,
    val amount: BigDecimal,
    val matchType: String? = null
)

data class BudgetCategorySpending(
    val categoryName: String,
    val budgetAmount: BigDecimal,
    val actualAmount: BigDecimal,
    val percentageUsed: Float,
    val dailySpend: BigDecimal
)

/**
 * A historical window within the selected month for a Weekly budget.
 * Drives the per-week sub-list inside the expanded BudgetCard, and the
 * per-window list on the Budget History screen.
 *
 * [capDate] is the "as of" date the spend was summed up to:
 *  - For the current month: `today` if the window contains today (live),
 *    or the page's `monthEnd` for older / future weeks in the same
 *    month (frozen at month end).
 *  - For a historical month: the page's `monthEnd` for every window.
 *  Budget History also caps it at the window's own end, so a cycle that
 *  already ended shows the day it ended.
 *
 * [isLive] is true when the cap date is `today` and the window still has
 * days left to accumulate spend — the card uses it to show a "Live"
 * badge instead of "Frozen at …".
 *
 * The spend figures are already in the *display* currency — the repo /
 * viewmodel convert per-window before producing the list, so the
 * card can render the amounts as-is.
 */
data class PastWindowSpending(
    val window: BudgetWindow,
    val spent: BigDecimal,
    val capDate: LocalDate = window.end,
    val isLive: Boolean = false,
    /** Carried into this window from the one before, when rollover is on (Budget History only). */
    val carry: BudgetCarry? = null
)

/**
 * Per-category breakdown for a single window of a budget, shown in the
 * Budget History screen's "View breakdown" bottom sheet. Same shape as
 * the Budget Groups page's per-card category list, but scoped to one
 * window (one week for Weekly, one cycle for Monthly, the literal range
 * for One-time). Currency is whatever the viewmodel passed in.
 */
data class WindowBreakdown(
    val window: BudgetWindow,
    val categorySpending: List<BudgetCategorySpending>,
    val totalBudget: BigDecimal,
    val totalActual: BigDecimal,
    val isTrackingAll: Boolean = false,
    /** Rollover: what this window carried in, already in [totalBudget]; null when it carries nothing. */
    val carry: BudgetCarry? = null
) {
    /** A limit is set, even if rollover carried [totalBudget] down to 0. */
    val hasLimit: Boolean get() = (totalBudget - (carry?.amount?.amount ?: BigDecimal.ZERO)).signum() > 0
}

data class BudgetGroupSpending(
    val group: BudgetWithCategories,
    val categorySpending: List<BudgetCategorySpending>,
    val totalBudget: BigDecimal,
    val totalActual: BigDecimal,
    val remaining: BigDecimal,
    val percentageUsed: Float,
    val dailyAllowance: BigDecimal,
    val daysRemaining: Int,
    val daysElapsed: Int,
    val isTrackingAllExpenses: Boolean = false,
    val dailyCumulativeSpending: List<BigDecimal> = emptyList(),
    val dailyBudgetPace: List<BigDecimal> = emptyList(),
    /**
     * The window the card is rendering for this budget. For the current
     * month this is the [windowsForMonth] window that contains today.
     * For a historical month this is the most-recent window in the
     * list, intersected with the month bounds.
     */
    val windowStart: LocalDate = LocalDate.now(),
    val windowEnd: LocalDate = LocalDate.now(),
    val windowDays: Int = 0,
    val periodType: BudgetPeriodType = BudgetPeriodType.MONTHLY,
    /**
     * Older windows in the selected month, with their spend. Populated
     * for Weekly budgets (one entry per older week in the month) so the
     * expanded card can show the per-week sub-list. Each entry carries a
     * [PastWindowSpending.capDate] so the UI can label it "Live" or
     * "Frozen at …".
     */
    val previousWindows: List<PastWindowSpending> = emptyList(),
    /**
     * "As of" date the displayed window's spend was summed up to.
     * For the current month: `today` if the displayed window is the
     * current week; the page's month end otherwise. For a historical
     * month: the page's month end. Default matches the displayed
     * window's end so older callers stay valid.
     */
    val displayedCapDate: LocalDate = LocalDate.now(),
    /**
     * True when the displayed window is the current week in the current
     * month and its cap is `today` (live, still accumulating).
     */
    val displayedIsLive: Boolean = false,
    /**
     * Rollover: what last period left (or overspent) that [totalBudget] already
     * includes, so the budget's own limit is `totalBudget − carry`. Zero when
     * rollover is off. [carryGap]: last period couldn't all be counted, so nothing carried.
     */
    val carry: BigDecimal = BigDecimal.ZERO,
    val carryGap: CarryGap? = null,
    /**
     * Some spending this budget counts in the displayed window was left out of
     * [totalActual], so [remaining] reads high: it had no exchange rate (unified
     * mode, #670) or isn't in the base currency (otherwise; only set when
     * [BudgetSummaryProvider.summary] is asked to flag it).
     */
    val hasUnconvertedSpend: Boolean = false,
    /** What a budget limited to some accounts or one profile covers; null when it covers everything. */
    val scopeName: BudgetScopeName? = null,
    /** The part of [totalActual] that won't repeat this period ([budgetOneOffs]): a forecast counts it once. */
    val oneOffSpend: BigDecimal = BigDecimal.ZERO
) {
    /** Stands for all of the user's spending: no categories, and not limited to some accounts or a profile. */
    val coversAllSpending: Boolean get() = isTrackingAllExpenses && !group.budget.scope.isLimited

    val carryIncomplete: Boolean get() = carryGap != null

    /** The budget's own limit, before rollover's [carry]. */
    val baseBudget: BigDecimal get() = totalBudget - carry

    /**
     * There's a limit to measure against. Rollover can carry a real limit down to
     * exactly 0: that limit is used up, not missing, so check this, not [totalBudget].
     */
    val hasLimit: Boolean get() = baseBudget.signum() > 0
}

data class BudgetOverallSummary(
    val groups: List<BudgetGroupSpending>,
    val totalIncome: BigDecimal,
    val totalLimitBudget: BigDecimal,
    val totalLimitSpent: BigDecimal,
    val totalTargetGoal: BigDecimal,
    val totalTargetActual: BigDecimal,
    val totalExpectedBudget: BigDecimal,
    val totalExpectedActual: BigDecimal,
    val netSavings: BigDecimal,
    val savingsRate: Float,
    val dailyAllowance: BigDecimal,
    val daysRemaining: Int,
    val currency: String,
    /**
     * The display window for the *whole page* — the window the month
     * selector is showing. For the current month this matches
     * `resolveBudgetWindow(_, today, _)`; for a historical month it's
     * the (clipped) cycle for Monthly budgets or the first/only window
     * for the page's date range. Drives the page-level "X days left"
     * / daily-allowance summary.
     */
    val pageWindow: BudgetWindow = BudgetWindow(LocalDate.now(), LocalDate.now(), 1)
)

/**
 * The rows [group] counts: the one place its accounts or profile are applied, and where a budget
 * for all spending leaves out a card's bill it already counts by its purchases (#1888). One
 * with categories keeps it: the user may be budgeting for that very category.
 */
internal fun List<TransactionWithSplits>.countedBy(group: BudgetWithCategories, scopes: BudgetScopes): List<TransactionWithSplits> {
    val scope = group.budget.scope
    val counts = scopes.matcher(scope)
    val rows = if (scope.isLimited) filter { counts(it.transaction) } else this
    if (group.categories.isNotEmpty()) return rows
    // A budget for the bank account alone doesn't see the card's purchases, so it keeps the bill.
    return rows.filterNot { (tx, splits) -> tx.isCardBill && splits.isEmpty() && !tx.countsCardBill && counts(tx.asPurchaseOnPaidCard()) }
}

private fun TransactionEntity.asPurchaseOnPaidCard(): TransactionEntity = copy(
    bankName = paysCard?.substringBeforeLast('_'), accountNumber = paysCard?.substringAfterLast('_'),
    transactionType = TransactionType.CREDIT, profileId = null
)

/**
 * Per-budget, per-window spend breakdown for the unified-currency path.
 * Keyed on (budgetId, windowStart) — the viewmodel picks the right entry
 * for each budget's displayed window and for each `previousWindows`
 * entry in the historical Weekly sub-list.
 */
data class WindowSpending(
    val budgetId: Long,
    val window: BudgetWindow,
    val transactions: List<TransactionWithSplits>
)

data class BudgetGroupSpendingRaw(
    val budgetsWithCategories: List<BudgetWithCategories>,
    val windowedSpend: List<WindowSpending>,
    val daysElapsed: Int,
    val daysRemaining: Int,
    val today: LocalDate,
    val globalStartDay: Int,
    val isCurrentMonth: Boolean,
    /**
     * Transactions in the cycle that ended *just before* the current one
     * (the "vs last cycle" comparison for the home card / widget).
     * Empty for historical months and for non-Monthly budgets. Stays in
     * its native currency — the viewmodel converts per-transaction
     * before aggregating.
     */
    val prevCycleTransactions: List<TransactionWithSplits> = emptyList(),
    /**
     * Legacy: flat list of all transactions in the displayed windows for
     * the current month. Kept for the home / widget which still build
     * the per-category breakdown in the viewmodel. Empty by default; the
     * repo populates it for the unified path so the home carousel can
     * show per-category spend without re-querying.
     */
    val allTransactions: List<TransactionWithSplits> = emptyList(),
    /**
     * The per-budget *current* window (the budget's own cycle for the
     * current month, the most-recent window in the list for a historical
     * month). Keyed by budget id. Replaces the previous single
     * `displayedWindow` / `daysRemaining` shape so each budget card on
     * the home can use its own cycle for "X days remaining" — including
     * a Weekly budget straddling a month boundary, where the same
     * window shows in both June and July views.
     */
    val currentWindows: Map<Long, BudgetWindow> = emptyMap(),
    /**
     * Rollover: for each budget that carries into its current window, the
     * transactions (every currency) of the period it carries from. Pass to
     * [budgetCarry] with [parentOf].
     */
    val carrySources: Map<Long, List<TransactionWithSplits>> = emptyMap(),
    /** Sub-category → parent name, for [budgetSpend]: live totals and [budgetCarry] alike. */
    val parentOf: Map<String, String> = emptyMap(),
    /** For [countedBy]: [allTransactions] and [prevCycleTransactions] hold every account's rows. */
    val scopes: BudgetScopes = BudgetScopes(),
    /** Every row read, reaching [PayeeHistory.DAYS] back from each current window. */
    val readTransactions: List<TransactionWithSplits> = emptyList()
) {
    /** How [group]'s accounts paid its payees the month before its current window. */
    fun payeeHistory(group: BudgetWithCategories): PayeeHistory = currentWindows[group.budget.id]
        ?.let { PayeeHistory.before(it.start, readTransactions.countedBy(group, scopes).map { row -> row.transaction }) } ?: PayeeHistory.EMPTY

    /**
     * The transactions in [budgetId]'s current window as the Budgets screen counts
     * them (up to today), or null without one.
     */
    fun currentWindowTransactions(budgetId: Long): List<TransactionWithSplits>? =
        currentWindows[budgetId]?.let { window ->
            windowedSpend.firstOrNull { it.budgetId == budgetId && it.window == window }?.transactions
        }

    /** What [group] carries into its current window, in [currency]; see [budgetCarry]. */
    suspend fun carryFor(
        group: BudgetWithCategories,
        currency: String,
        baseCurrency: String,
        convert: suspend (fromCurrency: String, amount: BigDecimal) -> BigDecimal?
    ): BudgetCarry = budgetCarry(group, carrySources[group.budget.id], currency, baseCurrency, parentOf, convert)
}
