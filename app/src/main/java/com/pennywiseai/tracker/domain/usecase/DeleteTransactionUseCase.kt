package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.manager.SmsTransferLinker
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain Use Case for deleting financial transactions.
 * Atomically soft-deletes transactions and adjusts account balance ledgers.
 * Idempotent: safe against repeated invocation / duplicate broadcast intents.
 */
@Singleton
open class DeleteTransactionUseCase @Inject constructor(
    private val database: PennyWiseDatabase,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    /** Re-pairs transfers with receiving SMS around the rows deleted; null in tests that don't need it. */
    private val transferLinker: SmsTransferLinker? = null
) {
    internal open suspend fun <R> runInTransaction(block: suspend () -> R): R =
        database.withTransaction(block)

    /**
     * Deletes a single [transaction] entity and updates the account balance.
     * No-op if transaction is already deleted.
     */
    suspend operator fun invoke(transaction: TransactionEntity) {
        if (transaction.isDeleted) return
        val deleted = runInTransaction {
            val current = transactionRepository.getTransactionById(transaction.id) ?: transaction
            if (current.isDeleted) emptyList() else deleteWithOtherHalf(current)
        }
        if (deleted.isNotEmpty()) transferLinker?.settleChanged(deleted)
    }

    /**
     * Looks up the transaction by [transactionId], then deletes it if found.
     * @return true if the transaction existed and was deleted, false if missing or already deleted.
     */
    suspend operator fun invoke(transactionId: Long): Boolean {
        val deleted = runInTransaction {
            val transaction = transactionRepository.getTransactionById(transactionId)
            if (transaction == null || transaction.isDeleted) emptyList() else deleteWithOtherHalf(transaction)
        }
        if (deleted.isNotEmpty()) transferLinker?.settleChanged(deleted)
        return deleted.isNotEmpty()
    }

    /**
     * Bulk deletes a collection of [transactions] within a single database transaction.
     */
    suspend operator fun invoke(transactions: List<TransactionEntity>) {
        val targets = transactions.filter { !it.isDeleted }
        if (targets.isEmpty()) return
        val deleted = runInTransaction {
            targets.flatMap { transaction ->
                val current = transactionRepository.getTransactionById(transaction.id) ?: transaction
                if (current.isDeleted) emptyList() else deleteWithOtherHalf(current)
            }
        }
        if (deleted.isNotEmpty()) transferLinker?.settleChanged(deleted)
    }

    /** Deletes [row], and the other row of a transfer entered as one between two currencies. Returns the ids deleted. */
    private suspend fun deleteWithOtherHalf(row: TransactionEntity): List<Long> =
        listOfNotNull(row, transactionRepository.getRowEnteredWith(row)?.takeIf { !it.isDeleted }).map {
            accountBalanceRepository.deleteWithBalanceShift(it) { transactionRepository.deleteTransaction(it) }
            it.id
        }
}
