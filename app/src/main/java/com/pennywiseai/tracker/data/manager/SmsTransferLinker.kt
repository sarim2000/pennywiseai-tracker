package com.pennywiseai.tracker.data.manager

import android.content.Context
import android.util.Log
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.BalanceCalculator
import com.pennywiseai.tracker.data.ledger.MATCH_WINDOW
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A transfer SMS moves its own account by direction (`BalanceCalculator.ownLegType`) and
 * names the far side by last 4 only. When that far side is the user's own account at the
 * same bank (SMS-tracked, not manual, not ignored, in the transfer's currency), the
 * transfer moves it too, the other way, at the transfer's own time. The row then names
 * that side with its bank, so the account lists it, and delete and edit take it back.
 * Only for banks known to text a transfer between your own accounts once, from the
 * paying account ([ONE_SMS_BANKS]): elsewhere the other side may be a payee at any bank.
 *
 * Another bank's account is never moved here: its own SMS moves it. A bank that also
 * texts the receiving account would move it twice, so the far account's own SMS for the
 * same money within [RECEIVING_SMS_WINDOW] of a transfer stands for it: each such SMS is
 * paired with one transfer, and a paired transfer writes no leg (or gives it back when the
 * SMS comes later).
 *
 * Only rows just saved, deleted or restored are settled: the live save settles its own
 * row, a scan the rows it saved once it ends, and a delete or restore the row it changed.
 * A bank name can't tell an older row apart, as the schema-64 migration named the bank
 * on every transfer side already.
 */
@Singleton
class SmsTransferLinker internal constructor(
    private val transactionDao: TransactionDao,
    private val balances: AccountBalanceRepository,
    private val ignoredAccounts: IgnoredAccountsStore,
    private val resolveSuffix: (bank: String, currency: String, suffix: String) -> String,
    private val oneSmsBanks: Set<String> = ONE_SMS_BANKS,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        transactionDao: TransactionDao,
        balances: AccountBalanceRepository,
        ignoredAccounts: IgnoredAccountsStore,
    ) : this(transactionDao, balances, ignoredAccounts, BankAccountMergeStore(context)::resolveSuffix)

    /**
     * Settles the SMS row [rowId] just saved, as a transfer and as an account's own record
     * of money: around it, each own SMS for a transfer's money stands for one transfer, and
     * every other qualifying transfer moves its far account. The caller holds
     * [BankAccountMergeStore.mutationMutex] (it isn't reentrant). Pass [rebuildStartedAt]
     * while a resync puts the SMS history back.
     */
    suspend fun settleLocked(rowId: Long, rebuildStartedAt: LocalDateTime? = null) {
        balances.inTransaction {
            val row = transactionDao.getTransactionById(rowId) ?: return@inTransaction
            if (row.isDeleted || row.smsBody == null) return@inTransaction
            settleAround(row, rebuildStartedAt)
        }
    }

    /**
     * Settles around the rows [rowIds] just deleted or restored, each under the mutation
     * lock: a deleted SMS no longer stands for a transfer (whose far account then moves),
     * and a restored one stands for one again. Call it after the delete's or restore's
     * own transaction has committed.
     */
    suspend fun settleChanged(rowIds: Collection<Long>) {
        for (id in rowIds.sorted()) {
            try {
                BankAccountMergeStore.mutationMutex.withLock {
                    balances.inTransaction {
                        val row = transactionDao.getTransactionById(id) ?: return@inTransaction
                        if (row.smsBody != null) settleAround(row.copy(isDeleted = false), null)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Couldn't settle transfer link for $id: ${e.message}")
            }
        }
    }

    /** Reconciles the money [row] moves, as a transfer's far side and as its own account's record. */
    private suspend fun settleAround(row: TransactionEntity, rebuildStartedAt: LocalDateTime?) {
        farSideOf(row)?.let { reconcile(it.target, row.dateTime, rebuildStartedAt) }
        recordTargetOf(row)?.let { reconcile(it, row.dateTime, rebuildStartedAt) }
    }

    /**
     * A scan's [rowIds], each under the mutation lock on its own, so a live SMS isn't held
     * up. Returns how many failed: the scan counts them as failed messages, so it keeps
     * its cursor (and a whole-window scan stays owed) and the next scan re-queues them.
     */
    suspend fun settleAll(rowIds: Collection<Long>, rebuildStartedAt: LocalDateTime?): Int {
        var failed = 0
        for (id in rowIds.sorted()) {
            try {
                BankAccountMergeStore.mutationMutex.withLock { settleLocked(id, rebuildStartedAt) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                failed++
                Log.w(TAG, "Couldn't settle transfer link for $id: ${e.message}")
            }
        }
        return failed
    }

    /** Money of one amount (scale stripped) and currency going into ([incoming]) or out of an account. */
    private data class Target(
        val bank: String,
        val acct: String,
        val incoming: Boolean,
        val amount: BigDecimal,
        val currency: String
    )

    /** A transfer's far side: the account and way it moves, and whether its leg is written. */
    private data class FarSide(val target: Target, val linked: Boolean)

    /**
     * The far side of an unpaired SMS transfer that moved its own account by direction: an
     * account at the transfer's bank, named by last 4 only (resolved through merges) until
     * its leg is written, and by the bank after. Null for any other row.
     */
    private fun farSideOf(txn: TransactionEntity): FarSide? {
        if (txn.transactionType != TransactionType.TRANSFER || txn.transferPairId != null) return null
        if (txn.isDeleted || txn.smsBody == null) return null
        val bank = txn.bankName?.takeIf { it in oneSmsBanks } ?: return null
        val own = txn.accountNumber ?: return null
        val ownType = BalanceCalculator.ownLegType(TransactionType.TRANSFER, txn, bank, own)
        if (ownType == TransactionType.TRANSFER) return null
        // Money the own account sent arrives at the far side, and the other way round.
        val incoming = ownType == TransactionType.EXPENSE
        val suffix = (if (incoming) txn.toAccount else txn.fromAccount) ?: return null
        val (far, linked) = when (if (incoming) txn.toBankName else txn.fromBankName) {
            null -> resolveSuffix(bank, txn.currency, suffix) to false
            bank -> suffix to true
            else -> return null
        }
        if (far == own) return null
        return FarSide(Target(bank, far, incoming, txn.amount.stripTrailingZeros(), txn.currency), linked)
    }

    /** The money an SMS row moved on its own account, by direction; null when it moved none. */
    private fun recordTargetOf(row: TransactionEntity): Target? {
        if (row.isDeleted || row.smsBody == null) return null
        // No transfer at another bank ever links, so its SMS has nothing to pair with.
        val bank = row.bankName?.takeIf { it in oneSmsBanks } ?: return null
        val acct = row.accountNumber ?: return null
        return when (BalanceCalculator.ownLegType(row.transactionType, row, bank, acct)) {
            TransactionType.INCOME -> Target(bank, acct, true, row.amount.stripTrailingZeros(), row.currency)
            TransactionType.EXPENSE -> Target(bank, acct, false, row.amount.stripTrailingZeros(), row.currency)
            else -> null
        }
    }

    /**
     * Pairs the transfers that move [target]'s account as their far side with that
     * account's own SMS for the money, one to one and in time order, each pair within
     * [RECEIVING_SMS_WINDOW]. A paired transfer gives its leg back, and an unpaired one
     * that qualifies writes it. The span grows from [around] until no transfer or SMS at
     * its edge can pair with one outside it.
     */
    private suspend fun reconcile(target: Target, around: LocalDateTime, rebuildStartedAt: LocalDateTime?) {
        var from = around.minus(RECEIVING_SMS_WINDOW)
        var to = around.plus(RECEIVING_SMS_WINDOW)
        var transfers: List<Pair<TransactionEntity, Boolean>>
        var records: List<TransactionEntity>
        while (true) {
            transfers = transfersInto(target, from, to)
            // Only a row that moved this account: a card's SMS can keep the card's digits
            // while its money moved the linked account.
            records = transactionDao.getAccountRowsBetween(target.bank, target.acct, from, to)
                .filter {
                    recordTargetOf(it) == target &&
                        balances.getOwnBalanceRow(target.bank, target.acct, it.id) != null
                }
            val times = transfers.map { it.first.dateTime } + records.map { it.dateTime }
            if (times.isEmpty()) return
            val wider = from.coerceAtMost(times.min().minus(RECEIVING_SMS_WINDOW)) to
                to.coerceAtLeast(times.max().plus(RECEIVING_SMS_WINDOW))
            if (wider == from to to) break
            from = wider.first
            to = wider.second
        }

        val paired = pairInTimeOrder(transfers.map { it.first }, records)
        for ((transfer, linked) in transfers) {
            if (linked && transfer.id in paired) {
                if (balances.removeTransferLegBalance(target.bank, target.acct, transfer.id, rebuildStartedAt)) {
                    transactionDao.clearTransferSide(transfer.id, target.bank, target.acct, LocalDateTime.now())
                    transactionDao.refreshCountsAsSpending(listOf(transfer.id))
                }
            }
        }
        for ((transfer, linked) in transfers) {
            if (!linked && transfer.id !in paired) writeLeg(transfer, target, rebuildStartedAt)
        }
    }

    /**
     * The transfers in [from]..[to] that move [target]'s account as their far side, with
     * whether their leg is written. A side named with the bank counts as linked only with
     * its leg (older rows name it from the schema-64 migration), and an unlinked one only
     * when it could be linked, so one that never will doesn't take up an SMS.
     */
    private suspend fun transfersInto(
        target: Target,
        from: LocalDateTime,
        to: LocalDateTime
    ): List<Pair<TransactionEntity, Boolean>> {
        val linked = transactionDao.getSmsTransfersNaming(target.bank, target.acct, from, to)
            .filter {
                farSideOf(it) == FarSide(target, linked = true) &&
                    balances.getOwnBalanceRow(target.bank, target.acct, it.id) != null
            }
        val unlinked = transactionDao.getUnlinkedSmsTransfersAt(target.bank, from, to)
            .filter { farSideOf(it) == FarSide(target, linked = false) && canLink(it, target) }
        return (linked.map { it to true } + unlinked.map { it to false }).distinctBy { it.first.id }
    }

    /**
     * The ids of [transfers] paired with one of [records] each: in time order, every
     * transfer takes the earliest record not yet taken within the window, which pairs as
     * many as any assignment can. Ties go to the lower id.
     */
    private fun pairInTimeOrder(transfers: List<TransactionEntity>, records: List<TransactionEntity>): Set<Long> {
        val byTime = compareBy<TransactionEntity>({ it.dateTime }, { it.id })
        val sortedRecords = records.sortedWith(byTime)
        val paired = mutableSetOf<Long>()
        var next = 0
        for (transfer in transfers.sortedWith(byTime)) {
            while (next < sortedRecords.size &&
                sortedRecords[next].dateTime < transfer.dateTime.minus(RECEIVING_SMS_WINDOW)
            ) {
                next++
            }
            if (next < sortedRecords.size && sortedRecords[next].dateTime <= transfer.dateTime.plus(RECEIVING_SMS_WINDOW)) {
                paired += transfer.id
                next++
            }
        }
        return paired
    }

    /**
     * Whether [txn]'s far leg on [target] can be written: its own account moved by this SMS
     * in the transfer's currency, and the far account is an SMS account of yours in that
     * currency (its balance before the transfer too), not manual or ignored, with no row of
     * the transfer's yet. A card or loan the user keeps by hand has no SMS balance row and
     * no SMS filed under it, so it is never moved. (A card's replay rewrites its stated rows
     * without SMS text, so the SMS filed under it count too.)
     */
    private suspend fun canLink(txn: TransactionEntity, target: Target): Boolean {
        val bank = target.bank
        val own = txn.accountNumber ?: return false
        val ownRow = balances.getOwnBalanceRow(bank, own, txn.id) ?: return false
        if (accountCurrency(ownRow.sourceType, ownRow.currency, bank) != txn.currency) return false
        val farLatest = balances.getLatestBalance(bank, target.acct) ?: return false
        if (accountCurrency(farLatest.sourceType, farLatest.currency, bank) != txn.currency) return false
        if (!balances.hasSmsBalance(bank, target.acct) && !transactionDao.hasSmsRowsOn(bank, target.acct)) return false
        if (balances.isManualAccount(bank, target.acct) || ignoredAccounts.isIgnored(bank, target.acct)) return false
        if (!balances.canWriteTransferLeg(bank, target.acct, txn.dateTime)) return false
        return balances.getOwnBalanceRow(bank, target.acct, txn.id) == null
    }

    private suspend fun writeLeg(txn: TransactionEntity, target: Target, rebuildStartedAt: LocalDateTime?) {
        balances.insertTransferLegBalance(
            target.bank, target.acct, txn.dateTime, txn.id, target.incoming, txn.amount, rebuildStartedAt
        ) ?: return
        val now = LocalDateTime.now()
        if (target.incoming) {
            transactionDao.setTransferToSide(txn.id, target.bank, target.acct, now)
            // Named a Loan account as its destination: an EMI, spending in the totals (#1830).
            transactionDao.refreshCountsAsSpending(listOf(txn.id))
        } else {
            transactionDao.setTransferFromSide(txn.id, target.bank, target.acct, now)
        }
    }

    private fun accountCurrency(sourceType: String?, currency: String, bank: String): String =
        CurrencyFormatter.resolveAccountCurrency(sourceType, currency, bank)

    internal companion object {
        private const val TAG = "SmsTransferLinker"

        /**
         * How close the far account's own SMS must be to the transfer to be its record of
         * the same money: the window the account's list hides a matched transfer row by
         * (TransferRows.hasOwnRowFor), so the list and the balance count the same.
         */
        private val RECEIVING_SMS_WINDOW: Duration = MATCH_WINDOW

        /**
         * Banks seen to text a transfer between your own accounts once, from the paying
         * account, naming both. Add a bank only with a sample showing the receiving
         * account gets no SMS of its own.
         */
        val ONE_SMS_BANKS = setOf("Banque Misr")

        /** Whether a row at [bank] can take part in a link: the scan queues no other. */
        fun linksAt(bank: String?) = bank in ONE_SMS_BANKS
    }
}
