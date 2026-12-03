package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedRecentTransactionItem
import com.pennywiseai.shared.data.model.SharedTransaction

/**
 * A span of time, [startEpochMillis] up to but not including [endEpochMillis]: a month
 * ends where the next one starts, so a row at that instant is counted once. The caller
 * picks it (iOS uses the device calendar); nothing here assumes a zone or a calendar.
 */
data class SpendingPeriod(val startEpochMillis: Long, val endEpochMillis: Long) {
    fun contains(epochMillis: Long): Boolean = epochMillis >= startEpochMillis && epochMillis < endEpochMillis
}

/**
 * One period's money, a figure per currency (never added across them). [rows] is every
 * row in the period the figures count, whatever its type (rows left out of analytics are
 * not in it); [spendRows] and [incomeRows] are the ones behind [spent] and [income], for
 * drilldowns and for converting into one currency. A refund is in [spendRows] and counts
 * negative there ([PeriodSpending.spendMinor]), so [spent] is signed: a period whose
 * refunds beat its spending shows a negative spend, and spent, category lines and net
 * always add up.
 */
data class PeriodTotals(
    val rows: List<SharedRecentTransactionItem>,
    val spendRows: List<SharedRecentTransactionItem>,
    val incomeRows: List<SharedRecentTransactionItem>,
    val spent: List<CurrencyTotal>,
    val income: List<CurrencyTotal>,
    val net: List<CurrencyTotal>,
)

/** [PeriodTotals] in one currency; each side keeps its own unconverted lines. */
data class ConvertedPeriodTotals(
    val spent: ConvertedTotal,
    val income: ConvertedTotal,
    val net: ConvertedTotal,
)

/**
 * What counts as spending and income: the one rule behind Home, budgets, Analytics, the
 * Transactions totals and the chat's answers, so they show the same figure for the same
 * period (Android: `PeriodTotals.breakdownByCurrency`).
 *
 * - Spend is EXPENSE. CREDIT (card spend) is not: Android counts it only when the user
 *   turns on "count card spend as expense", and iOS has no such setting. Analytics'
 *   "Spending" view adds it on purpose ([isCardSpend]).
 * - Income is INCOME, except a refund.
 * - A refund (INCOME marked as one; Android's INCOME + DEDUCT_SPENT) gives back an earlier
 *   expense: it is not income, and it comes off spending once, in its own category. So a
 *   20 JOD refund lowers spend by 20 and raises net by 20, never 40.
 * - A row excluded from analytics counts nowhere: it stays in the history and in its
 *   account's balance only.
 * - TRANSFER moves money between the user's own accounts and INVESTMENT is its own
 *   thing: neither is spend nor income. A transfer saved as two legs (one per account,
 *   sharing a pair id) is still no spend and no income, so it counts once: as nothing.
 * - Savings-goal contributions and loan payments are not transactions, so nothing here sees
 *   them: getting 20 back on a loan is not income, and paying one back is not spending.
 */
object PeriodSpending {

    fun isSpend(transactionType: String): Boolean = transactionType == "EXPENSE"

    fun isIncome(transactionType: String): Boolean = transactionType == "INCOME"

    /** Card spend, which only Analytics' "Spending" view adds to [isSpend]. */
    fun isCardSpend(transactionType: String): Boolean = transactionType == "CREDIT"

    /** A refund: only an INCOME row can be one. */
    fun isRefund(row: SharedRecentTransactionItem): Boolean = row.isRefund && isIncome(row.transactionType)

    /** Whether [row] counts in any figure at all. */
    fun counts(row: SharedRecentTransactionItem): Boolean = !row.excludedFromAnalytics

    /**
     * What [row] adds to spending: its amount for an expense (and for card spend when
     * [includeCardSpend]), minus its amount for a refund, null for a row spending leaves out.
     */
    fun spendMinor(row: SharedRecentTransactionItem, includeCardSpend: Boolean = false): Long? = when {
        !counts(row) -> null
        isRefund(row) -> -row.amountMinor
        isSpend(row.transactionType) ->
            if (row.billShareMinor > 0) BillShareRules.personalSpend(row.amountMinor, row.billShareMinor) else row.amountMinor
        includeCardSpend && isCardSpend(row.transactionType) -> row.amountMinor
        else -> null
    }

    /** Personal income, after the portion explicitly linked to a shared bill is repaid. */
    fun incomeMinor(row: SharedRecentTransactionItem): Long? {
        if (!counts(row) || !isIncome(row.transactionType) || isRefund(row)) return null
        if (row.billRepaymentMinor <= 0) return row.amountMinor
        return BillShareRules.personalSpend(row.amountMinor, row.billRepaymentMinor).takeIf { it > 0 }
    }

    fun countsAsIncome(row: SharedRecentTransactionItem): Boolean = incomeMinor(row) != null

    /**
     * [rows] as category figures count them: a split row becomes one row per part, each with its
     * part's category and amount (and everything else, type and refund included, from the row).
     * The parts add up to the row's amount, so totals over these equal totals over [rows]; only
     * figures by category (Analytics, budgets, the chat, a list filtered to a category) need them.
     */
    fun categoryRows(rows: List<SharedRecentTransactionItem>): List<SharedRecentTransactionItem> =
        rows.flatMap { row ->
            if (row.splits.isEmpty()) {
                listOf(row)
            } else {
                row.splits.map { row.copy(category = it.category, amountMinor = it.amountMinor, splits = emptyList()) }
            }
        }

    /** The totals of the rows of [rows] that fall in [period]. */
    fun totals(rows: List<SharedRecentTransactionItem>, period: SpendingPeriod): PeriodTotals =
        totals(rows.filter { period.contains(it.occurredAtEpochMillis) })

    /** The totals of [rows], already narrowed to a period (or a filter) by the caller. */
    fun totals(rows: List<SharedRecentTransactionItem>): PeriodTotals {
        val counted = rows.filter(::counts)
        val spendRows = counted.filter { spendMinor(it) != null }
        val incomeRows = counted.filter(::countsAsIncome)
        val spent = MoneyTotals.spendTotals(spendRows)
        val income = MoneyTotals.incomeTotals(incomeRows)
        return PeriodTotals(counted, spendRows, incomeRows, spent, income, MoneyTotals.netTotals(income, spent))
    }
}

/** The row as the screens and [PeriodSpending] see it. */
internal fun SharedTransaction.toItem(): SharedRecentTransactionItem =
    SharedRecentTransactionItem(
        transactionId = id,
        merchantName = merchantName,
        category = category,
        amountMinor = amountMinor,
        currency = currency,
        transactionType = transactionType.name,
        occurredAtEpochMillis = occurredAtEpochMillis,
        note = note,
        bankName = bankName,
        accountLast4 = accountLast4,
        isRefund = isRefund,
        excludedFromAnalytics = excludedFromAnalytics,
        splits = splits,
        transferPairId = transferPairId,
        isTransferIn = isTransferIn,
        reimbursementStatus = reimbursementStatus,
        billShareMinor = billShareMinor,
        billRepaymentMinor = billRepaymentMinor
    )
