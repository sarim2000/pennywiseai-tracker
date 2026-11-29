package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.FreezePeriodRepository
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
    private val freezePeriodRepository: FreezePeriodRepository? = null
) {
    private suspend fun isFrozen(tx: TransactionEntity, bypassDemo: Boolean): Boolean =
        tx.isFrozen || freezePeriodRepository?.isTimestampFrozen(tx.dateTime, bypassDemo = bypassDemo) == true
    internal open suspend fun <R> runInTransaction(block: suspend () -> R): R =
        database.withTransaction(block)

    /**
     * Deletes a single [transaction] entity and updates the account balance.
     * No-op if transaction is already deleted (unless [hardDelete] is true).
     */
    suspend operator fun invoke(transaction: TransactionEntity, hardDelete: Boolean = false, bypassDemo: Boolean = false) {
        if (!hardDelete && transaction.isDeleted) return
        if (isFrozen(transaction, bypassDemo)) return
        runInTransaction {
            val current = transactionRepository.getTransactionById(transaction.id, bypassDemo = bypassDemo) ?: transaction
            if (!hardDelete && current.isDeleted) return@runInTransaction
            if (isFrozen(current, bypassDemo)) return@runInTransaction
            accountBalanceRepository.deleteWithBalanceShift(current, bypassDemo = bypassDemo) {
                transactionRepository.deleteTransaction(current, hardDelete = hardDelete, bypassDemo = bypassDemo)
            }
        }
    }

    /** Deletes [winner] along with all linked duplicate rows attached to it. */
    suspend fun deleteWinnerAndAllDuplicates(winner: TransactionEntity, bypassDemo: Boolean = false) {
        if (winner.isDeleted) return
        if (isFrozen(winner, bypassDemo)) return
        runInTransaction {
            val current = transactionRepository.getTransactionById(winner.id, bypassDemo = bypassDemo) ?: winner
            if (isFrozen(current, bypassDemo)) return@runInTransaction
            if (!current.isDeleted) {
                accountBalanceRepository.deleteWithBalanceShift(current, bypassDemo = bypassDemo) {
                    transactionRepository.deleteTransaction(current, hardDelete = false, bypassDemo = bypassDemo)
                }
            }
            transactionRepository.softDeleteDuplicatesForWinner(current.id)
        }
    }

    /**
     * Deletes [winner] and promotes the oldest remaining linked duplicate row to become the
     * active real transaction, re-pointing siblings and adjusting balances cleanly.
     */
    suspend fun deleteWinnerAndPromoteNext(winner: TransactionEntity, bypassDemo: Boolean = false) {
        if (winner.isDeleted) return
        if (isFrozen(winner, bypassDemo)) return
        runInTransaction {
            val current = transactionRepository.getTransactionById(winner.id, bypassDemo = bypassDemo) ?: winner
            if (isFrozen(current, bypassDemo)) return@runInTransaction
            val nextWinner = transactionRepository.getDuplicatesForTransaction(current.id).firstOrNull()
            if (nextWinner != null) {
                if (isFrozen(nextWinner, bypassDemo)) return@runInTransaction
                val promoted = nextWinner.copy(duplicateOfId = null)
                transactionRepository.updateTransaction(promoted, bypassDemo = bypassDemo)
                transactionRepository.reassignDuplicatesOwner(current.id, promoted.id)
                if (current.duplicateOfId == null) {
                    accountBalanceRepository.applyTransactionBalanceShift(
                        original = current,
                        updated = promoted,
                        bypassDemo = bypassDemo
                    )
                }
                transactionRepository.deleteTransaction(current, hardDelete = false, bypassDemo = bypassDemo)
            } else {
                accountBalanceRepository.deleteWithBalanceShift(current, bypassDemo = bypassDemo) {
                    transactionRepository.deleteTransaction(current, hardDelete = false, bypassDemo = bypassDemo)
                }
            }
        }
    }

    /**
     * Looks up the transaction by [transactionId], then deletes it if found.
     * @return true if the transaction existed and was deleted, false if missing or already deleted.
     */
    suspend operator fun invoke(transactionId: Long, hardDelete: Boolean = false, bypassDemo: Boolean = false): Boolean {
        return runInTransaction {
            val transaction = transactionRepository.getTransactionById(transactionId, bypassDemo = bypassDemo) ?: return@runInTransaction false
            if (!hardDelete && transaction.isDeleted) return@runInTransaction false
            if (isFrozen(transaction, bypassDemo)) return@runInTransaction false
            accountBalanceRepository.deleteWithBalanceShift(transaction, bypassDemo = bypassDemo) {
                transactionRepository.deleteTransaction(transaction, hardDelete = hardDelete, bypassDemo = bypassDemo)
            }
            true
        }
    }

    /**
     * Bulk deletes a collection of [transactions] within a single database transaction.
     */
    suspend operator fun invoke(transactions: List<TransactionEntity>, hardDelete: Boolean = false, bypassDemo: Boolean = false) {
        val targets = if (hardDelete) transactions else transactions.filter { !it.isDeleted }
        if (targets.isEmpty()) return
        runInTransaction {
            targets.forEach { transaction ->
                val current = transactionRepository.getTransactionById(transaction.id, bypassDemo = bypassDemo) ?: transaction
                if (!hardDelete && current.isDeleted) return@forEach
                if (isFrozen(current, bypassDemo)) return@forEach
                accountBalanceRepository.deleteWithBalanceShift(current, bypassDemo = bypassDemo) {
                    transactionRepository.deleteTransaction(current, hardDelete = hardDelete, bypassDemo = bypassDemo)
                }
            }
        }
    }
}
