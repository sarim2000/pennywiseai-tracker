package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.signedAccountSum
import com.pennywiseai.tracker.data.ledger.isManualLedger
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.domain.model.isCashOrWallet
import java.math.BigDecimal
import java.time.LocalDate

enum class NetWorthGroup { ASSETS, CASH, INVESTMENTS, CARDS, LOANS }

/** Which part of net worth [account] counts in: a liability is taken off, the rest is held. */
val AccountBalanceEntity.netWorthGroup: NetWorthGroup
    get() = when {
        isLoan -> NetWorthGroup.LOANS
        isCreditCard -> NetWorthGroup.CARDS
        isInvestment -> NetWorthGroup.INVESTMENTS
        isCashOrWallet -> NetWorthGroup.CASH
        else -> NetWorthGroup.ASSETS
    }

/** One currency's net worth: what's held minus everything owed on cards and loan accounts. */
data class NetWorthTotal(
    val currency: String,
    /** What bank accounts hold; [cash] is apart. */
    val assets: BigDecimal,
    /** The full outstanding on cards, billed and not yet billed. */
    val cards: BigDecimal,
    val loans: BigDecimal,
    /** What investment accounts are worth now (#1799). */
    val investments: BigDecimal = BigDecimal.ZERO,
    /** Cash in hand and wallets. */
    val cash: BigDecimal = BigDecimal.ZERO,
) {
    val net: BigDecimal get() = assets + cash + investments - cards - loans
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
                cash = sum(NetWorthGroup.CASH),
            )
        }.sortedByDescending { total -> accounts.count { it.currency == total.currency } }

    /**
     * Net worth per currency, day by day: each of [accounts] ([netWorthAccounts]' answer) at its
     * balance by the end of the day, counted as [totals] counts it, so the last day is the
     * headline. An account counts in its own currency and group, whatever an older row says.
     *
     * A manual account keeps no daily rows, only an opening and one current row rewritten on
     * every change, so its balance on a day is derived as `AccountBalanceRepository.balanceAsOf`
     * does: today's figure less what [transactions] (live, every account's) moved after that day.
     * Its points are the days those move it, plus [today]. Any other account is its last row by
     * then, opening rows left out as there; before its first row it counts at that row's balance
     * (carried backward), so the day the app first sees an account isn't drawn as a jump in wealth.
     * A currency with fewer than two days has no history.
     */
    fun history(
        rows: List<AccountBalanceEntity>,
        accounts: List<AccountBalanceEntity>,
        transactions: List<TransactionEntity>,
        today: LocalDate,
    ): Map<String, List<NetWorthDay>> {
        // Oldest first; of rows sharing a timestamp, the higher id is the later, as [netWorthAccounts] picks.
        val rowsByAccount = rows
            .sortedWith(compareBy<AccountBalanceEntity> { it.timestamp }.thenBy { it.id })
            .groupBy { it.bankName to it.accountLast4 }
        return accounts.groupBy { it.currency }.mapValues { (_, held) ->
            val lines = held.mapNotNull { account ->
                val own = rowsByAccount[account.bankName to account.accountLast4] ?: return@mapNotNull null
                val manual = isManualLedger(
                    opening = own.firstOrNull { it.sourceType == AccountBalanceRepository.SOURCE_OPENING },
                    latest = own.last(),
                ) { own.any { it.smsSource != null } }
                if (manual) manualLine(account, transactions, today) else snapshotLine(account, own)
            }
            val days = lines.flatMap { it.days }.distinct().sorted()
            if (days.size < 2) return@mapValues emptyList()
            days.map { day -> NetWorthDay(day, totals(lines.map { it.account.copy(balance = it.balanceOn(day)) }).single()) }
        }.filterValues { it.isNotEmpty() }
    }

    /** An account's days, and its balance on each; [balanceOn] must be asked in date order. */
    private class Line(val account: AccountBalanceEntity, val days: List<LocalDate>, val balanceOn: (LocalDate) -> BigDecimal)

    private fun snapshotLine(account: AccountBalanceEntity, own: List<AccountBalanceEntity>): Line {
        val snapshots = own.filter { it.sourceType != AccountBalanceRepository.SOURCE_OPENING }.ifEmpty { own }
        val first = snapshots.last { it.timestamp == snapshots.first().timestamp }
        var next = 0
        return Line(account, snapshots.map { it.timestamp.toLocalDate() }) { day ->
            while (next < snapshots.size && !snapshots[next].timestamp.toLocalDate().isAfter(day)) next++
            if (next == 0) first.balance else snapshots[next - 1].balance
        }
    }

    private fun manualLine(account: AccountBalanceEntity, transactions: List<TransactionEntity>, today: LocalDate): Line {
        val bank = account.bankName
        val last4 = account.accountLast4
        // What each row moved the balance by, read as the balance itself is derived.
        val moves = transactions.mapNotNull { tx ->
            val direct = tx.bankName == bank && tx.accountNumber == last4
            val transfer = tx.transactionType == TransactionType.TRANSFER && (tx.fromAccount == last4 || tx.toAccount == last4)
            if (!direct && !transfer) return@mapNotNull null
            signedAccountSum(bank, last4, listOfNotNull(tx.takeIf { direct }), listOfNotNull(tx.takeIf { transfer })) {
                it.currency == account.currency
            }.takeIf { it.signum() != 0 }?.let { tx.dateTime.toLocalDate() to it }
        }.sortedBy { it.first }
        var after = moves.fold(BigDecimal.ZERO) { sum, (_, move) -> sum + move }
        var next = 0
        return Line(account, moves.map { it.first } + today) { day ->
            while (next < moves.size && !moves[next].first.isAfter(day)) after -= moves[next++].second
            account.balance - after
        }
    }
}
