package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import java.math.BigDecimal
import java.time.LocalDate

enum class NetWorthGroup { ASSETS, INVESTMENTS, CARDS, LOANS }

/** Which part of net worth [account] counts in: a liability is taken off, the rest is held. */
val AccountBalanceEntity.netWorthGroup: NetWorthGroup
    get() = when {
        isLoan -> NetWorthGroup.LOANS
        isCreditCard -> NetWorthGroup.CARDS
        isInvestment -> NetWorthGroup.INVESTMENTS
        else -> NetWorthGroup.ASSETS
    }

/** One currency's net worth: what's held minus everything owed on cards and loan accounts. */
data class NetWorthTotal(
    val currency: String,
    val assets: BigDecimal,
    /** The full outstanding on cards, billed and not yet billed. */
    val cards: BigDecimal,
    val loans: BigDecimal,
    /** What investment accounts are worth now (#1799). */
    val investments: BigDecimal = BigDecimal.ZERO,
) {
    val net: BigDecimal get() = assets + investments - cards - loans
}

/** Net worth at the end of [date]. */
data class NetWorthDay(val date: LocalDate, val total: NetWorthTotal)

object NetWorth {
    /**
     * One total per currency, never summed across, the currency with most accounts
     * first. A liability's balance is what's owed ([AccountBalanceEntity.isLiability]),
     * so it is taken off; goals aren't assets and aren't here at all.
     */
    fun totals(accounts: List<AccountBalanceEntity>): List<NetWorthTotal> =
        accounts.groupBy { it.currency }.map { (currency, held) ->
            fun sum(group: NetWorthGroup) =
                held.filter { it.netWorthGroup == group }.fold(BigDecimal.ZERO) { total, it -> total + it.balance }
            NetWorthTotal(
                currency = currency,
                assets = sum(NetWorthGroup.ASSETS),
                cards = sum(NetWorthGroup.CARDS),
                loans = sum(NetWorthGroup.LOANS),
                investments = sum(NetWorthGroup.INVESTMENTS),
            )
        }.sortedByDescending { total -> accounts.count { it.currency == total.currency } }

    /**
     * Net worth per currency on each day any of [accounts] has a row in [rows]: each account at its
     * newest balance by the end of that day, counted as [totals] counts it, so the last day is the
     * headline. [accounts] is [netWorthAccounts]' answer; other accounts' rows are left out, and an
     * account counts in its own currency and group, whatever an older row says. A currency with
     * fewer than two days has no history.
     */
    fun history(rows: List<AccountBalanceEntity>, accounts: List<AccountBalanceEntity>): Map<String, List<NetWorthDay>> {
        val byKey = accounts.associateBy { it.bankName to it.accountLast4 }
        val rowsByAccount = rows
            .filter { (it.bankName to it.accountLast4) in byKey }
            // Oldest first; of rows sharing a timestamp, the higher id is the later, as [netWorthAccounts] picks.
            .sortedWith(compareBy<AccountBalanceEntity> { it.timestamp }.thenBy { it.id })
            .groupBy { it.bankName to it.accountLast4 }
        return accounts.groupBy { it.currency }.mapValues { (_, held) ->
            val histories = held.mapNotNull { account ->
                rowsByAccount[account.bankName to account.accountLast4]?.let { account to it }
            }
            val days = histories.flatMap { (_, history) -> history.map { it.timestamp.toLocalDate() } }.distinct().sorted()
            if (days.size < 2) return@mapValues emptyList()
            // Before its first row an account counts at its first known balance (carried backward),
            // so the day the app first sees an account isn't drawn as a jump in wealth.
            val first = histories.map { (_, history) -> history.last { it.timestamp == history.first().timestamp } }
            val next = IntArray(histories.size)
            days.map { day ->
                val onDay = histories.mapIndexed { i, (account, history) ->
                    while (next[i] < history.size && !history[next[i]].timestamp.toLocalDate().isAfter(day)) next[i]++
                    account.copy(balance = if (next[i] == 0) first[i].balance else history[next[i] - 1].balance)
                }
                NetWorthDay(day, totals(onDay).single())
            }
        }.filterValues { it.isNotEmpty() }
    }
}
