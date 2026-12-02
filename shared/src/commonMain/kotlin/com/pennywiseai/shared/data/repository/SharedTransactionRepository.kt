package com.pennywiseai.shared.data.repository

import com.pennywiseai.shared.data.model.SharedTransaction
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
    suspend fun softDelete(id: Long, updatedAtEpochMillis: Long)

    /** Sets how the row counts in the figures ([SharedTransaction.isRefund] only sticks on INCOME); false when it's gone. */
    suspend fun setCounting(id: Long, isRefund: Boolean, excludedFromAnalytics: Boolean, updatedAtEpochMillis: Long): Boolean
}
