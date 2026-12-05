package com.pennywiseai.tracker.data.manager

import android.content.Context
import android.util.Log
import com.pennywiseai.tracker.data.database.dao.TransactionDao
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.ledger.ownTransferLegType
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A transfer SMS moves its own account (see `withSmsTransferSides`) and names the far
 * side by last 4 only. When that far side is the user's own account at the same bank
 * (SMS-tracked, not manual, not ignored, in the transfer's currency), the transfer
 * moves it too, the other way, at the transfer's own time. The row then names that
 * side with its bank, so the account lists it, and delete and edit take it back.
 *
 * Another bank's account is never moved here: its own SMS moves it. Known risk: a bank
 * that also texts the receiving account moves it a second time, unless that SMS states
 * the balance.
 *
 * Only rows just saved are linked: the live save links its own row, and a scan links
 * the rows it saved once it ends. A bank name can't tell an older row apart, as the
 * schema-64 migration named the bank on every transfer side already.
 */
@Singleton
class SmsTransferLinker internal constructor(
    private val transactionDao: TransactionDao,
    private val balances: AccountBalanceRepository,
    private val ignoredAccounts: IgnoredAccountsStore,
    private val resolveSuffix: (bank: String, currency: String, suffix: String) -> String,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        transactionDao: TransactionDao,
        balances: AccountBalanceRepository,
        ignoredAccounts: IgnoredAccountsStore,
    ) : this(transactionDao, balances, ignoredAccounts, BankAccountMergeStore(context)::resolveSuffix)

    /**
     * Moves the far side of the transfer row [rowId], if it qualifies. The caller holds
     * [BankAccountMergeStore.mutationMutex] (it isn't reentrant). Pass [rebuildStartedAt]
     * while a resync puts the SMS history back. True when the far account moved.
     */
    suspend fun linkLocked(rowId: Long, rebuildStartedAt: LocalDateTime? = null): Boolean =
        balances.inTransaction { link(rowId, rebuildStartedAt) }

    /** A scan's [rowIds], each under the mutation lock on its own, so a live SMS isn't held up. */
    suspend fun linkAll(rowIds: Collection<Long>, rebuildStartedAt: LocalDateTime?) {
        for (id in rowIds.sorted()) {
            try {
                BankAccountMergeStore.mutationMutex.withLock { linkLocked(id, rebuildStartedAt) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Couldn't link transfer $id: ${e.message}")
            }
        }
    }

    private suspend fun link(rowId: Long, rebuildStartedAt: LocalDateTime?): Boolean {
        val txn = transactionDao.getTransactionById(rowId) ?: return false
        if (txn.isDeleted || txn.smsBody == null) return false
        val ownType = txn.ownTransferLegType() ?: return false
        val bank = txn.bankName ?: return false
        val own = txn.accountNumber ?: return false
        // Money the own account sent arrives at the far side, and the other way round.
        val farIncoming = ownType == TransactionType.EXPENSE
        val farSuffix = (if (farIncoming) txn.toAccount else txn.fromAccount) ?: return false
        if ((if (farIncoming) txn.toBankName else txn.fromBankName) != null) return false

        // The own account moved by this SMS, in the transfer's currency.
        val ownRow = balances.getOwnBalanceRow(bank, own, txn.id) ?: return false
        if (ownRow.currency != txn.currency) return false

        val far = resolveSuffix(bank, txn.currency, farSuffix)
        if (far == own) return false
        val farLatest = balances.getLatestBalance(bank, far) ?: return false
        if (farLatest.currency != txn.currency) return false
        if (balances.isManualAccount(bank, far) || ignoredAccounts.isIgnored(bank, far)) return false
        if (balances.getOwnBalanceRow(bank, far, txn.id) != null) return false

        balances.insertTransferLegBalance(bank, far, txn.dateTime, txn.id, farIncoming, txn.amount, rebuildStartedAt)
            ?: return false
        val now = LocalDateTime.now()
        if (farIncoming) transactionDao.setTransferToSide(txn.id, bank, far, now)
        else transactionDao.setTransferFromSide(txn.id, bank, far, now)
        return true
    }

    private companion object {
        const val TAG = "SmsTransferLinker"
    }
}
