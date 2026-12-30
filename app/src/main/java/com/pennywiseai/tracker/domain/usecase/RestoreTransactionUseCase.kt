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
 * Domain Use Case for restoring soft-deleted financial transactions.
 * Atomically un-deletes transactions and reapplies account balance effects.
 * Idempotent: safe against repeated invocation / duplicate undo actions.
 */
@Singleton
open class RestoreTransactionUseCase @Inject constructor(
    private val database: PennyWiseDatabase,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    /** Re-pairs transfers with receiving SMS around the rows restored; null in tests that don't need it. */
    private val transferLinker: SmsTransferLinker? = null
) {
    internal open suspend fun <R> runInTransaction(block: suspend () -> R): R =
        database.withTransaction(block)

    /**
     * Restores a single soft-deleted [transaction] entity and updates the account balance.
     * No-op if transaction is not soft-deleted.
     */
    suspend operator fun invoke(transaction: TransactionEntity) {
        if (!transaction.isDeleted) return
        val restored = runInTransaction {
            val current = transactionRepository.getTransactionById(transaction.id) ?: transaction
            if (current.isDeleted) restoreWithOtherHalf(current) else emptyList()
        }
        if (restored.isNotEmpty()) transferLinker?.settleChanged(restored)
    }

    /**
     * Bulk restores a collection of soft-deleted [transactions] within a single database transaction.
     */
    suspend operator fun invoke(transactions: List<TransactionEntity>) {
        val targets = transactions.filter { it.isDeleted }
        if (targets.isEmpty()) return
        val restored = runInTransaction {
            targets.flatMap { transaction ->
                val current = transactionRepository.getTransactionById(transaction.id) ?: transaction
                if (current.isDeleted) restoreWithOtherHalf(current) else emptyList()
            }
        }
        if (restored.isNotEmpty()) transferLinker?.settleChanged(restored)
    }

    /** Restores [row], and the other row of a transfer entered as one between two currencies. Returns the ids restored. */
    private suspend fun restoreWithOtherHalf(row: TransactionEntity): List<Long> =
        listOfNotNull(row, transactionRepository.getRowEnteredWith(row)?.takeIf { it.isDeleted }).map {
            accountBalanceRepository.restoreWithBalanceShift(it) { transactionRepository.undoDeleteTransaction(it) }
            it.id
        }
}
