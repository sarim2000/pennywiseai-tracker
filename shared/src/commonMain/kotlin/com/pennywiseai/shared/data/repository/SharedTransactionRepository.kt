package com.pennywiseai.shared.data.repository

import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import kotlinx.coroutines.flow.Flow

interface SharedTransactionRepository {
    fun observeTransactions(): Flow<List<SharedTransaction>>
    suspend fun getById(id: Long): SharedTransaction?
    suspend fun getByHash(hash: String): SharedTransaction?
    suspend fun getByReference(reference: String): SharedTransaction?
    /** Same amount in the same [currency] (minor units only compare within one), on [startEpochMillis]..[endEpochMillis]. */
    suspend fun getByAmountAndDate(amountMinor: Long, currency: String, startEpochMillis: Long, endEpochMillis: Long): List<SharedTransaction>

    // Writes keep each manual account's balance in step with its transactions, in the same
    // database transaction (SharedLedgerDao). [opensAccount]: a manual add or edit, so an account
    // the row names that has no balance yet is opened as a manual one at 0.
    // [resolvesUnrecognizedSmsId]: the waiting bank text the row was added from, removed in the
    // same write; UnrecognizedSmsGoneException (and nothing saved) if it's already gone.
    // [sourceSmsBody]: an automatic import checks the body fingerprint and consumes any held
    // copy in the same write. A duplicate transaction hash never replaces an existing row.
    suspend fun insert(
        transaction: SharedTransaction,
        opensAccount: Boolean = false,
        resolvesUnrecognizedSmsId: Long? = null,
        sourceSmsBody: String? = null
    ): Long
    suspend fun insertAll(transactions: List<SharedTransaction>)
    suspend fun update(transaction: SharedTransaction, opensAccount: Boolean = false)
    // A deleted row's split parts go in the same write: a soft delete never fires the table's cascade.
    // Deleting either leg of a transfer deletes both.
    suspend fun softDelete(id: Long, updatedAtEpochMillis: Long)

    /**
     * Saves both legs of a new transfer in one write ([com.pennywiseai.shared.domain.usecase.Transfers]).
     * False, and nothing written, when their pair id was saved before (a retry).
     * InvalidTransferException (and nothing written) unless both accounts exist, aren't cards and
     * are in the transfer's currency.
     */
    suspend fun insertTransfer(from: SharedTransaction, to: SharedTransaction): Boolean

    /** Rewrites both live legs of the pair [from] and [to] name, in one write. TransactionGoneException when it isn't whole. */
    suspend fun updateTransfer(from: SharedTransaction, to: SharedTransaction)

    /** The live legs of a transfer, the side money leaves first. */
    suspend fun getTransferLegs(pairId: String): List<SharedTransaction>

    /**
     * Replaces the row's split parts with [splits] in one write; an empty list removes the split.
     * InvalidSplitException (and nothing written) unless they add up to the live row's amount
     * ([com.pennywiseai.shared.domain.money.TransactionSplits]); TransactionGoneException if the row is gone.
     */
    suspend fun replaceSplits(id: Long, splits: List<SharedTransactionSplit>)

    /** Sets how the row counts in the figures ([SharedTransaction.isRefund] only sticks on INCOME); false when it's gone. */
    suspend fun setCounting(id: Long, isRefund: Boolean, excludedFromAnalytics: Boolean, updatedAtEpochMillis: Long): Boolean
}
