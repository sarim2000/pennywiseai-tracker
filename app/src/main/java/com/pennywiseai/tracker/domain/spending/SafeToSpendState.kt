package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.ledger.resolvedCurrency
import com.pennywiseai.tracker.data.repository.BudgetOverallSummary
import com.pennywiseai.tracker.domain.model.isCashOrWallet
import com.pennywiseai.tracker.utils.Money
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Each account carrying its real currency: an SMS-tracked foreign account can still store the
 * INR default. Home resolves once where balances enter, so nothing after it reads the stored value.
 */
internal fun withResolvedCurrency(accounts: List<AccountBalanceEntity>): List<AccountBalanceEntity> =
    accounts.map { account ->
        val currency = account.resolvedCurrency
        if (currency == account.currency) account else account.copy(currency = currency)
    }

/**
 * Accounts that make up Home's spendable "bank" total: not credit cards or loan
 * accounts (their balance is owed, #792), not investments (#1799), and not zero-balance accounts.
 */
internal fun spendableAccounts(balances: List<AccountBalanceEntity>): List<AccountBalanceEntity> =
    balances.filter { !it.isLiability && !it.isInvestment && it.balance != BigDecimal.ZERO }

/** Pref key for an account in the Safe to spend selection. */
internal fun safeToSpendKey(account: AccountBalanceEntity) = "${account.bankName}_${account.accountLast4}"

/**
 * Cash or a mobile wallet below zero: money can't really go negative there, so it's a
 * tracking gap, not debt, and stays out of Safe to spend. An overdrawn bank account
 * is real debt and still counts.
 */
internal fun isUncountedNegative(account: AccountBalanceEntity): Boolean =
    account.balance.signum() < 0 && account.isCashOrWallet

/** The accounts Safe to spend adds up: not left out by the user, not [isUncountedNegative]. */
internal fun countedInSafeToSpend(accounts: List<AccountBalanceEntity>, excluded: Set<String>) =
    accounts.filter { safeToSpendKey(it) !in excluded && !isUncountedNegative(it) }

/**
 * What's left in the overall budget for Safe to spend: a spending limit that tracks
 * all expenses (from every account) and runs today, with its "remaining" exactly as the Home budget card
 * shows it. Several such budgets (say weekly and monthly): the tightest one wins.
 */
internal fun BudgetOverallSummary.safeToSpendCap(today: LocalDate): Money? =
    groups.filter {
        it.coversAllSpending && it.group.budget.groupType == BudgetGroupType.LIMIT &&
            it.windowDays > 0 && !today.isBefore(it.windowStart) && !today.isAfter(it.windowEnd)
    }.minOfOrNull { it.remaining }?.let { Money(it, currency) }

data class SafeToSpendState(
    /** The headline figure, in the display (unified) or selected currency. */
    val primary: SafeToSpend,
    /** Figures in other currencies, never added to [primary]. */
    val others: List<SafeToSpend>,
    val periodEnd: LocalDate,
    /** Every visible spendable account, each in its own currency. */
    val accounts: List<AccountBalanceEntity>,
    val excludedKeys: Set<String>,
    /** Bills due today..[periodEnd] and overdue card bills, each in its own currency. */
    val bills: List<Bill>,
    /** Cards whose bill Safe to spend can't set aside yet: their due day or amount is missing. */
    val cardsNeedingBill: List<AccountBalanceEntity> = emptyList(),
)

/**
 * Safe to spend from its inputs, as Home and the Safe to spend widget both show it: the
 * [accounts] counted, less [subscriptions] and card bills due by [periodEnd], capped at
 * [budgetLeft]. With [unified] on, amounts are converted to [primaryCurrency] first and one
 * with no rate keeps its own currency. Null when there is no account to count.
 */
internal suspend fun safeToSpendState(
    accounts: List<AccountBalanceEntity>,
    subscriptions: List<SubscriptionEntity>,
    cards: List<CardBillStatus>,
    excluded: Set<String>,
    periodEnd: LocalDate,
    today: LocalDate,
    budgetLeft: Money?,
    primaryCurrency: String,
    unified: Boolean,
    /** `CurrencyConversionService.convertAmountOrNull`: null when the pair has no rate. */
    convert: suspend (amount: BigDecimal, from: String, to: String) -> BigDecimal?,
): SafeToSpendState? {
    if (accounts.isEmpty()) return null
    suspend fun Money.forTotal(): Money =
        if (!unified || currency == primaryCurrency) this
        else convert(amount, currency, primaryCurrency)?.let { Money(it, primaryCurrency) } ?: this // no rate: keep it apart (#670)
    // The whole unpaid bill: card purchases never touched the bank balance, so all of
    // it still leaves the bank, whatever this cycle's spending already counts.
    val cardBills = cards.mapNotNull { status ->
        status.bill?.let { Bill(it.label, Money(it.remaining, it.currency), it.dueDate, source = BillSource.Card(it.bankName, it.accountLast4)) }
    }
    val bills = SafeToSpend.billsInWindow(SafeToSpend.billsFrom(subscriptions) + cardBills, today, periodEnd)
    val results = SafeToSpend.calculate(
        balances = countedInSafeToSpend(accounts, excluded).map { Money(it.balance, it.currency).forTotal() },
        bills = bills.map { it.copy(amount = it.amount.forTotal()) },
        today = today,
        periodEnd = periodEnd,
        budgetLeft = budgetLeft,
    )
    val primary = results.firstOrNull { it.currency == primaryCurrency }
        ?: SafeToSpend.calculate(listOf(Money.zero(primaryCurrency)), emptyList(), today, periodEnd).single()
    return SafeToSpendState(
        primary, results - primary, periodEnd, accounts, excluded, bills,
        cardsNeedingBill = cards.filter { it.needsBill }.map { it.card },
    )
}
