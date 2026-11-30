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
 * row in the period, whatever its type; [spendRows] and [incomeRows] are the ones behind
 * [spent] and [income], for drilldowns and for converting into one currency.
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
 * - Income is INCOME.
 * - TRANSFER moves money between the user's own accounts and INVESTMENT is its own
 *   thing: neither is spend nor income.
 */
object PeriodSpending {

    fun isSpend(transactionType: String): Boolean = transactionType == "EXPENSE"

    fun isIncome(transactionType: String): Boolean = transactionType == "INCOME"

    /** Card spend, which only Analytics' "Spending" view adds to [isSpend]. */
    fun isCardSpend(transactionType: String): Boolean = transactionType == "CREDIT"

    /** The totals of the rows of [rows] that fall in [period]. */
    fun totals(rows: List<SharedRecentTransactionItem>, period: SpendingPeriod): PeriodTotals =
        totals(rows.filter { period.contains(it.occurredAtEpochMillis) })

    /** The totals of [rows], already narrowed to a period (or a filter) by the caller. */
    fun totals(rows: List<SharedRecentTransactionItem>): PeriodTotals {
        val spendRows = rows.filter { isSpend(it.transactionType) }
        val incomeRows = rows.filter { isIncome(it.transactionType) }
        val spent = MoneyTotals.transactionTotals(spendRows)
        val income = MoneyTotals.transactionTotals(incomeRows)
        return PeriodTotals(rows, spendRows, incomeRows, spent, income, MoneyTotals.netTotals(income, spent))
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
        accountLast4 = accountLast4
    )
