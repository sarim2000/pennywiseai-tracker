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
            if (current.isDeleted) return@runInTransaction false
            accountBalanceRepository.deleteWithBalanceShift(current) { transactionRepository.deleteTransaction(current) }
            true
        }
        if (deleted) transferLinker?.settleChanged(listOf(transaction.id))
    }

    /**
     * Looks up the transaction by [transactionId], then deletes it if found.
     * @return true if the transaction existed and was deleted, false if missing or already deleted.
     */
    suspend operator fun invoke(transactionId: Long): Boolean {
        val deleted = runInTransaction {
            val transaction = transactionRepository.getTransactionById(transactionId) ?: return@runInTransaction false
            if (transaction.isDeleted) return@runInTransaction false
            accountBalanceRepository.deleteWithBalanceShift(transaction) { transactionRepository.deleteTransaction(transaction) }
            true
        }
        if (deleted) transferLinker?.settleChanged(listOf(transactionId))
        return deleted
    }

    /**
     * Bulk deletes a collection of [transactions] within a single database transaction.
     */
    suspend operator fun invoke(transactions: List<TransactionEntity>) {
        val targets = transactions.filter { !it.isDeleted }
        if (targets.isEmpty()) return
        val deleted = runInTransaction {
            targets.mapNotNull { transaction ->
                val current = transactionRepository.getTransactionById(transaction.id) ?: transaction
                if (current.isDeleted) return@mapNotNull null
                accountBalanceRepository.deleteWithBalanceShift(current) { transactionRepository.deleteTransaction(current) }
                current.id
            }
        }
        if (deleted.isNotEmpty()) transferLinker?.settleChanged(deleted)
    }
}
